package cn.xiaobingkuai123.mcai;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.jar.JarFile;

public class LanguageManager {
    private static final String AUTO = "auto";
    private static final String LANGUAGE_ID_PATTERN = "[A-Za-z0-9_-]+";

    private final McAI plugin;
    private record Languages(String mode, String defaultLanguage, Map<String, FileConfiguration> files) {}
    private volatile Languages languages = new Languages(AUTO, "", Map.of());

    public LanguageManager(McAI plugin) {
        this.plugin = plugin;
        reload();
    }

    public synchronized void reload() {
        Path directory = plugin.getDataFolder().toPath().resolve("lang");
        var filenames = new TreeSet<String>();
        try (var jar = new JarFile(plugin.pluginFile())) {
            jar.stream().map(entry -> entry.getName()).filter(name -> name.startsWith("lang/"))
                    .map(name -> name.substring(5)).filter(LanguageManager::isLanguageFile).forEach(filenames::add);
        } catch (IOException error) {
            plugin.getLogger().warning("Unable to list packaged language files: " + error.getMessage());
        }
        var configs = new HashMap<String, FileConfiguration>();
        for (String filename : filenames) {
            try (var resource = plugin.getResource("lang/" + filename)) {
                if (resource == null) continue;
                byte[] bytes = resource.readAllBytes();
                configs.put(fileId(filename), parseLanguage(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
                Path file = directory.resolve(filename);
                if (Files.notExists(file)) {
                    Files.createDirectories(directory);
                    Files.write(file, bytes, java.nio.file.StandardOpenOption.CREATE_NEW);
                }
            } catch (IOException | InvalidConfigurationException error) {
                plugin.getLogger().warning("Unable to load packaged language file " + filename + ": " + error.getMessage());
            }
        }
        if (Files.isDirectory(directory)) {
            try (var files = Files.list(directory)) {
                for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                    String filename = file.getFileName().toString();
                    if (!isLanguageFile(filename)) continue;
                    try {
                        var config = parseLanguage(Files.readString(file));
                        config.setDefaults(configs.getOrDefault(fileId(filename), new YamlConfiguration()));
                        configs.put(fileId(filename), config);
                    } catch (IOException | InvalidConfigurationException error) {
                        throw new IllegalArgumentException("lang/"+filename+": invalid language configuration",error);
                    }
                }
            } catch (IOException error) {
                plugin.getLogger().warning("Unable to list language files: " + error.getMessage());
            }
        }
        String mode = normalize(plugin.getConfig().getString("language", AUTO).strip());
        String defaultLanguage = normalize(plugin.getConfig().getString("default-language", "").strip());
        if (!configs.containsKey(defaultLanguage)) {
            throw new IllegalArgumentException("config.yml:default-language: must name an available language file");
        }
        if (!AUTO.equals(mode) && !configs.containsKey(mode)) {
            throw new IllegalArgumentException("config.yml:language: must name an available language file or auto");
        }
        languages = new Languages(mode, defaultLanguage, Map.copyOf(configs));
    }

    private static boolean isLanguageFile(String filename) {
        return filename.endsWith(".yml") && isValidLanguageId(filename.substring(0, filename.length() - 4))
                && !AUTO.equals(fileId(filename));
    }

    private static String fileId(String filename) {
        return normalize(filename.substring(0, filename.length() - 4));
    }

    private static String normalize(String id) {
        return id == null ? "" : id.replace('-', '_').toLowerCase(Locale.ROOT);
    }

    static String message(Map<String, FileConfiguration> files, String mode, String defaultLanguage, String locale, boolean player, String key) {
        var selected = player ? files.get(AUTO.equals(mode) ? normalize(locale) : mode) : null;
        var fallback = files.get(defaultLanguage);
        String text = selected == null ? null : selected.getString(key);
        if (text == null) text = fallback == null ? key : fallback.getString(key, key);
        return ChatColor.translateAlternateColorCodes('&', text);
    }

    static FileConfiguration parseLanguage(String yaml) throws InvalidConfigurationException {
        YamlConfiguration config = new YamlConfiguration();
        var options=new org.yaml.snakeyaml.LoaderOptions();options.setAllowDuplicateKeys(false);
        try {new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(options)).load(yaml);}
        catch(RuntimeException invalid){throw new InvalidConfigurationException("Duplicate keys or invalid language YAML");}
        config.loadFromString(yaml);
        if (config.getKeys(false).isEmpty()) {
            throw new InvalidConfigurationException("Language file must contain message entries");
        }
        for (String key : config.getKeys(false)) {
            if (!(config.get(key) instanceof String)) {
                throw new InvalidConfigurationException("Language entry '" + key + "' must be a string");
            }
        }
        return config;
    }

    static boolean isValidLanguageId(String language) {
        return language != null && language.matches(LANGUAGE_ID_PATTERN);
    }

    @FunctionalInterface
    interface Messages {
        String get(String key, String... placeholders);
    }

    private String recipientLocale(CommandSender recipient, Languages snapshot) {
        String locale = null;
        if (AUTO.equals(snapshot.mode()) && recipient instanceof Player player) {
            if (plugin.isFloodgateEnabled() && plugin.isBedrockPlayer(player)) {
                try {
                    var bedrock = plugin.getFloodgateApi().getPlayer(player.getUniqueId());
                    if (bedrock != null) locale = bedrock.getLanguageCode();
                } catch (RuntimeException | LinkageError unavailable) { /* use client locale */ }
            }
            if (locale == null || locale.isBlank()) locale = player.locale().toLanguageTag();
        }
        return locale;
    }

    String templateLanguage(CommandSender recipient) {
        var snapshot=languages;
        String selected=AUTO.equals(snapshot.mode())?normalize(recipientLocale(recipient,snapshot)):snapshot.mode();
        return snapshot.files().containsKey(selected)?selected:snapshot.defaultLanguage();
    }

    Messages forRecipient(CommandSender recipient) {
        var snapshot=languages;
        String locale=recipientLocale(recipient,snapshot);
        String selectedLocale = locale;
        return (key, placeholders) -> format(message(snapshot.files(), snapshot.mode(), snapshot.defaultLanguage(), selectedLocale, recipient instanceof Player, key), placeholders);
    }

    public String get(String key, String... placeholders) {
        return forRecipient(null).get(key, placeholders);
    }

    String get(CommandSender recipient, String key, String... placeholders) {
        return forRecipient(recipient).get(key, placeholders);
    }

    private static String format(String message, String[] placeholders) {
        for (int i = 0; i + 1 < placeholders.length; i += 2) {
            message = message.replace("{" + placeholders[i] + "}", placeholders[i + 1]);
        }
        return message;
    }
}
