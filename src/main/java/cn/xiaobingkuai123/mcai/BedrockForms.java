package cn.xiaobingkuai123.mcai;
import org.bukkit.entity.Player;

/** Floodgate entry points; optional form classes are only used for Bedrock players. */
public final class BedrockForms {
    private BedrockForms() {}
    public static void openMainMenu(McAI plugin,Player player){GroupMenus.main(plugin,player);}
    public static void openNextRoundForm(McAI plugin,Player player){plugin.openNextRoundPrompt(player);}
}
