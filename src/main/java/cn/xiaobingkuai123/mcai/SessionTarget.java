package cn.xiaobingkuai123.mcai;

/** Immediate commands use a key. Deferred actions also pin the observed lifetime. */
public sealed interface SessionTarget permits SessionKey, SessionStamp {
    SessionKey key();
}
