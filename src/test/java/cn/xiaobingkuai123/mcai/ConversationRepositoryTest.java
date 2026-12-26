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
            SessionStamp id=db.getActiveConversation(owner).join().stamp();
            var rows=java.util.List.of(new ConversationHistory.Message("user","old",1),new ConversationHistory.Message("assistant","answer",2));
            db.appendRound(id,rows,"connection","model", () -> true, null).join();
            var audit=new ConversationRepository.Audit("group","option","connection","chat","model",7,3,2,"{\"reasoning_effort\":\"high\"}");
            db.appendRound(id,rows,"connection","model",()->true,audit).join();
            assertEquals(4,db.loadMessages(id).join().size());
            try(var connection=java.sql.DriverManager.getConnection("jdbc:sqlite:"+file);var statement=connection.createStatement();var result=statement.executeQuery("SELECT * FROM round_audits")) {
                assertTrue(result.next());assertEquals(id.key().number(),result.getInt("session_no"));
                assertEquals(owner.key(), result.getString("owner_key"));
                assertEquals(owner.type().name(), result.getString("owner_type"));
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
            assertEquals(1, first.sessionNo());
            assertEquals(2, second.sessionNo());
            for (var owner : List.of(other, ConversationOwner.publicAi(), ConversationOwner.console())) {
                var foreign = db.getActiveConversation(owner).join();
                assertEquals(1, foreign.sessionNo());
                assertNotEquals(first.key(), foreign.key());
                assertEquals(foreign, db.getConversation(new SessionKey(owner, 1)).join());
                assertEquals(first, db.getConversation(new SessionKey(player, 1)).join());
                var missing = new SessionKey(owner, 2);
                assertInstanceOf(NoSuchElementException.class,
                        assertThrows(CompletionException.class, () -> db.setActiveConversation(missing).join()).getCause());
                assertThrows(CompletionException.class, () -> db.loadMessages(missing).join());
                assertThrows(CompletionException.class, () -> db.deleteConversation(missing).join());
            }
            assertEquals(second, db.getActiveConversation(player).join());
            db.setActiveConversation(first.stamp()).join();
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
            db.appendRound(second.stamp(), round("{}"), "anthropic", "model", () -> true, null).join();
            assertEquals(1, db.getConversation(second.stamp()).join().roundCount());
            assertEquals(first, db.deleteConversation(second.stamp()).join());
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("sessions.db"));
                 var statement = connection.prepareStatement("SELECT COUNT(*) FROM messages");
                 var result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals(0, result.getInt(1));
            }
            assertEquals(1, db.deleteConversation(first.stamp()).join().sessionNo());
            var cleared = db.deleteAllConversations(player).join();
            assertEquals(1, cleared.sessionNo());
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
                db.appendRound(third.stamp(), round("{}"), "provider", "model", () -> true, null).join();
                db.deleteConversation(first.stamp()).join();
                db.deleteConversation(second.stamp()).join();
                assertEquals(1, db.createConversation(owner).join().sessionNo());
                assertEquals(3, db.getConversation(third.stamp()).join().sessionNo());
                assertEquals(round("{}"), db.loadMessages(third.stamp()).join());
            }
        }
        try (var db = repository(100, id -> 100)) {
            for (var owner : owners) {
                var attempts = IntStream.range(0, 3).mapToObj(i -> db.createConversation(owner)).toList();
                assertEquals(List.of(2, 4, 5), attempts.stream().map(f -> f.join().sessionNo()).toList());
                var reset = db.deleteAllConversations(owner).join();
                assertEquals(1, reset.sessionNo());
                assertEquals(List.of(reset), db.listConversations(owner, 0, 10).join());
            }
        }
    }

    @Test void failedRoundRollsBackAndCloseDrainsPendingWrites() {
        SessionStamp id;
        var messages = round("{\"signature\":\"opaque\\nvalue\"}");
        try (var db = repository(100, uuid -> 2)) {
            id = db.getActiveConversation(player).join().stamp();
            assertThrows(CompletionException.class, () -> db.appendRound(id, round("{"), "anthropic", "model", () -> true, null).join());
            assertEquals(List.of(), db.loadMessages(id).join());
            assertEquals(0, db.getConversation(id).join().roundCount());
            db.appendRound(id, messages, "anthropic", "model", () -> true, null);
            db.setLocked(player, true);
        }
        try (var db = repository(100, uuid -> 2)) {
            assertEquals(id, db.getActiveConversation(player).join().stamp());
            assertTrue(db.isLocked(player).join());
            assertEquals(messages, db.loadMessages(id).join());
            assertEquals(1, db.getConversation(id).join().roundCount());
        }
    }

    @Test void concurrentCreationHonorsLimitAndTitleIsClaimedOnce() {
        try (var db = repository(6, id -> 6)) {
            var attempts = IntStream.range(0, 20).parallel().mapToObj(i -> db.createConversation(player)).toList();
            var numbers = attempts.stream().map(attempt -> {
                try { return attempt.join().sessionNo(); }
                catch (CompletionException e) {
                    assertInstanceOf(ConversationRepository.SessionLimitException.class, e.getCause());
                    return -1;
                }
            }).filter(n -> n > 0).sorted().toList();
            assertEquals(List.of(1, 2, 3, 4, 5, 6), numbers);
            var active = db.getActiveConversation(player).join();
            var claims = IntStream.range(0, 20).parallel().mapToObj(i -> db.claimTitleGeneration(active.stamp(), null)).toList();
            assertEquals(1, claims.stream().filter(claim -> claim.join()).count());
            assertTrue(db.updateTitle(active.stamp(), "Title", "READY").join());
            assertFalse(db.updateTitle(active.stamp(), "Old title", "FALLBACK").join());
            db.deleteConversation(active.stamp()).join();
            assertEquals(active.sessionNo(), db.createConversation(player).join().sessionNo());
        }
    }

    @Test void staleRequestsCannotAppendToSwitchedOrReactivatedSessions() {
        try (var db = repository(100, uuid -> 2)) {
            var first = db.getActiveConversation(player).join();
            var second = db.createConversation(player).join();
            assertThrows(CompletionException.class,
                    () -> db.appendRound(first.stamp(), round("{}"), "anthropic", "model", () -> true, null).join());
            db.setActiveConversation(first.stamp()).join();
            assertThrows(CompletionException.class, () -> db.appendRound(first.stamp(), round("{}"),
                    "anthropic", "model", () -> false, null).join());
            assertTrue(db.loadMessages(first.stamp()).join().isEmpty());
            assertTrue(db.loadMessages(second.stamp()).join().isEmpty());
        }
    }

    @Test void playerLimitsApplyPerOwnerAndPreserveSessionsAfterDowngrade() {
        var playerLimit = new java.util.concurrent.atomic.AtomicInteger(2);
        try (var db = repository(3, id -> id.toString().equals(player.key()) ? playerLimit.get() : 0)) {
            assertEquals(1, db.loadActiveSession(player).join().ref().sessionNo());
            assertEquals(2, db.createConversation(player).join().sessionNo());
            assertLimit(2, () -> db.createConversation(player).join());
            assertEquals(1, db.getActiveConversation(other).join().sessionNo());
            assertLimit(1, () -> db.createConversation(other).join());
            for (var owner : List.of(ConversationOwner.publicAi(), ConversationOwner.console())) {
                assertEquals(1, db.createConversation(owner).join().sessionNo());
                assertEquals(2, db.createConversation(owner).join().sessionNo());
                assertEquals(3, db.createConversation(owner).join().sessionNo());
                assertLimit(3, () -> db.createConversation(owner).join());
            }
            var active = db.getActiveConversation(player).join();
            playerLimit.set(1);
            assertLimit(1, () -> db.createConversation(player).join());
            assertEquals(2, db.countConversations(player).join());
            assertEquals(active, db.getActiveConversation(player).join());
            var remaining = db.deleteConversation(active.stamp()).join();
            assertEquals(1, db.deleteConversation(remaining.stamp()).join().sessionNo());
            assertLimit(1, () -> db.createConversation(player).join());
            assertEquals(1, db.deleteAllConversations(player).join().sessionNo());
            assertLimit(1, () -> db.createConversation(player).join());
            assertEquals(1, db.countConversations(other).join());
            playerLimit.set(2);
            assertEquals(2, db.createConversation(player).join().sessionNo());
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
            db.appendRound(session.stamp(), round(encoded), "anthropic", "model", () -> true, null).join();
            assertThrows(CompletionException.class,
                    () -> db.appendRound(session.stamp(), round(raw.toString()), "anthropic", "model", () -> true, null).join());
            assertEquals(round(encoded), db.loadMessages(session.stamp()).join());
        }
    }

    @Test void renameValidatesNameAndOwnerWithoutChangingActiveSession() {
        try (var db = repository(2, id -> 2)) {
            var first = db.getActiveConversation(player).join();
            var foreign = db.getActiveConversation(other).join();
            assertThrows(CompletionException.class, () -> db.renameConversation(new SessionKey(other, 2), "Private").join());
            assertThrows(CompletionException.class, () -> db.renameConversation(first.stamp(), " ").join());
            assertThrows(CompletionException.class, () -> db.renameConversation(first.stamp(), "x".repeat(65)).join());
            assertEquals(first, db.getActiveConversation(player).join());
            var renamed = db.renameConversation(first.stamp(), "A new title").join();
            assertEquals("A new title", renamed.title());
            assertEquals(first.stamp(), renamed.stamp());
            assertEquals(foreign, db.getActiveConversation(other).join());
        }
    }
}
