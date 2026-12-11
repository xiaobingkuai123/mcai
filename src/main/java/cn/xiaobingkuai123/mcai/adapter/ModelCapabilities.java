package cn.xiaobingkuai123.mcai.adapter;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class ModelCapabilities {
    private static final Set<String> GPT6_OPTIONAL = Set.of("none", "low", "medium", "high", "xhigh", "max");
    private static final Set<String> GPT6_REQUIRED = Set.of("low", "medium", "high", "xhigh", "max");
    private static final Map<String, Set<String>> GPT6 = Map.of(
            "gpt-6-luna", GPT6_OPTIONAL, "gpt-6-sol", GPT6_OPTIONAL, "gpt-6.1-terra", GPT6_OPTIONAL,
            "gpt-6.1-sol", GPT6_REQUIRED, "gpt-6-astra", GPT6_REQUIRED,
            "gpt-6.2-astra", GPT6_REQUIRED, "gpt-6.2-sol", GPT6_REQUIRED);

    private static final Set<String> LEVELS = Set.of("low", "medium", "high");
    private static final Set<String> LEVELS_WITH_MINIMAL = Set.of("minimal", "low", "medium", "high");
    private static final Map<String, Gemini> GEMINI = Map.of(
            "gemini-3.8-flash", new Gemini(LEVELS, "low", 0),
            "gemini-3.7-flash", new Gemini(LEVELS, "low", 0),
            "gemini-3.6-flash", new Gemini(LEVELS_WITH_MINIMAL, "minimal", 0),
            "gemini-3.5-flash-lite", new Gemini(LEVELS_WITH_MINIMAL, "minimal", 0),
            "gemini-3.1-pro-preview", new Gemini(LEVELS, "low", 0),
            "gemini-3-flash-preview", new Gemini(LEVELS_WITH_MINIMAL, "minimal", 0),
            "gemini-2.5-pro", new Gemini(Set.of(), null, 128),
            "gemini-2.5-flash", new Gemini(Set.of(), null, 0),
            "gemini-2.5-flash-lite", new Gemini(Set.of(), null, 0));

    private static final Set<String> EXTENDED_EFFORTS = Set.of("low", "medium", "high", "xhigh", "max");
    private static final Map<String, Anthropic> ANTHROPIC = anthropicModels();

    private static Map<String, Anthropic> anthropicModels() {
        var models = new java.util.HashMap<String, Anthropic>();
        register(models, new Anthropic(false, false, false, false, true, LEVELS),
                "claude-3-haiku", "claude-3-opus", "claude-3-sonnet", "claude-3-5-haiku", "claude-3-5-sonnet");
        register(models, new Anthropic(false, false, true, false, true, LEVELS),
                "claude-3-7-sonnet", "claude-haiku-4-5");
        register(models, new Anthropic(false, false, true, false, false, LEVELS),
                "claude-opus-4", "claude-opus-4-1", "claude-opus-4-5", "claude-sonnet-4", "claude-sonnet-4-5");
        register(models, new Anthropic(true, false, false, false, false, LEVELS),
                "claude-opus-5", "claude-haiku-5-5");
        register(models, new Anthropic(true, false, false, false, false, EXTENDED_EFFORTS),
                "claude-opus-4-6", "claude-opus-4-7", "claude-opus-4-8", "claude-sonnet-4-6", "claude-sonnet-5");
        register(models, new Anthropic(true, true, false, false, false, EXTENDED_EFFORTS),
                "claude-opus-5-5", "claude-fable-5-1", "claude-mythos-5-1", "claude-fable-5-2", "claude-mythos-5-2");
        register(models, new Anthropic(true, true, false, true, false, EXTENDED_EFFORTS), "claude-sonnet-5-5");
        return Map.copyOf(models);
    }

    private static void register(Map<String, Anthropic> models, Anthropic capabilities, String... ids) {
        for (String id : ids) models.put(id, capabilities);
    }

    static Anthropic anthropic(String model) {
        String id = normalize(model).replaceFirst("-(?:[0-9]{8}|latest)$", "");
        Anthropic capabilities = ANTHROPIC.get(id);
        if (capabilities == null) {
            throw new IllegalArgumentException("Anthropic model '" + model + "' has no registered thinking capabilities");
        }
        return capabilities;
    }

    record Anthropic(boolean adaptive, boolean mandatory, boolean budget, boolean betweenTools,
                     boolean temperature, Set<String> efforts) {}

    private ModelCapabilities() {}

    static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    static OpenAiChat openAiChat(String model) {
        String id = normalize(model);
        Set<String> efforts = GPT6.get(id);
        if (efforts != null) return new OpenAiChat(true, efforts);
        return new OpenAiChat(id.matches("o[1-9](?:-.*)?") || id.startsWith("gpt-5"), Set.of());
    }

    static Gemini gemini(String model) {
        String id = normalize(model).replaceFirst("^models/", "");
        Gemini capabilities = GEMINI.get(id);
        if (capabilities == null) {
            throw new IllegalArgumentException("Gemini model '" + model + "' has no registered thinking capabilities");
        }
        return capabilities;
    }

    record OpenAiChat(boolean reasoning, Set<String> efforts) {
        String tokenLimitField() { return reasoning ? "max_completion_tokens" : "max_tokens"; }

        void validateEffort(String model, String effort) {
            if (!efforts.isEmpty() && !efforts.contains(effort)) {
                throw new IllegalArgumentException("Unsupported reasoning_effort '" + effort
                        + "' for OpenAI model '" + model + "'. Supported values: " + efforts);
            }
        }
    }

    record Gemini(Set<String> levels, String minimumLevel, int minimumBudget) {}
}
