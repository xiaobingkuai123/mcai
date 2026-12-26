package cn.xiaobingkuai123.mcai;

import org.junit.jupiter.api.Test;
import static cn.xiaobingkuai123.mcai.EconomyManager.PurchaseStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class EconomyRecordTest {
    @Test void reservationsPreventReentrantOverspendingAndAreReleasedOnFailure() {
        var record = new EconomyManager.DailyUsageRecord();
        assertEquals(RESERVED, record.reservePurchase(8, 10).status());
        var rejected = record.reservePurchase(3, 10);
        assertEquals(DAILY_LIMIT_REACHED, rejected.status());
        assertEquals(2, rejected.remainingAllowance());
        assertEquals(0, record.pointsBought);
        record.finishPurchase(8, false);
        assertEquals(RESERVED, record.reservePurchase(10, 10).status());
        record.finishPurchase(10, true);
        assertEquals(10, record.pointsBought);
    }
    @Test void reservationsProtectIntegerCapacityAndCommitAcrossMidnight() {
        var record = new EconomyManager.DailyUsageRecord();
        assertEquals(RESERVED, record.reservePurchase(Integer.MAX_VALUE, -1).status());
        assertEquals(INVALID_AMOUNT, record.reservePurchase(1, -1).status());
        record.currentDate = "2000-01-01";
        record.finishPurchase(Integer.MAX_VALUE, true);
        assertEquals(Integer.MAX_VALUE, record.pointsBought);
    }
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;

    @Test void sessionLimitsUseCurrentPlansAndRetainLastResolvedPerPlayer() throws Exception {
        java.nio.file.Files.createDirectories(directory.resolve("gui"));
        for (String file : RuntimeConfiguration.FILES)
            java.nio.file.Files.copy(java.nio.file.Path.of("src/main/resources", file), directory.resolve(file));
        var config = RuntimeConfiguration.read(directory.toFile(), RuntimeConfiguration.load(directory.toFile(), "config.yml"), 1);
        var limits = new EconomyManager.SessionLimits();
        var player = java.util.UUID.randomUUID();
        var other = java.util.UUID.randomUUID();
        assertEquals(10, limits.offline(player, config));
        assertEquals(30, limits.online(player, config, "mcai.group.vip"::equals).maxSessions);
        assertEquals(30, limits.offline(player, config));
        assertEquals(10, limits.offline(other, config));
        assertEquals(100, limits.online(player, config, ignored -> true).maxSessions);
        assertEquals(10, limits.online(player, config, ignored -> false).maxSessions);
        assertEquals(5, PrivateConversationPolicy.resolve(config.plan(ignored -> false)).rounds());
        assertEquals(10, PrivateConversationPolicy.resolve(config.plan("mcai.group.vip"::equals)).rounds());
    }
}