package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.ConfigurationSection;

final class StreamFlushPolicy {
    private StreamFlushPolicy() {}

    static int bufferPoints(ConfigurationSection config, String path) {
        String value = config.getString(path, "auto").strip();
        if ("auto".equalsIgnoreCase(value)) return 0;
        return parsePositiveBufferPoints(path, value, "auto or a positive integer");
    }

    static int positiveBufferPoints(ConfigurationSection config, String path, int defaultPoints) {
        return parsePositiveBufferPoints(path, config.getString(path, Integer.toString(defaultPoints)).strip(),
                "a positive integer");
    }

    private static int parsePositiveBufferPoints(String path, String value, String expected) {
        try {
            int points = Integer.parseInt(value);
            if (points > 0) return points;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException(path + " must be " + expected);
    }

    static boolean hasNewline(String text) {
        return text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0;
    }

    static boolean ready(StringBuilder text, int points) {
        return text.indexOf("\n") >= 0 || text.indexOf("\r") >= 0
                || points > 0 && text.codePointCount(0, text.length()) >= points;
    }
}
