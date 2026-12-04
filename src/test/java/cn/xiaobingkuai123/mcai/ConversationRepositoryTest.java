package cn.xiaobingkuai123.mcai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ConversationRepositoryTest {
    @TempDir Path folder;
    private final ConversationOwner player = ConversationOwner.player(UUID.randomUUID());
    private final ConversationOwner other = ConversationOwner.player(UUID.randomUUID());

    @Test void independentNumbersAndOwnerIsolation() {
        try (var db = new ConversationRepository(folder.toFile())) {
            var first = db.getActiveConversation(player).join();
            var second = db.createConversation(player).join();
            assertEquals(1, first.historyNo());
            assertEquals(2, second.historyNo());
            for (var owner : List.of(other, ConversationOwner.publicAi(), ConversationOwner.console())) {
                var foreign = db.getActiveConversation(owner).join();
                assertEquals(1, foreign.historyNo());
                assertInstanceOf(NoSuchElementException.class,
                        assertThrows(CompletionException.class, () -> db.setActiveConversation(player, foreign.id()).join()).getCause());
                assertThrows(CompletionException.class, () -> db.loadMessages(player, foreign.id()).join());
                assertThrows(CompletionException.class, () -> db.deleteConversation(player, foreign.id()).join());
            }
            assertEquals(second, db.getActiveConversation(player).join());
            db.setActiveConversation(player, first.id()).join();
            assertEquals(first, db.getActiveConversation(player).join());
            assertEquals(List.of(second), db.listConversations(player, 0, 1).join());
            assertEquals(List.of(first), db.listConversations(player, 1, 1).join());
        }
    }

    @Test void deletesCascadeAndNeverReuseNumbers() throws Exception {
        try (var db = new ConversationRepository(folder.toFile())) {
            var first = db.createConversation(player).join();
            var second = db.createConversation(player).join();
            var foreign = db.createConversation(other).join();
            db.appendRound(player, second.id(), round("{}"), "anthropic", "model").join();
            assertEquals(1, db.getConversation(player, second.id()).join().roundCount());
            assertEquals(first, db.deleteConversation(player, second.id()).join());
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("sessions.db"));
                 var statement = connection.prepareStatement("SELECT COUNT(*) FROM messages");
                 var result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals(0, result.getInt(1));
            }
            assertEquals(3, db.deleteConversation(player, first.id()).join().historyNo());
            var cleared = db.deleteAllConversations(player).join();
            assertEquals(4, cleared.historyNo());
            assertEquals(List.of(cleared), db.listConversations(player, 0, 10).join());
            assertEquals(foreign, db.getActiveConversation(other).join());
        }
    }

    @Test void failedRoundRollsBackAndCloseDrainsPendingWrites() {
        long id;
        var messages = round("{\"signature\":\"opaque\\nvalue\"}");
        try (var db = new ConversationRepository(folder.toFile())) {
            id = db.getActiveConversation(player).join().id();
            assertThrows(CompletionException.class, () -> db.appendRound(player, id, round("{"), "anthropic", "model").join());
            assertEquals(List.of(), db.loadMessages(player, id).join());
            assertEquals(0, db.getConversation(player, id).join().roundCount());
            db.appendRound(player, id, messages, "anthropic", "model");
            db.setLocked(player, true);
        }
        try (var db = new ConversationRepository(folder.toFile())) {
            assertEquals(id, db.getActiveConversation(player).join().id());
            assertTrue(db.isLocked(player).join());
            assertEquals(messages, db.loadMessages(player, id).join());
            assertEquals(1, db.getConversation(player, id).join().roundCount());
        }
    }

    @Test void concurrentCreationHonorsLimitAndTitleIsClaimedOnce() {
        try (var db = new ConversationRepository(folder.resolve("sessions.db").toFile(), 5000, 6)) {
            var attempts = IntStream.range(0, 20).parallel().mapToObj(i -> db.createConversation(player)).toList();
            var numbers = attempts.stream().map(attempt -> {
                try { return attempt.join().historyNo(); }
                catch (CompletionException e) {
                    assertInstanceOf(ConversationRepository.SessionLimitException.class, e.getCause());
                    return -1;
                }
            }).filter(n -> n > 0).sorted().toList();
            assertEquals(List.of(1, 2, 3, 4, 5, 6), numbers);
            var active = db.getActiveConversation(player).join();
            var claims = IntStream.range(0, 20).parallel().mapToObj(i -> db.claimTitleGeneration(player, active.id())).toList();
            assertEquals(1, claims.stream().filter(claim -> claim.join()).count());
            assertTrue(db.updateTitle(player, active.id(), "Title", "READY").join());
            assertFalse(db.updateTitle(player, active.id(), "Old title", "FALLBACK").join());
            db.deleteConversation(player, active.id()).join();
            assertEquals(7, db.createConversation(player).join().historyNo());
        }
    }

    @Test void staleRequestsCannotAppendToSwitchedOrReactivatedSessions() {
        try (var db = new ConversationRepository(folder.toFile())) {
            var first = db.getActiveConversation(player).join();
            var second = db.createConversation(player).join();
            assertThrows(CompletionException.class,
                    () -> db.appendRound(player, first.id(), round("{}"), "anthropic", "model").join());
            db.setActiveConversation(player, first.id()).join();
            assertThrows(CompletionException.class, () -> db.appendRound(player, first.id(), round("{}"),
                    "anthropic", "model", () -> false).join());
            assertTrue(db.loadMessages(player, first.id()).join().isEmpty());
            assertTrue(db.loadMessages(player, second.id()).join().isEmpty());
        }
    }

    @Test void playerLimitsApplyPerOwnerAndPreserveSessionsAfterDowngrade() {
        try (var db = new ConversationRepository(folder.toFile())) {
            var attempts = IntStream.range(0, 8).parallel().mapToObj(i ->
                    db.createConversation(player, 2).handle((session, error) -> {
                        if (error == null) return session.historyNo();
                        var limit = assertInstanceOf(ConversationRepository.SessionLimitException.class, error.getCause());
                        assertEquals(2, limit.limit());
                        return 0;
                    })).toList();
            assertEquals(List.of(1, 2), attempts.stream().map(attempt -> attempt.join()).filter(n -> n > 0).sorted().toList());
            assertEquals(1, db.createConversation(other, 1).join().historyNo());
            assertEquals(1, db.createConversation(ConversationOwner.publicAi()).join().historyNo());
            var active = db.getActiveConversation(player).join();
            var blocked = assertThrows(CompletionException.class, () -> db.createConversation(player, 1).join());
            assertEquals(1, assertInstanceOf(ConversationRepository.SessionLimitException.class, blocked.getCause()).limit());
            assertEquals(2, db.countConversations(player).join());
            assertEquals(active, db.getActiveConversation(player).join());
            db.deleteConversation(player, active.id()).join();
            assertEquals(3, db.createConversation(player, 2).join().historyNo());
        }
    }

    private static List<ConversationHistory.Message> round(String metadata) {
        return List.of(new ConversationHistory.Message("user", "Question", 10, "text", null, "anthropic", "messages", "{}"),
                new ConversationHistory.Message("assistant", "Reasoning", 20, "thinking", "opaque", "anthropic", "messages", metadata),
                new ConversationHistory.Message("assistant", "Answer", 20, "text", null, "anthropic", "messages", "{}"));
    }
}
