package cn.xiaobingkuai123.mcai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ConversationTitleServiceTest {
    @TempDir Path data;

    @Test void closeFinalizesAnOutstandingClaimWithoutHttp() {
        var owner = ConversationOwner.console();
        try (var sessions = new ConversationRepository(data.toFile())) {
            long id = sessions.getActiveConversation(owner).join().id();
            try (var titles = new ConversationTitleService(sessions, () -> fail("Unexpected HTTP request"),
                    Logger.getLogger(getClass().getName()))) {
                assertNotNull(titles.claim(owner, id, "  first\n message ", 28).join());
                assertNull(titles.claim(owner, id, "second", 28).join());
            }
            var ref = sessions.getConversation(owner, id).join();
            assertEquals("FALLBACK", ref.titleStatus());
            assertEquals("first message", ref.title());
        }
    }

    @Test void normalizesWhitespaceAndCountsUnicodeCodePoints() {
        assertEquals("😀".repeat(28), ConversationTitleService.normalize("😀".repeat(40), 100));
        assertEquals("hello world", ConversationTitleService.normalize("`hello\nworld`", 28));
    }
}