package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProviderMetadataFilterTest {
    @Test void filtersOnBothProviderAndProtocolWithoutChangingHistory() {
        var message = new ConversationHistory.Message("assistant", "Answer", 200, "thinking", "opaque",
                "openai", "responses", "{\"encrypted_content\":\"opaque\"}");
        var rows = List.of(new ConversationHistory.Message("user", "Question", 100), message);
        var history = ConversationHistory.fromMessages(ConversationHistory.Mode.SLIDING, 10, rows);
        var prompt = history.promptMessages().getLast();
        assertSame(prompt, ProviderMetadataFilter.filter(prompt, "OpenAI", "Responses"));
        var expected = new ApiAdapter.Message("assistant", "Answer");
        assertEquals(expected, ProviderMetadataFilter.filter(prompt, "openai", "chat-completions"));
        assertEquals(expected, ProviderMetadataFilter.filter(prompt, "gemini", "responses"));
        assertEquals(expected, ProviderMetadataFilter.filter(prompt, null, null));
        assertEquals(rows, history.persistedMessages());
        assertEquals(message.providerMetadataJson(), prompt.providerMetadataJson());
    }
}
