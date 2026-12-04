package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.ConfigurationSection;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class SessionDisplay {
    private static final String PATH = "ai.sessions.display.";
    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss XXX", Locale.ROOT);

    private SessionDisplay() {}

    static boolean showProviderAndModel(ConfigurationSection config, boolean admin) {
        return visible(config, "provider-model", admin);
    }

    static boolean showTitleStatus(ConfigurationSection config, boolean admin) {
        return visible(config, "title-status", admin);
    }

    private static boolean visible(ConfigurationSection config, String key, boolean admin) {
        return switch (config.getString(PATH + key, "all").strip().toLowerCase(Locale.ROOT)) {
            case "all" -> true;
            case "admin-only" -> admin;
            default -> false;
        };
    }

    static String titleStatusKey(String status) {
        return switch (status) {
            case "NOT_STARTED" -> "gui-session-title-not-started";
            case "GENERATING" -> "gui-session-title-pending";
            case "READY" -> "gui-session-title-ready";
            case "FALLBACK" -> "gui-session-title-fallback";
            default -> "gui-session-title-unknown";
        };
    }

    static ZoneId zone(ConfigurationSection config, ZoneId serverZone) {
        String value = config.getString(PATH + "time-zone", "auto").strip();
        if (value.equalsIgnoreCase("auto")) return serverZone;
        try {
            return ZoneId.of(value);
        } catch (DateTimeException invalidZone) {
            throw new IllegalArgumentException("Invalid ai.sessions.display.time-zone: " + value, invalidZone);
        }
    }

    static String timestamp(long epochMillis, ZoneId zone) {
        return TIMESTAMP.withZone(zone).format(Instant.ofEpochMilli(epochMillis));
    }
}
