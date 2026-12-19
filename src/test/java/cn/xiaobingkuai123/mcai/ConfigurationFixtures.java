package cn.xiaobingkuai123.mcai;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.FileConfiguration;

final class ConfigurationFixtures {
    static RuntimeConfiguration prepare(McAI plugin, FileConfiguration config) {
        return plugin.prepareConfigurationCandidate(config, () -> new LanguageManager(plugin) {
            @Override public synchronized void reload() {}
            @Override public String get(String key, String... values) {
                if ("public-ai-context".equals(key)) return values[5];
                String text = key;
                for (String value : values) text += " " + value;
                return text;
            }
            @Override String get(CommandSender sender, String key, String... values) { return get(key, values); }
        }, () -> new SoundManager(plugin) {
            @Override public void playThinkingStart(Player player) {}
            @Override public void playAnswer(Player player) {}
        });
    }
    static void initialize(McAI plugin) throws Exception {
        var field = McAI.class.getDeclaredField("retiredConfigurations");
        field.setAccessible(true); field.set(plugin, new java.util.HashSet<>());
        field = McAI.class.getDeclaredField("isReloading");
        field.setAccessible(true); field.set(plugin, new java.util.concurrent.atomic.AtomicBoolean());
    }
}
