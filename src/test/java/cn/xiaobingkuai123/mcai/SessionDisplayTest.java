package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

class SessionDisplayTest {
    @Test void visibilityModesUseTheViewerPermission() {
        var config = new YamlConfiguration();
        String path = "ai.sessions.display.provider-model";
        assertTrue(SessionDisplay.showProviderAndModel(config, false));
        config.set(path, "none");
        assertFalse(SessionDisplay.showProviderAndModel(config, true));
        config.set(path, "admin-only");
        assertFalse(SessionDisplay.showProviderAndModel(config, false));
        assertTrue(SessionDisplay.showProviderAndModel(config, true));
        config.set(path, "invalid");
        assertFalse(SessionDisplay.showProviderAndModel(config, true));
    }

    @Test void titleStatusesAreLocalizedAndFollowTheirOwnVisibilitySetting() throws Exception {
        var config = new YamlConfiguration();
        var path = "ai.sessions.display.title-status";
        assertTrue(SessionDisplay.showTitleStatus(config, false));
        config.set(path, "none");
        assertFalse(SessionDisplay.showTitleStatus(config, true));
        assertTrue(SessionDisplay.showProviderAndModel(config, false));
        config.set(path, "admin-only");
        assertFalse(SessionDisplay.showTitleStatus(config, false));
        assertTrue(SessionDisplay.showTitleStatus(config, true));
        for (String lang : new String[]{"en_US", "zh_CN"}) {
            var file = java.nio.file.Path.of("src/main/resources/lang", lang + ".yml");
            var translations = LanguageManager.parseLanguage(java.nio.file.Files.readString(file));
            assertTrue(translations.getString("gui-session-title-status").contains("{value}"));
            for (String status : new String[]{"NOT_STARTED", "GENERATING", "READY", "FALLBACK", "unexpected"}) {
                assertNotNull(translations.getString(SessionDisplay.titleStatusKey(status)));
            }
        }
    }

    @Test void automaticZoneUsesTheServerZoneAndInvalidValuesAreRejected() {
        var config = new YamlConfiguration();
        var server = ZoneId.of("Europe/Berlin");
        String path = "ai.sessions.display.time-zone";
        assertEquals(server, SessionDisplay.zone(config, server));
        config.set(path, "auto");
        assertEquals(server, SessionDisplay.zone(config, server));
        for (String value : new String[]{"auto-server", "auto-player", "", "invalid-zone"}) {
            config.set(path, value);
            assertThrows(IllegalArgumentException.class, () -> SessionDisplay.zone(config, server), value);
        }
    }

    @Test void explicitZonesUseActualOffsetsAtTimestamp() {
        var config = new YamlConfiguration();
        var server = ZoneId.of("UTC");
        String path = "ai.sessions.display.time-zone";
        config.set(path, "America/New_York");
        var zone = SessionDisplay.zone(config, server);
        assertEquals("2026-07-01 08:00:00 -04:00", SessionDisplay.timestamp(Instant.parse("2026-07-01T12:00:00Z").toEpochMilli(), zone));
        assertEquals("2026-01-01 07:00:00 -05:00", SessionDisplay.timestamp(Instant.parse("2026-01-01T12:00:00Z").toEpochMilli(), zone));
        config.set(path, "+08:00");
        assertEquals(ZoneId.of("+08:00"), SessionDisplay.zone(config, server));
    }

    @Test void fourRowsUseOnlyTheOuterSlotsForDecoration() {
        assertEquals(36, JavaMainMenu.SIZE);
        for (int slot : new int[]{0, 8, 9, 17, 18, 26, 27, 29, 31, 33, 35}) {
            assertTrue(JavaMainMenu.isBorderSlot(slot));
        }
        for (int slot : new int[]{-1, 10, 12, 14, 16, 20, 21, 22, 23, 24, 36}) {
            assertFalse(JavaMainMenu.isBorderSlot(slot));
        }
    }

    @org.junit.jupiter.api.Test void displayPaginationPreservesUnicodeEmptyLinesAndBookOverflow() {
        String unicode = "\u4e2d\ud83d\ude00";
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(unicode, "", unicode, ""),
                DisplayText.lines(unicode + "\r\n\r" + unicode + "\n", 2));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(""), DisplayText.bookPages(""));
        String longText = unicode.repeat(10_000);
        var pages = DisplayText.bookPages(longText);
        org.junit.jupiter.api.Assertions.assertTrue(pages.size() > 100);
        org.junit.jupiter.api.Assertions.assertEquals(longText, String.join("", pages).replace("\n", ""));
        org.junit.jupiter.api.Assertions.assertEquals(longText, String.join("", DisplayText.chunks(longText, 501)));
    }
}
