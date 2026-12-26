package cn.xiaobingkuai123.mcai;
import org.bukkit.event.*;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import java.util.UUID;

public class PlayerQuitListener implements Listener {
    private final McAI plugin;
    public PlayerQuitListener(McAI plugin) { this.plugin = plugin; }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        var player = event.getPlayer();
        UUID id = player.getUniqueId();
        if (player.hasPermission("mcai.use")) plugin.sessions.getActiveConversation(ConversationOwner.player(id));
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        plugin.publicAiManager.onViewerQuit(event.getPlayer());
        plugin.publicAiManager.onPlayerQuit(playerId);

        PlayerStreamOutput output = plugin.activeStreamOutputs.remove(playerId);
        if (output != null) {
            output.closeNow();
        }

        synchronized (plugin.playerHistoryLock(playerId)) {
            plugin.invalidatePlayerRequests(playerId);
        }
        plugin.sessionViews.remove(playerId);
        plugin.rateLimiter.remove(playerId);
        plugin.waitingInputType.remove(playerId);
        plugin.sessionRenameInputs.remove(playerId);
        plugin.selectedChatMode.remove(playerId);
        plugin.inputVersions.remove(playerId);
        plugin.purchaseInputs.remove(playerId);

    }
}
