package cn.xiaobingkuai123.mcai;

import java.util.List;

/** Resolved once on the player's entity scheduler; restoration always uses complete stored turns. */
record PrivateConversationPolicy(ConversationHistory.Mode mode,int rounds) {
    static PrivateConversationPolicy resolve(RuntimeConfiguration.Plan plan) {
        return new PrivateConversationPolicy(
            "accumulate".equals(plan.values().getString("sessions.mode","sliding"))?ConversationHistory.Mode.ACCUMULATE:ConversationHistory.Mode.SLIDING,
            plan.values().getInt("sessions.context-rounds",5));
    }
    ConversationHistory restore(List<ConversationHistory.Message> messages){return ConversationHistory.fromMessages(mode,rounds,messages);}
}
