package cn.xiaobingkuai123.mcai;

import java.util.Objects;

/** The complete address of a conversation within its owner's namespace. */
public record SessionKey(ConversationOwner owner, int number) implements SessionTarget {
    public SessionKey {
        Objects.requireNonNull(owner);
        if (number < 1) throw new IllegalArgumentException("Invalid session number");
    }

    @Override public SessionKey key() { return this; }
}
