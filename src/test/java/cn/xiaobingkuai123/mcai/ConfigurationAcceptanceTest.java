package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfigurationAcceptanceTest {
    @TempDir Path directory;
    private YamlConfiguration copy(String language) throws Exception {
        Path source = Path.of(language.equals("en_US") ? "src/main/config/en_US" : "src/main/resources");
        for (String file : RuntimeConfiguration.FILES) {
            Files.createDirectories(directory.resolve(file).getParent());
            Files.copy(source.resolve(file), directory.resolve(file), StandardCopyOption.REPLACE_EXISTING);
        }
        return RuntimeConfiguration.load(directory.toFile(), "config.yml");
    }
    private RuntimeConfiguration read(YamlConfiguration config) throws Exception {
        return RuntimeConfiguration.read(directory.toFile(), config, 1);
    }
    @Test void defaultsResolveExactModelsNativeControlsAndPlanAccessWithoutNetwork() throws Exception {
        for (String language : List.of("zh_CN", "en_US")) {
            var yaml = copy(language);
            yaml.set("ai.adapters.deepseek.api-key", "");
            yaml.set("ai.adapters.openai.api-key", "");
            var runtime = read(yaml);
            var defaultPlan = runtime.plan(ignored -> false);
            var vip = runtime.plan("mcai.group.vip"::equals);
            assertEquals("default", defaultPlan.id());
            assertEquals("vip", vip.id());
            for (String key : List.of("deepseek/off", "deepseek/low", "openai/fast"))
                assertTrue(runtime.accessible(defaultPlan, runtime.options.get(key)), key);
            for (String key : List.of("deepseek/high", "high/chatgpt")) {
                assertFalse(runtime.accessible(defaultPlan, runtime.options.get(key)), key);
                assertTrue(runtime.accessible(vip, runtime.options.get(key)), key);
            }
            assertEquals("deepseek", runtime.options.get("deepseek/off").adapter());
            assertEquals("deepseek-flash", runtime.options.get("deepseek/low").model());
            assertEquals("gpt-6.1-terra", runtime.options.get("openai/fast").model());
            assertEquals("disabled", runtime.options.get("deepseek/off").state());
            assertTrue(runtime.options.get("deepseek/low").parameters().contains("\"reasoning_effort\":\"low\""));
            assertTrue(runtime.options.get("openai/fast").parameters().contains("\"effort\":\"none\""));
            for (String group : List.of("gemini", "anthropic", "local")) assertFalse(runtime.groups.containsKey(group));
            assertTrue(runtime.options.values().stream().noneMatch(o -> o.model().contains("REPLACE_")));
            assertEquals("deepseek", yaml.getString("ai.public.adapter"));
            assertEquals("deepseek-flash", yaml.getString("ai.public.model"));
            assertEquals("disabled", yaml.getString("ai.public.thinking-state"));
            assertEquals("disabled", yaml.getString("ai.public.parameters.thinking.type"));
            // Filling one provider key leaves the other provider optional at configuration load.
            yaml.set("ai.adapters.deepseek.api-key", "fixture-deepseek");
            assertNotNull(read(yaml));
            yaml.set("ai.adapters.deepseek.api-key", "");
            yaml.set("ai.adapters.openai.api-key", "fixture-openai");
            assertNotNull(read(yaml));
        }
    }
    @Test void everyFileIsRequiredWithoutTouchingData() throws Exception {
        byte[] database = {0, 1, 2, 3};
        byte[] usage = "preserve-this-data".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(directory.resolve("sessions.db"), database);
        Files.write(directory.resolve("dayuse.yml"), usage);
        for (String file : RuntimeConfiguration.FILES) {
            var yaml = copy("en_US");
            Files.delete(directory.resolve(file));
            var missingCandidate = yaml;
            var missing = assertThrows(IllegalArgumentException.class, () -> read(missingCandidate));
            assertTrue(missing.getMessage().contains(file));
            assertArrayEquals(database, Files.readAllBytes(directory.resolve("sessions.db")));
            assertArrayEquals(usage, Files.readAllBytes(directory.resolve("dayuse.yml")));
        }
    }
    @Test void languageVariantsHaveIdenticalKeysTypesAndBusinessValuesAndSelectedCommentLanguage() throws Exception {
        for (String file : RuntimeConfiguration.FILES) {
            Path chinese = Path.of("src/main/resources", file), english = Path.of("src/main/config/en_US", file);
            assertTrue(Files.isRegularFile(chinese)); assertTrue(Files.isRegularFile(english));
            var zh = new YamlConfiguration(); zh.load(chinese.toFile());
            var en = new YamlConfiguration(); en.load(english.toFile());
            assertEquals(zh.getKeys(true), en.getKeys(true), file);
            for (String key : zh.getKeys(true)) {
                Object left = zh.get(key), right = en.get(key);
                if (left instanceof org.bukkit.configuration.ConfigurationSection) continue;
                assertEquals(left.getClass(), right.getClass(), file + ":" + key);
                boolean display = file.startsWith("gui/") && (key.endsWith(".text") || key.endsWith(".name") || key.endsWith(".lore") || key.endsWith(".title"));
                display |= key.endsWith(".name") || key.endsWith(".description") || key.endsWith("prompt.system");
                if (!display) assertEquals(left, right, file + ":" + key);
            }
            for (Path path : List.of(chinese, english)) {
                String comments = String.join("\n", Files.readAllLines(path).stream()
                        .map(String::stripLeading).filter(line -> line.startsWith("#")).toList());
                assertEquals(path.equals(chinese), comments.matches("(?s).*[\\p{IsHan}].*"), path.toString());
                assertFalse(comments.isBlank(), path.toString());
                assertFalse(comments.toLowerCase(Locale.ROOT).contains("bilingual"), path.toString());
            }
        }
    }
    @Test void enabledPlaceholdersAndNonMappingParametersAreRejected() throws Exception {
        var yaml = copy("en_US");
        var groups = RuntimeConfiguration.load(directory.toFile(), "groups.yml");
        groups.set("groups.gemini.enabled", true);
        groups.save(directory.resolve("groups.yml").toFile());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> read(yaml)).getMessage().contains(".model"));
        copy("en_US");
        groups = RuntimeConfiguration.load(directory.toFile(), "groups.yml");
        groups.set("groups.deepseek.options.off.parameters", List.of("invalid"));
        groups.save(directory.resolve("groups.yml").toFile());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> read(yaml)).getMessage().contains(".parameters"));
    }
    @Test void duplicateKeysAndInvalidGuiAppearanceFailAtLoad() throws Exception {
        var yaml=copy("en_US");
        Files.writeString(directory.resolve("groups.yml"),"groups: {}\ngroups: {}\n");
        assertTrue(assertThrows(IllegalArgumentException.class,()->read(yaml)).getMessage().contains("groups.yml"));
        copy("en_US");
        var gui=RuntimeConfiguration.load(directory.toFile(),"gui/java.yml");
        gui.set("defaults.material","AIR");gui.save(directory.resolve("gui/java.yml").toFile());
        assertTrue(assertThrows(IllegalArgumentException.class,()->read(yaml)).getMessage().contains("gui/java.yml:defaults.material"));
    }

    @Test void nestedNativeYamlPreservesNumbersBooleansArraysAndObjects() throws Exception {
        var yaml = copy("en_US");
        var groups = RuntimeConfiguration.load(directory.toFile(), "groups.yml");
        String path = "groups.deepseek.options.low.parameters.extension";
        groups.set(path + ".integer", 17);
        groups.set(path + ".decimal", 0.25);
        groups.set(path + ".boolean", false);
        groups.set(path + ".array", List.of(Map.of("value", 7), true, "literal"));
        groups.save(directory.resolve("groups.yml").toFile());
        var json = com.google.gson.JsonParser.parseString(read(yaml).options.get("deepseek/low").parameters()).getAsJsonObject().getAsJsonObject("extension");
        assertEquals(17, json.get("integer").getAsInt());
        assertEquals(0.25, json.get("decimal").getAsDouble());
        assertFalse(json.get("boolean").getAsBoolean());
        assertEquals(7, json.getAsJsonArray("array").get(0).getAsJsonObject().get("value").getAsInt());
        assertTrue(json.getAsJsonArray("array").get(1).getAsBoolean());
    }
}
