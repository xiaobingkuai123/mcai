package cn.xiaobingkuai123.mcai;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

public final class PlayerStreamOutput {
    private final McAI plugin; private final Player player;
    private final SchedulerAdapter scheduler;
    private final java.util.function.BooleanSupplier enabled;
    private final java.util.function.Function<String, String> label;
    private final Runnable answerSound;
    private final java.util.logging.Logger logger;
    private final long updateTicks; private final int windowChars; private final boolean showReasoning; private final long bossbarHoldTicks;
    private final int reasoningBufferPoints;
    private final AtomicBoolean earlyFlushScheduled = new AtomicBoolean();
    private final AtomicBoolean closed=new AtomicBoolean(false), pumpStarted=new AtomicBoolean(false);
    private final ConcurrentLinkedQueue<String> pendingReasoningChunks=new ConcurrentLinkedQueue<>();
    private final StringBuilder pendingChatReasoning=new StringBuilder();
    private boolean reasoningLabelSent;
    private static final class PreviewState { final boolean answering; final String text; PreviewState(boolean a,String t){answering=a;text=t;} }
    private volatile PreviewState previewState=new PreviewState(false,"");
    private BossBar bar; private boolean displayedAnswerPhase; private long lastTickErrorLog;
    public PlayerStreamOutput(McAI plugin, Player player) { this(plugin,player,plugin.getConfig()); }
    PlayerStreamOutput(McAI plugin,Player player,org.bukkit.configuration.ConfigurationSection configuration) {
        this(plugin,player,configuration,plugin.languages(),plugin.sounds());
    }
    PlayerStreamOutput(McAI plugin,Player player,org.bukkit.configuration.ConfigurationSection configuration,LanguageManager language,SoundManager sounds) {
        this(plugin, player, plugin.schedulerAdapter, generationValid(plugin, player.getUniqueId()), key -> language.get(player, key),
                () -> sounds.playAnswer(player), plugin.getLogger(),
                configuration.getLong("ai.personal.streaming.update-ticks", 4),
                configuration.getInt("ai.personal.streaming.preview-code-points", 48),
                configuration.getBoolean("ai.personal.streaming.show-thinking-in-chat", true),
                configuration.getLong("ai.personal.streaming.bossbar-hold-ticks", 40),
                StreamFlushPolicy.bufferPoints(configuration, "ai.personal.streaming.reasoning-buffer-code-points"));
    }

    private static java.util.function.BooleanSupplier generationValid(McAI plugin, java.util.UUID id) {
        long generation = plugin.playerHistoryGeneration(id);
        return () -> plugin.isEnabled() && plugin.playerHistoryGeneration(id) == generation;
    }

    // Same output path with an injectable scheduler for acceptance tests.
    PlayerStreamOutput(McAI plugin, Player player, SchedulerAdapter scheduler,
            java.util.function.BooleanSupplier enabled, java.util.function.Function<String, String> label,
            Runnable answerSound, java.util.logging.Logger logger,
            long updateTicks, int windowChars, boolean showReasoning, long holdTicks, int reasoningBufferPoints) {
        this.plugin=plugin; this.player=player; this.scheduler=scheduler; this.enabled=enabled;
        this.label=label; this.answerSound=answerSound; this.logger=logger;
        this.updateTicks=Math.max(1,Math.min(4,updateTicks));
        this.windowChars=Math.max(1,Math.min(64,windowChars));
        this.reasoningBufferPoints = reasoningBufferPoints;
        this.showReasoning=showReasoning; this.bossbarHoldTicks=Math.max(0,holdTicks);
    }
    public boolean isClosed(){return closed.get();}
    public void start(){scheduler.runTask(player,()->{if(closed.get()||!enabled.getAsBoolean()||!player.isOnline())return;if(!pumpStarted.compareAndSet(false,true))return;tick();});}
    public synchronized void accept(AiStreamClient.Delta delta){
        if(closed.get() || !enabled.getAsBoolean())throw new CancellationException("Player stream closed");
        if(delta.reasoning()!=null&&!delta.reasoning().isEmpty()){
            if (showReasoning) {
                pendingReasoningChunks.offer(delta.reasoning());
                if (reasoningBufferPoints > 0 || StreamFlushPolicy.hasNewline(delta.reasoning())) scheduleEarlyReasoningFlush();
            }
            if (!previewState.answering) {
                if (!java.util.Objects.equals(previewSegment, delta.segmentId())) {
                    previewSegment = delta.segmentId();
                    previewState = new PreviewState(false, "");
                }
                appendPreview(delta.reasoning());
                schedulePump();
            }
        }
        if(delta.content()!=null&&!delta.content().isEmpty()){ if(!previewState.answering)previewState=new PreviewState(true,""); appendPreview(delta.content()); schedulePump(); }
    }
    private String previewSegment;

