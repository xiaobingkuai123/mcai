package cn.xiaobingkuai123.mcai;

import java.util.Objects;

/** Not an address: the generation only guards against deletion and number reuse. */
public record SessionStamp(SessionKey key, String generation) implements SessionTarget {
    public SessionStamp {
        Objects.requireNonNull(key);
        Objects.requireNonNull(generation);
    }
}
