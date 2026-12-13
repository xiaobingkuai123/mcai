package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;

/** Creates a request-only projection without changing persisted history. */
public final class ProviderMetadataFilter {
    private ProviderMetadataFilter() {}

    public static ApiAdapter.Message filter(ApiAdapter.Message message, String currentProvider, String currentProtocol) {
        if (currentProvider != null && currentProtocol != null
                && currentProvider.equals(message.provider())
                && currentProtocol.equalsIgnoreCase(message.protocol())) {
            return message;
        }
        boolean opaque=java.util.Set.of("thinking","redacted_thinking","gemini_thought").contains(message.blockType());
        return new ApiAdapter.Message(message.role(),opaque?"":message.content());
    }
}
