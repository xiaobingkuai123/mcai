package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;

/** Creates a request-only projection without changing persisted history. */
public final class ProviderMetadataFilter {
    private ProviderMetadataFilter() {}

    public static ApiAdapter.Message filter(ApiAdapter.Message message, String currentProvider, String currentProtocol) {
        if (currentProvider != null && currentProtocol != null
                && currentProvider.equalsIgnoreCase(message.provider())
                && currentProtocol.equalsIgnoreCase(message.protocol())) {
            return message;
        }
        return new ApiAdapter.Message(message.role(), message.content());
    }
}
