package cn.xiaobingkuai123.mcai;

import java.lang.reflect.Method;
import org.geysermc.floodgate.api.player.FloodgatePlayer;

/** Loaded only for Floodgate users. In 2.2.5 the getter return types live in the server-provided Geyser common artifact. */
final class FloodgateMetadata {
    private static final Method INPUT=getter("getInputMode"), DEVICE=getter("getDeviceOs");

    private static Method getter(String name) {
        try { return FloodgatePlayer.class.getMethod(name); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { return null; }
    }
    private static String read(Method getter,Object player) {
        if(getter==null||player==null)return null;
        try { return getter.invoke(player) instanceof Enum<?> value?value.name():null; }
        catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { return null; }
    }
    static String input(Object player){return read(INPUT,player);}
    static String device(Object player){return read(DEVICE,player);}
}
