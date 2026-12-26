package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class RequestLifecycleTest {
    @Test void cancelBeforeSubmissionRefundsOnlyOnce() {
        var request = new RequestLifecycle();
        request.cancel();
        assertThrows(CancellationException.class, request::submit);
        assertTrue(request.claimRefund(null));
        assertFalse(request.claimRefund(null));
    }

    @Test void submittedCancellationClosesStreamAndRetainsCharge() {
        var request = new RequestLifecycle();
        var closed = new AtomicBoolean();
        request.submit();
        request.attach(new ByteArrayInputStream(new byte[0]) {
            @Override public void close() { closed.set(true); }
        });
        try {
            request.cancel();
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(closed.get());
            assertFalse(request.claimRefund(null));
            assertEquals(RequestLifecycle.State.UNKNOWN_PROVIDER_OUTCOME, request.state());
        } finally { Thread.interrupted(); }
    }

    @Test void successfulAndBillableFailuresRetainCharge() {
        var success = new RequestLifecycle();
        success.submit();
        success.complete(new ApiAdapter.AdapterResponse("answer", null, null, null, java.util.List.of()));
        assertFalse(success.claimRefund(null));
        var failure = new RequestLifecycle();
        failure.submit();
        var usage = new ApiAdapter.TokenUsage(4L, 2L, 6L, null, null, null, "test", false);
        failure.observe(usage);
        assertFalse(failure.claimRefund(new AiStreamClient.ApiHttpException(400)));
        assertEquals(usage, failure.usage());
        assertEquals(RequestLifecycle.State.FAILED_WITH_USAGE, failure.state());
    }
}
