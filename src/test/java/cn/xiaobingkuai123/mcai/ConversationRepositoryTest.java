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

    private ConversationRepository repository(int globalLimit, java.util.function.ToIntFunction<UUID> limits) {
        return new ConversationRepository(folder.resolve("sessions.db").toFile(), 5000, globalLimit,
                id -> java.util.concurrent.CompletableFuture.completedFuture(limits.applyAsInt(id)));
    }

    @Test void auditSharesRoundTransactionAndPreservesExistingMessages(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
        var owner=ConversationOwner.console();var file=folder.resolve("sessions.db");
        try(var db=new ConversationRepository(file.toFile(),5000,100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1))) {
            long id=db.getActiveConversation(owner).join().id();
            var rows=java.util.List.of(new ConversationHistory.Message("user","old",1),new ConversationHistory.Message("assistant","answer",2));
            db.appendRound(owner,id,rows,"connection","model", () -> true, null).join();
            var audit=new ConversationRepository.Audit("group","option","connection","chat","model",7,3,2,"{\"reasoning_effort\":\"high\"}");
            db.appendRound(owner,id,rows,"connection","model",()->true,audit).join();
            assertEquals(4,db.loadMessages(owner,id).join().size());
            try(var connection=java.sql.DriverManager.getConnection("jdbc:sqlite:"+file);var statement=connection.createStatement();var result=statement.executeQuery("SELECT * FROM round_audits")) {
                assertTrue(result.next());assertEquals(id,result.getLong("conversation_id"));
                assertEquals(3,result.getLong("first_sequence"));assertEquals(4,result.getLong("last_sequence"));
                assertEquals(7,result.getLong("config_version"));assertEquals(2,result.getInt("charged_points"));assertFalse(result.next());
            }
        }
        try(var reopened=new ConversationRepository(file.toFile(),5000,100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1))) {assertEquals(4,reopened.loadActiveSession(owner).join().messages().size());}
    }

    @Test void independentNumbersAndOwnerIsolation() {
        try (var db = repository(100, uuid -> 2)) {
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

    @Test void deletesCascadeAndReuseSmallestAvailableNumbers() throws Exception {
        try (var db = repository(100, uuid -> 2)) {
            var first = db.createConversation(player).join();
            var second = db.createConversation(player).join();
            var foreign = db.createConversation(other).join();
            db.appendRound(player, second.id(), round("{}"), "anthropic", "model", () -> true, null).join();
            assertEquals(1, db.getConversation(player, second.id()).join().roundCount());
            assertEquals(first, db.deleteConversation(player, second.id()).join());
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("sessions.db"));
                 var statement = connection.prepareStatement("SELECT COUNT(*) FROM messages");
                 var result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals(0, result.getInt(1));
            }
            assertEquals(1, db.deleteConversation(player, first.id()).join().historyNo());
            var cleared = db.deleteAllConversations(player).join();
            assertEquals(1, cleared.historyNo());
            assertEquals(List.of(cleared), db.listConversations(player, 0, 10).join());
            assertEquals(foreign, db.getActiveConversation(other).join());
        }
    }

    @Test void fillsGapsAcrossOwnersAndReopensWithoutChangingExistingSessions() throws Exception {
        var owners = List.of(player, other, ConversationOwner.console(), ConversationOwner.publicAi());
        try (var db = repository(100, id -> 100)) {
            for (var owner : owners) {
                var first = db.createConversation(owner).join();
                var second = db.createConversation(owner).join();
                var third = db.createConversation(owner).join();
                db.appendRound(owner, third.id(), round("{}"), "provider", "model", () -> true, null).join();
                db.deleteConversation(owner, first.id()).join();
                db.deleteConversation(owner, second.id()).join();
                assertEquals(1, db.createConversation(owner).join().historyNo());
                assertEquals(3, db.getConversation(owner, third.id()).join().historyNo());
                assertEquals(round("{}"), db.loadMessages(owner, third.id()).join());
            }
        }
        // A legacy counter must not influence allocation after upgrading an existing database.
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("sessions.db"));
             var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT OR REPLACE INTO owner_counters VALUES('CONSOLE', 'CONSOLE', 999)");
        }
        try (var db = repository(100, id -> 100)) {
            for (var owner : owners) {
                var attempts = IntStream.range(0, 3).mapToObj(i -> db.createConversation(owner)).toList();
                assertEquals(List.of(2, 4, 5), attempts.stream().map(f -> f.join().historyNo()).toList());
                var reset = db.deleteAllConversations(owner).join();
                assertEquals(1, reset.historyNo());
                assertEquals(List.of(reset), db.listConversations(owner, 0, 10).join());
            }
        }
    }

    @Test void failedRoundRollsBackAndCloseDrainsPendingWrites() {
        long id;
        var messages = round("{\"signature\":\"opaque\\nvalue\"}");
        try (var db = repository(100, uuid -> 2)) {
            id = db.getActiveConversation(player).join().id();
            assertThrows(CompletionException.class, () -> db.appendRound(player, id, round("{"), "anthropic", "model", () -> true, null).join());
            assertEquals(List.of(), db.loadMessages(player, id).join());
            assertEquals(0, db.getConversation(player, id).join().roundCount());
            db.appendRound(player, id, messages, "anthropic", "model", () -> true, null);
            db.setLocked(player, true);
        }
        try (var db = repository(100, uuid -> 2)) {
            assertEquals(id, db.getActiveConversation(player).join().id());
            assertTrue(db.isLocked(player).join());
            assertEquals(messages, db.loadMessages(player, id).join());
            assertEquals(1, db.getConversation(player, id).join().roundCount());
        }
    }

    @Test void concurrentCreationHonorsLimitAndTitleIsClaimedOnce() {
        try (var db = repository(6, id -> 6)) {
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
            var claims = IntStream.range(0, 20).parallel().mapToObj(i -> db.claimTitleGeneration(player, active.id(), null)).toList();
            assertEquals(1, claims.stream().filter(claim -> claim.join()).count());
            assertTrue(db.updateTitle(player, active.id(), "Title", "READY").join());
            assertFalse(db.updateTitle(player, active.id(), "Old title", "FALLBACK").join());
            db.deleteConversation(player, active.id()).join();
            assertEquals(active.historyNo(), db.createConversation(player).join().historyNo());
        }
    }

    @Test void staleRequestsCannotAppendToSwitchedOrReactivatedSessions() {
        try (var db = repository(100, uuid -> 2)) {
            var first = db.getActiveConversation(player).join();
            var second = db.createConversation(player).join();
            assertThrows(CompletionException.class,
                    () -> db.appendRound(player, first.id(), round("{}"), "anthropic", "model", () -> true, null).join());
            db.setActiveConversation(player, first.id()).join();
            assertThrows(CompletionException.class, () -> db.appendRound(player, first.id(), round("{}"),
                    "anthropic", "model", () -> false, null).join());
            assertTrue(db.loadMessages(player, first.id()).join().isEmpty());
            assertTrue(db.loadMessages(player, second.id()).join().isEmpty());
        }
    }

    @Test void playerLimitsApplyPerOwnerAndPreserveSessionsAfterDowngrade() {
        var playerLimit = new java.util.concurrent.atomic.AtomicInteger(2);
        try (var db = repository(3, id -> id.toString().equals(player.key()) ? playerLimit.get() : 0)) {
            assertEquals(1, db.loadActiveSession(player).join().ref().historyNo());
            assertEquals(2, db.createConversation(player).join().historyNo());
            assertLimit(2, () -> db.createConversation(player).join());
            assertEquals(1, db.getActiveConversation(other).join().historyNo());
            assertLimit(1, () -> db.createConversation(other).join());
            for (var owner : List.of(ConversationOwner.publicAi(), ConversationOwner.console())) {
                assertEquals(1, db.createConversation(owner).join().historyNo());
                assertEquals(2, db.createConversation(owner).join().historyNo());
                assertEquals(3, db.createConversation(owner).join().historyNo());
                assertLimit(3, () -> db.createConversation(owner).join());
            }
            var active = db.getActiveConversation(player).join();
            playerLimit.set(1);
            assertLimit(1, () -> db.createConversation(player).join());
            assertEquals(2, db.countConversations(player).join());
            assertEquals(active, db.getActiveConversation(player).join());
            var remaining = db.deleteConversation(player, active.id()).join();
            assertEquals(1, db.deleteConversation(player, remaining.id()).join().historyNo());
            assertLimit(1, () -> db.createConversation(player).join());
            assertEquals(1, db.deleteAllConversations(player).join().historyNo());
            assertLimit(1, () -> db.createConversation(player).join());
            assertEquals(1, db.countConversations(other).join());
            playerLimit.set(2);
            assertEquals(2, db.createConversation(player).join().historyNo());
        }
    }

    private static void assertLimit(int expected, Runnable operation) {
        var error = assertThrows(CompletionException.class, operation::run);
        assertEquals(expected, assertInstanceOf(ConversationRepository.SessionLimitException.class, error.getCause()).limit());
    }

    private static List<ConversationHistory.Message> round(String metadata) {
        return List.of(new ConversationHistory.Message("user", "Question", 10, "text", null, "anthropic", "messages", "{}"),
                new ConversationHistory.Message("assistant", "Reasoning", 20, "thinking", "opaque", "anthropic", "messages", metadata),
                new ConversationHistory.Message("assistant", "Answer", 20, "text", null, "anthropic", "messages", "{}"));
    }
    @Test void structuredMetadataRoundTripAndOversizedReplayRollback() {
        var raw = new com.google.gson.JsonObject();
        raw.addProperty("diagnostics", "x".repeat(ProviderResponseMetadata.MAX_BYTES));
        var replay = new com.google.gson.JsonObject();
        replay.addProperty("signature", "opaque");
        String encoded = ProviderResponseMetadata.encode("anthropic", "messages", raw, null, replay);
        var parsed = com.google.gson.JsonParser.parseString(encoded).getAsJsonObject();
        assertTrue(parsed.get("truncated").getAsBoolean());
        assertFalse(parsed.has("raw_response"));
        assertEquals(replay, parsed.get("replay_payload"));
        assertThrows(IllegalArgumentException.class,
                () -> ProviderResponseMetadata.encode("anthropic", "messages", null, null, raw));
        try (var db = repository(2, id -> 2)) {
            var session = db.getActiveConversation(player).join();
            db.appendRound(player, session.id(), round(encoded), "anthropic", "model", () -> true, null).join();
            assertThrows(CompletionException.class,
                    () -> db.appendRound(player, session.id(), round(raw.toString()), "anthropic", "model", () -> true, null).join());
            assertEquals(round(encoded), db.loadMessages(player, session.id()).join());
        }
    }

    @Test void renameValidatesNameAndOwnerWithoutChangingActiveSession() {
        try (var db = repository(2, id -> 2)) {
            var first = db.getActiveConversation(player).join();
            var foreign = db.getActiveConversation(other).join();
            assertThrows(CompletionException.class, () -> db.renameConversation(player, foreign.id(), "Private").join());
            assertThrows(CompletionException.class, () -> db.renameConversation(player, first.id(), " ").join());
            assertThrows(CompletionException.class, () -> db.renameConversation(player, first.id(), "x".repeat(65)).join());
            assertEquals(first, db.getActiveConversation(player).join());
            var renamed = db.renameConversation(player, first.id(), "A new title").join();
            assertEquals("A new title", renamed.title());
            assertEquals(first.id(), renamed.id());
            assertEquals(foreign, db.getActiveConversation(other).join());
        }
    }
}
