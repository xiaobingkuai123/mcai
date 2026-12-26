package cn.xiaobingkuai123.mcai;

public record ConversationRef(SessionStamp stamp, String title,
                              String titleStatus, long createdAt, long updatedAt,
                              String lastProvider, String lastModel, int roundCount) {
    public SessionKey key() { return stamp.key(); }
    public ConversationOwner owner() { return key().owner(); }
    public int sessionNo() { return key().number(); }
}
