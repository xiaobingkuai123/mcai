package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import java.io.IOException;
import java.net.http.*;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Retries only transport failures and retryable HTTP responses, before any visible stream output. */
final class ApiRequestRetry {
    @FunctionalInterface interface Operation<T> { T run() throws Exception; }
    @FunctionalInterface interface Pause { void sleep(long millis) throws InterruptedException; }
    private final BooleanSupplier active;
    private final Pause pause;
    private final RequestLifecycle lifecycle;

    ApiRequestRetry(BooleanSupplier active) { this(active, Thread::sleep); }
    ApiRequestRetry(BooleanSupplier active, Pause pause) { this(active, pause, null); }
    ApiRequestRetry(BooleanSupplier active, Pause pause, RequestLifecycle lifecycle) {
        this.active = active;
        this.pause = pause;
        this.lifecycle = lifecycle;
    }

    HttpResponse<String> send(HttpClient client, HttpRequest request, int retries) throws Exception {
        return execute(() -> {
            HttpResponse<String> response = client.send(request, info -> info.statusCode() >= 200 && info.statusCode() < 300
                    ? HttpResponse.BodySubscribers.ofString(java.nio.charset.StandardCharsets.UTF_8)
                    : ProviderError.boundedSubscriber());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new AiStreamClient.ApiHttpException(response.statusCode(),
                        response.headers().firstValue("Retry-After").orElse(null), response.body(), request);
            }
            return response;
        }, retries, () -> false);
    }

    ApiAdapter.AdapterResponse stream(HttpClient client, ApiAdapter adapter, HttpRequest request,
            Consumer<AiStreamClient.Delta> listener, int retries) throws Exception {
        return stream(client, adapter, request, listener, retries, usage -> {});
    }

    ApiAdapter.AdapterResponse stream(HttpClient client, ApiAdapter adapter, HttpRequest request,
            Consumer<AiStreamClient.Delta> listener, int retries, Consumer<ApiAdapter.TokenUsage> partialUsage) throws Exception {
        AtomicBoolean emitted = new AtomicBoolean();
        return execute(() -> AiStreamClient.send(client, adapter, request, delta -> {
            checkActive();
            emitted.set(true);
            listener.accept(delta);
        }, usage -> {
            if (usage != null) emitted.set(true);
            partialUsage.accept(usage);
        }, lifecycle), retries, emitted::get);
    }

    <T> T execute(Operation<T> operation, int retries, BooleanSupplier emitted) throws Exception {
        int attempt = 0;
        while (true) {
            checkActive();
            long remaining;
            try {
                T result = operation.run();
                checkActive();
                return result;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            } catch (IOException e) {
                if (e instanceof AiStreamClient.ProtocolException
                        || (e instanceof AiStreamClient.ApiHttpException http && (!retryable(http.statusCode()) || http.error().usage() != null))
                        || emitted.getAsBoolean() || attempt >= Math.max(0, retries)) throw e;
                long fallback = Math.min(1000L << Math.min(attempt++, 4), 10_000L);
                remaining = e instanceof AiStreamClient.ApiHttpException http
                        ? retryDelay(http.retryAfter(), Instant.now(), fallback) : fallback;
            }
            checkActive();
            // Observe logout/shutdown promptly, including during exponential backoff.
            while (remaining > 0) {
                long slice = Math.min(100, remaining);
                try { pause.sleep(slice); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw e; }
                remaining -= slice;
                checkActive();
            }
        }
    }

    private void checkActive() {
        if (Thread.currentThread().isInterrupted() || !active.getAsBoolean()) {
            throw new CancellationException("AI request cancelled");
        }
    }

    static long retryDelay(String header, Instant now, long fallback) {
        if (header == null) return fallback;
        String value = header.trim();
        if (value.matches("[0-9]+")) {
            try {
                return Math.min(Long.parseLong(value), 10) * 1000;
            } catch (NumberFormatException overflow) {
                return 10_000;
            }
        }
        try {
            Instant deadline = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            if (!deadline.isAfter(now)) return 0;
            if (!deadline.isBefore(now.plusSeconds(10))) return 10_000;
            return Duration.between(now, deadline).toMillis();
        } catch (DateTimeParseException invalid) {
            return fallback;
        }
    }

    private static boolean retryable(int status) { return status == 408 || status == 429 || status >= 500 && status <= 599; }
}
