package cn.xiaobingkuai123.mcai.adapter;

import java.net.http.HttpRequest;
import java.util.List;

public interface ApiAdapter {
    record Message(String role, String content, String blockType, String signature,
                   String provider, String protocol, String providerMetadataJson) {
        public Message(String role, String content, String blockType, String signature) {
            this(role, content, blockType, signature, null, null, "{}");
        }
        public Message {
            if (providerMetadataJson == null) providerMetadataJson = "{}";
        }
        public Message(String role, String content) { this(role, content, "text", null); }
        public Message(String role, String content, String blockType) { this(role, content, blockType, null); }
    }
    enum CompletionStatus { COMPLETED, INCOMPLETE, REFUSED, BLOCKED, PAUSED, CONTINUATION, UNSUPPORTED, FAILED }
    record CacheUsage(String field, long hitTokens, long missTokens) {}
    record TokenUsage(Long inputTokens, Long outputTokens, Long totalTokens, Long cachedInputTokens,
                      Long cacheCreationInputTokens, Long reasoningTokens, String source, boolean complete) {}
    record AdapterResponse(String content, String reasoning, CacheUsage cacheUsage, String reasoningSignature,
                           List<Message> contentBlocks, CompletionStatus completionStatus, String finishReason,
                           TokenUsage tokenUsage, String generatedTitle, String providerMetadataJson, String continuationToken) {
        public AdapterResponse(String content, String reasoning, CacheUsage cacheUsage, String reasoningSignature,
                               List<Message> contentBlocks, CompletionStatus completionStatus, String finishReason,
                               TokenUsage tokenUsage, String generatedTitle, String providerMetadataJson) {
            this(content, reasoning, cacheUsage, reasoningSignature, contentBlocks, completionStatus, finishReason,
                    tokenUsage, generatedTitle, providerMetadataJson, null);
        }
        @Override public String toString() {
            return "AdapterResponse[completionStatus=" + completionStatus + "]";
        }
        public AdapterResponse(String content, String reasoning, CacheUsage cacheUsage, String reasoningSignature,
                               List<Message> contentBlocks, CompletionStatus completionStatus, String finishReason,
                               TokenUsage tokenUsage) {
            this(content, reasoning, cacheUsage, reasoningSignature, contentBlocks, completionStatus,
                    finishReason, tokenUsage, null, "{}");
        }
        public AdapterResponse {
            contentBlocks = contentBlocks == null ? List.of() : List.copyOf(contentBlocks);
            java.util.Objects.requireNonNull(completionStatus);
            if (providerMetadataJson == null) providerMetadataJson = "{}";
        }
        public boolean accepted() { return completionStatus == CompletionStatus.COMPLETED || completionStatus == CompletionStatus.REFUSED; }
        public AdapterResponse(String content, String reasoning, CacheUsage cacheUsage, String reasoningSignature, List<Message> contentBlocks) {
            this(content, reasoning, cacheUsage, reasoningSignature, contentBlocks, CompletionStatus.COMPLETED, null, null);
        }
        public AdapterResponse(String content, String reasoning, CacheUsage cacheUsage, String reasoningSignature) {
            this(content, reasoning, cacheUsage, reasoningSignature, List.of());
        }
        public AdapterResponse(String content, String reasoning) { this(content, reasoning, null, null); }
        public AdapterResponse(String content, String reasoning, CacheUsage cacheUsage) { this(content, reasoning, cacheUsage, null); }
    }
    HttpRequest buildRequest(String baseUrl, String apiKey, String model, int maxTokens,
                             List<Message> messages, boolean isThinking) throws Exception;
    default HttpRequest buildRequest(String baseUrl, String apiKey, String model,
                                     List<Message> messages, ApiRequestOptions options) throws Exception {
        return buildRequest(baseUrl, apiKey, model, options.maxTokens(), messages, options.thinkingEnabled());
    }
    String protocolId();
    AdapterResponse parseResponse(String responseBody) throws Exception;
}
