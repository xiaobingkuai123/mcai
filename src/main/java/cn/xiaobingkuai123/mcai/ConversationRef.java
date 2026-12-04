package cn.xiaobingkuai123.mcai;

public record ConversationRef(long id, ConversationOwner owner, int historyNo, String title,
                              String titleStatus, long createdAt, long updatedAt,
                              String lastProvider, String lastModel, int roundCount) {}
