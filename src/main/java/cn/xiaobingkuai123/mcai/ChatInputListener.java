package cn.xiaobingkuai123.mcai;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

public class ChatInputListener implements Listener {
    private final McAI plugin;
    public ChatInputListener(McAI plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        String message = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        if (!plugin.waitingInputType.containsKey(player.getUniqueId())) {
            String question = plugin.publicAiManager.parseTrigger(message);
            if (question == null) return;
            event.setCancelled(true);
            plugin.publicAiManager.submit(player, question, new PublicAiManager.ChatPresentation(
                    event.message(), event.renderer(), java.util.Set.copyOf(event.viewers())));
            return;
        }
        event.setCancelled(true);

        plugin.schedulerAdapter.runTask(player, () -> {
            if (!player.isOnline()) return;
            String inputType = plugin.waitingInputType.remove(player.getUniqueId());
            if (inputType == null) return;

            if ("session-rename".equals(inputType)) {
                var rename = plugin.sessionRenameInputs.remove(player.getUniqueId());
                if (rename != null) rename.accept(message);
                return;
            }

            if (message.equalsIgnoreCase("c")
                    || message.equalsIgnoreCase("cancel")
                    || message.equals("取消")) {
                plugin.selectedChatMode.remove(player.getUniqueId());
                plugin.inputVersions.remove(player.getUniqueId());
                plugin.purchaseInputs.remove(player.getUniqueId());

                player.sendMessage(plugin.languages().get(player, "prefix")
                        + plugin.languages().get(player, "buy".equals(inputType)
                        ? "buy-input-cancelled" : "chat-input-cancelled"));
                return;
            }

            if ("buy".equals(inputType)) {
                plugin.economyManager.handlePurchaseInput(player, message);
                return;
            }
            if (!"chat".equals(inputType) || message.isBlank()) return;
            if (!player.hasPermission("mcai.use")) {
                player.sendMessage(plugin.languages().get(player, "no-permission"));
                return;
            }
            String mode = plugin.selectedChatMode.remove(player.getUniqueId());
            Long version=plugin.inputVersions.remove(player.getUniqueId());
            if(version==null||version!=plugin.runtime.version) {player.sendMessage(plugin.languages().get(player,"configuration-changed"));return;}
            if(mode==null) {player.sendMessage(plugin.languages().get(player,"invalid-command"));return;}
            plugin.chatManager.askPlayer(player, message, mode);
        });
    }
}
