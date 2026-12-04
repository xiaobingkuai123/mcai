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
        long generation = plugin.playerHistoryGeneration(id);
        plugin.sessions.loadActiveSession(ConversationOwner.player(id)).whenComplete((session, error) -> {
            if (error != null || !plugin.isEnabled()) return;
            plugin.schedulerAdapter.runTask(player, () -> {
                if (!player.isOnline() || !player.hasPermission("mcai.use")) return;
                synchronized (plugin.playerHistoryLock(id)) {
                    if (plugin.playerHistoryGeneration(id) != generation || plugin.activePlayerRequests.containsKey(id)) return;
                    plugin.activeSessionIds.put(id, session.ref().id());
                    plugin.conversationMemories.put(id, ConversationHistory.fromMessages(plugin.historyMode,
                            plugin.economyManager.getConversationRoundLimit(player), session.messages()));
                }
            });
        });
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
            plugin.conversationMemories.remove(playerId);
            plugin.activeSessionIds.remove(playerId);
        }
        plugin.sessionViews.remove(playerId);
        plugin.rateLimiter.remove(playerId);
        plugin.waitingInputType.remove(playerId);
        plugin.sessionRenameInputs.remove(playerId);
        plugin.selectedChatMode.remove(playerId);
        plugin.isProMode.remove(playerId);
    }
}
