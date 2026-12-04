package cn.xiaobingkuai123.mcai;

import java.util.Objects;
import java.util.UUID;

public record ConversationOwner(Type type, String key) {
    public enum Type { PLAYER, PUBLIC_AI, CONSOLE }

    public ConversationOwner {
        Objects.requireNonNull(type);
        Objects.requireNonNull(key);
        key = switch (type) {
            case PLAYER -> UUID.fromString(key).toString();
            case PUBLIC_AI, CONSOLE -> {
                if (!type.name().equals(key)) throw new IllegalArgumentException("Invalid server owner key");
                yield key;
            }
        };
    }

    public static ConversationOwner player(UUID uuid) {
        return new ConversationOwner(Type.PLAYER, uuid.toString());
    }

    public static ConversationOwner publicAi() {
        return new ConversationOwner(Type.PUBLIC_AI, "PUBLIC_AI");
    }

    public static ConversationOwner console() {
        return new ConversationOwner(Type.CONSOLE, "CONSOLE");
    }
}
