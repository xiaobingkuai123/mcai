package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.InvalidConfigurationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LanguageManagerTest {
    @Test
    void acceptsLanguageIdsSuitableForResourceFilenames() {
        assertTrue(LanguageManager.isValidLanguageId("zh_CN"));
        assertTrue(LanguageManager.isValidLanguageId("fr-CA"));
        assertTrue(LanguageManager.isValidLanguageId("pt_BR"));
        assertFalse(LanguageManager.isValidLanguageId("../en_US"));
        assertFalse(LanguageManager.isValidLanguageId(""));
        assertFalse(LanguageManager.isValidLanguageId(null));
    }

    @Test
    void parsesExistingYamlStringMessageFormat() throws Exception {
        var config = LanguageManager.parseLanguage("greeting: '&aHello {name}'\n");
        assertEquals("&aHello {name}", config.getString("greeting"));
    }

    @Test
    void rejectsInvalidOrEmptyLanguageFiles() {
        assertThrows(InvalidConfigurationException.class,
                () -> LanguageManager.parseLanguage("greeting: [unterminated\n"));
        assertThrows(InvalidConfigurationException.class,
                () -> LanguageManager.parseLanguage("# no messages\n"));
        assertThrows(InvalidConfigurationException.class,
                () -> LanguageManager.parseLanguage("greeting: 42\n"));
    }
    @Test
    void configuredDefaultAppliesToMissingTranslationsAndConsole() throws Exception {
        var files = java.util.Map.of(
                "fr_ca", LanguageManager.parseLanguage("greeting: Bonjour\n"),
                "de_de", LanguageManager.parseLanguage("greeting: Hallo\nother: Willkommen\n"));
        assertEquals("Bonjour", LanguageManager.message(files, "auto", "de_de", "FR-ca", true, "greeting"));
        assertEquals("Hallo", LanguageManager.message(files, "auto", "de_de", "it-IT", true, "greeting"));
        assertEquals("Willkommen", LanguageManager.message(files, "auto", "de_de", "fr-CA", true, "other"));
        assertEquals("Bonjour", LanguageManager.message(files, "fr_ca", "de_de", "de-DE", true, "greeting"));
        assertEquals("Hallo", LanguageManager.message(files, "fr_ca", "de_de", null, false, "greeting"));
        assertEquals("Hallo", LanguageManager.message(files, "auto", "de_de", null, false, "greeting"));
    }
}
