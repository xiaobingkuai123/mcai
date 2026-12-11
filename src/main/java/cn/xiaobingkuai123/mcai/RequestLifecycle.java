package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import java.io.InputStream;
import java.io.IOException;
import java.util.concurrent.CancellationException;

/** One generation and its fixed-price charge. Unknown provider outcomes retain the charge. */
final class RequestLifecycle {
    enum State { NOT_SUBMITTED, SUBMITTED, COMPLETED, FAILED_WITH_USAGE, FAILED_WITHOUT_USAGE,
        CANCELLED_BEFORE_SUBMIT, CANCELLED_AFTER_SUBMIT, UNKNOWN_PROVIDER_OUTCOME }
    private State state = State.NOT_SUBMITTED;
    private boolean cancelled, settled;
    private Thread worker;
    private InputStream stream;
    private ApiAdapter.TokenUsage usage;

    synchronized State state() { return state; }
    synchronized ApiAdapter.TokenUsage usage() { return usage; }
    synchronized boolean cancelled() { return cancelled; }
    synchronized void submit() {
        if (cancelled || settled) throw new CancellationException("AI request cancelled");
        state = State.SUBMITTED;
        worker = Thread.currentThread();
    }
    synchronized void detach() { worker = null; }
    synchronized void observe(ApiAdapter.TokenUsage next) { if (next != null) usage = next; }
    synchronized void complete(ApiAdapter.AdapterResponse response) {
        observe(response.tokenUsage());
        if (!cancelled) state = response.accepted() ? State.COMPLETED
                : usage == null ? State.FAILED_WITHOUT_USAGE : State.FAILED_WITH_USAGE;
    }
    synchronized void attach(InputStream body) {
        if (cancelled) throw new CancellationException("AI request cancelled");
        stream = body;
    }
    synchronized void release(InputStream body) { if (stream == body) stream = null; }
    void cancel() {
        InputStream body;
        synchronized (this) {
            if (cancelled) return;
            cancelled = true;
            if (state == State.NOT_SUBMITTED) state = State.CANCELLED_BEFORE_SUBMIT;
            else if (state == State.SUBMITTED) state = State.CANCELLED_AFTER_SUBMIT;
            if (worker != null) worker.interrupt();
            body = stream;
        }
        if (body != null) try { body.close(); } catch (IOException ignored) { }
    }
    synchronized boolean claimRefund(Exception failure) {
        if (settled) return false;
        settled = true;
        if (failure instanceof AiStreamClient.ApiHttpException http) observe(http.error().usage());
        if (failure instanceof AiStreamClient.ProviderProtocolException protocol) observe(protocol.error().usage());
        if (state == State.NOT_SUBMITTED || state == State.CANCELLED_BEFORE_SUBMIT) return true;
        if (state == State.COMPLETED) return false;
        if (usage != null) { state = State.FAILED_WITH_USAGE; return false; }
        if (failure instanceof AiStreamClient.ApiHttpException http
                && java.util.Set.of(400, 401, 403, 404).contains(http.statusCode())) {
            state = State.FAILED_WITHOUT_USAGE;
            return true;
        }
        if (state == State.SUBMITTED || state == State.CANCELLED_AFTER_SUBMIT) state = State.UNKNOWN_PROVIDER_OUTCOME;
        return false;
    }
}
