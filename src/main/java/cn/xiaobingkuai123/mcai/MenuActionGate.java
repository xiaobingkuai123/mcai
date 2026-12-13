package cn.xiaobingkuai123.mcai;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/** Inventory actions share a lifetime; irreversible confirmations have their own one-shot claim. */
final class MenuActionGate {
    private final Set<String> claimed=ConcurrentHashMap.newKeySet();
    boolean invoke(String id,Runnable action,boolean oneShot,BooleanSupplier valid,Runnable before) {
        if(action==null||!valid.getAsBoolean())return false;
        if(oneShot&&!claimed.add(id))return false;
        before.run();action.run();return true;
    }
}