    private void appendPreview(String delta){String cleaned=ChatColor.stripColor(delta);if(cleaned==null||cleaned.isEmpty())return;cleaned=cleaned.replaceAll("[\\r\\n\\t\\p{Cntrl}]+"," ");PreviewState p=previewState;String combined=p.text+cleaned;int count=combined.codePointCount(0,combined.length());if(count>windowChars)combined=combined.substring(combined.offsetByCodePoints(0,count-windowChars));previewState=new PreviewState(p.answering,combined);}
    private void schedulePump(){if(!pumpStarted.compareAndSet(false,true))return;scheduler.runTask(player,this::tick);}
    private void tick(){if(closed.get()||!enabled.getAsBoolean())return;try{if(!player.isOnline()){closeNow();return;}flushReasoningChat(false);PreviewState snap=previewState;boolean answer=snap.answering;String title=ChatColor.stripColor(label.apply(answer?"stream-answer-title":"stream-thinking-title"));Component name=Component.text(title+(snap.text.isEmpty()?"":" · "+snap.text));if(bar==null){displayedAnswerPhase=answer;bar=BossBar.bossBar(name,1.0f,answer?BossBar.Color.BLUE:BossBar.Color.PURPLE,BossBar.Overlay.PROGRESS);player.showBossBar(bar);}else{if(displayedAnswerPhase!=answer){displayedAnswerPhase=answer;bar.color(answer?BossBar.Color.BLUE:BossBar.Color.PURPLE);}bar.name(name);}}catch(RuntimeException e){long now=System.currentTimeMillis();if(now-lastTickErrorLog>5000){lastTickErrorLog=now;logger.warning("BossBar tick failed: "+e.getClass().getSimpleName());}}if(!closed.get()&&enabled.getAsBoolean())try{scheduler.runTaskLater(player,this::tick,updateTicks);}catch(RuntimeException e){try{hideBar();}catch(RuntimeException ignored){}}}
    private void scheduleEarlyReasoningFlush() {
        if (!earlyFlushScheduled.compareAndSet(false, true)) return;
        scheduler.runTask(player, () -> {
            earlyFlushScheduled.set(false);
            if (!closed.get() && enabled.getAsBoolean() && player.isOnline()) flushReasoningChat(false);
        }, () -> earlyFlushScheduled.set(false));
    }

    private void flushReasoningChat(boolean force){
        String chunk;
        while ((chunk = pendingReasoningChunks.poll()) != null) pendingChatReasoning.append(chunk);
        if (pendingChatReasoning.isEmpty()) return;
        if (!force && !StreamFlushPolicy.ready(pendingChatReasoning, reasoningBufferPoints)) return;

        String text = pendingChatReasoning.toString();
        if (!text.isBlank()) {
            if (!reasoningLabelSent) {
                player.sendMessage(label.apply("reasoning-summary-label"));
                reasoningLabelSent = true;
            }
            sendBody(player, text, ChatColor.GRAY);
        }
        pendingChatReasoning.setLength(0);
    }
    private static void sendBody(Player player, String text, ChatColor color) {
        for (String line : DisplayText.lines(text, 240)) {
            if (!line.isEmpty()) player.sendMessage(color.toString() + line);
        }
    }
    public void finish(String answer,String fullReasoning){scheduler.runTask(player,()->{if(!enabled.getAsBoolean()||!closed.compareAndSet(false,true))return;try{if(!player.isOnline()){pendingReasoningChunks.clear();return;}if(showReasoning&&pendingReasoningChunks.isEmpty()&&pendingChatReasoning.isEmpty()&&!reasoningLabelSent&&fullReasoning!=null&&!fullReasoning.isBlank())pendingReasoningChunks.offer(fullReasoning);flushReasoningChat(true);answerSound.run();player.sendMessage(label.apply("answer-label"));sendBody(player,answer,ChatColor.WHITE);}finally{scheduleHide();}});}
    public void fail(String message){scheduler.runTask(player,()->{if(!enabled.getAsBoolean()||!closed.compareAndSet(false,true))return;try{if(enabled.getAsBoolean()&&player.isOnline()){flushReasoningChat(true);player.sendMessage(message);}}finally{scheduleHide();}});}
    private void scheduleHide(){BossBar finalBar=bar;if(finalBar==null)return;if(bossbarHoldTicks<=0){hideBar();return;}scheduler.runTaskLater(player,()->{if(enabled.getAsBoolean()&&player.isOnline()&&bar==finalBar){player.hideBossBar(finalBar);bar=null;}},bossbarHoldTicks);}
    public synchronized void closeNow(){closed.set(true);pendingReasoningChunks.clear();pendingChatReasoning.setLength(0);hideBar();} public synchronized void closeOnDisable(){closed.set(true);pendingReasoningChunks.clear();}
    private void hideBar(){if(bar!=null){player.hideBossBar(bar);bar=null;}}
    public static void sendText(McAI plugin, Player player, String labelKey, String text, ChatColor color) {
        sendText(plugin.languages(),player,labelKey,text,color);
    }
    static void sendText(LanguageManager language,Player player,String labelKey,String text,ChatColor color) {
        player.sendMessage(language.get(player, labelKey));
        if (text != null && !text.isBlank()) sendBody(player, text, color);
    }
}
