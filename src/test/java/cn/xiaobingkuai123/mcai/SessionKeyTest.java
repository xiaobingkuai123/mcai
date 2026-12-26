package cn.xiaobingkuai123.mcai;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SessionKeyTest {
    @TempDir Path folder;

    private ConversationRepository repository() {
        return new ConversationRepository(folder.resolve("sessions.db").toFile(), 5000, 150,
                uuid -> CompletableFuture.completedFuture(150));
    }

    @Test void positiveSessionNumbersOnly() {
        assertEquals(1, SessionNumbers.parse("1"));
        assertEquals(Integer.MAX_VALUE, SessionNumbers.parse("2147483647"));
        for (String invalid : List.of("", "0", "-1", "+1", "#1", "2147483648", "--id", "1.1"))
            assertEquals(-1, SessionNumbers.parse(invalid));
        assertThrows(IllegalArgumentException.class, () -> new SessionKey(ConversationOwner.console(), 0));
    }

    @Test void localizedHelpUsesOneNumberAndNoGlobalAddress() {
        for (String code : List.of("en_US", "zh_CN")) {
            var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                    Path.of("src/main/resources/lang", code + ".yml").toFile());
            for (String action : List.of("view", "open")) {
                assertTrue(yaml.getString("help-admin-session-" + action).contains("/ai session " + action));
                assertTrue(yaml.getString("help-session-" + action).contains("/ai session " + action));
            }
            assertFalse(yaml.saveToString().contains("--id"));
            assertTrue(yaml.getString("session-command-row").contains("{number}"));
            assertTrue(yaml.getString("session-review-header").contains("{owner}"));
            assertFalse(yaml.getString("session-review-header").contains("{id}"));
        }
    }

    @Test void schemaNotVersionDeterminesWhetherDatabaseCanLoad() throws Exception {
        var owner = ConversationOwner.console();
        try (var db = repository()) { db.createConversation(owner).join(); }
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("sessions.db"));
             var sql = conn.createStatement()) {
            sql.execute("PRAGMA user_version=937");
            try (var db = repository()) { assertEquals(1, db.countConversations(owner).join()); }
            sql.execute("DROP TRIGGER clear_active");
            assertSchemaRejected();
            try (var rows = sql.executeQuery("SELECT count(*) FROM sqlite_schema WHERE name='clear_active'")) {
                assertTrue(rows.next()); assertEquals(0, rows.getInt(1));
            }
        }
    }

    @Test void changedDefinitionIsRejectedBeforeTitleRecovery() throws Exception {
        try (var db = repository()) { db.createConversation(ConversationOwner.console()).join(); }
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("sessions.db"));
             var sql = conn.createStatement()) {
            sql.execute("UPDATE conversations SET title_status='GENERATING'");
            sql.execute("ALTER TABLE messages ADD COLUMN unexpected TEXT");
            assertSchemaRejected();
            try (var rows = sql.executeQuery("SELECT title_status FROM conversations")) {
                assertTrue(rows.next()); assertEquals("GENERATING", rows.getString(1));
            }
        }
    }

    @Test void unrelatedDatabaseIsNotInitialized() throws Exception {
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("sessions.db"));
             var sql = conn.createStatement()) {
            sql.execute("CREATE TABLE unrelated(value TEXT)");
            assertSchemaRejected();
            try (var rows = sql.executeQuery("SELECT name FROM sqlite_schema")) {
                assertTrue(rows.next()); assertEquals("unrelated", rows.getString(1)); assertFalse(rows.next());
            }
        }
    }

    private void assertSchemaRejected() {
        try (var db = repository()) {
            var error = assertThrows(CompletionException.class, () -> db.ready().join());
            assertTrue(error.getCause().getMessage().contains("Unexpected McAI session database schema"));
        }
    }

    @Test void staleActionsCannotTouchReusedNumbersOrOtherOwners() throws Exception {
        try (var db = repository()) {
            var alice = ConversationOwner.player(UUID.randomUUID());
            var bob = ConversationOwner.player(UUID.randomUUID());
            var first = db.createConversation(alice).join();
            var other = db.createConversation(bob).join();
            var rows = List.of(new ConversationHistory.Message("user", "question", 1),
                    new ConversationHistory.Message("assistant", "answer", 2));
            var audit = new ConversationRepository.Audit("group", "option", "connection", "chat", "model", 7, 3, 2, "{}");
            for (var ref : List.of(first, other)) db.appendRound(ref.stamp(), rows, "p", "m", () -> true, audit).join();
            db.setLocked(alice, true).join();
            assertTrue(db.claimTitleGeneration(first.stamp(), "Old").join());
            var replacement = db.deleteConversation(first.key()).join();
            assertEquals(first.key(), replacement.key());
            assertNotEquals(first.stamp(), replacement.stamp());
            assertTrue(db.isLocked(alice).join());
            assertTrue(db.claimTitleGeneration(replacement.stamp(), "New").join());
            assertFalse(db.updateTitle(first.stamp(), "Stale", "READY").join());
            assertEquals("New", db.getConversation(first.key()).join().title());
            assertThrows(CompletionException.class, () -> db.deleteConversation(first.stamp()).join());
            assertThrows(CompletionException.class, () -> db.setActiveConversation(first.stamp()).join());
            assertThrows(CompletionException.class, () -> db.renameConversation(first.stamp(), "stale GUI").join());
            assertThrows(CompletionException.class, () -> db.loadMessages(first.stamp()).join());
            assertInstanceOf(CancellationException.class, assertThrows(CompletionException.class,
                    () -> db.appendRound(first.stamp(), rows, "p", "m", () -> true, audit).join()).getCause());
            assertTrue(db.loadMessages(replacement.key()).join().isEmpty());
            assertTrue(db.audits(replacement.key()).join().isEmpty());
            assertEquals(rows, db.loadMessages(other.key()).join());
            assertEquals(List.of(audit), db.audits(other.key()).join());
            try (var conn = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("sessions.db"));
                 var sql = conn.createStatement()) {
                try (var tables = sql.executeQuery("SELECT name,sql FROM sqlite_schema WHERE type='table'")) {
                    var names = new HashSet<String>();
                    while (tables.next()) {
                        names.add(tables.getString(1));
                        assertTrue(tables.getString(2).contains("WITHOUT ROWID"));
                    }
                    assertEquals(Set.of("conversations", "messages", "owner_state", "round_audits"), names);
                }
                try (var check = sql.executeQuery("PRAGMA foreign_key_check")) { assertFalse(check.next()); }
            }
        }
    }

    @Test void reviewAcrossAllOwnerTypesOnlyReadsAndHasBoundedCompletion() {
        try (var db = repository()) {
            for (var owner : List.of(ConversationOwner.player(UUID.randomUUID()), ConversationOwner.publicAi(), ConversationOwner.console())) {
                var ref = db.createConversation(owner).join();
                for (int i = 0; i < 5; i++) db.appendRound(ref.stamp(), List.of(new ConversationHistory.Message("user", "Q" + i, 1), new ConversationHistory.Message("assistant", "A", 2)), "provider", "model", () -> true, null).join();
                var active = db.createConversation(owner).join();
                var before = db.loadMessages(ref.key()).join();
                var review = db.reviewConversation(ref.key(), 1).join();
                assertEquals(ref.key(), review.ref().key()); assertEquals(owner, review.ref().owner());
                assertEquals(8, review.messages().size()); assertEquals(2, review.pages());
                assertEquals(2, db.reviewConversation(ref.key(), 2).join().messages().size());
                assertThrows(CompletionException.class, () -> db.reviewConversation(ref.key(), 3).join());
                assertEquals(active.key(), db.getActiveConversation(owner).join().key());
                assertEquals(2, db.countConversations(owner).join());
                assertEquals(before, db.loadMessages(ref.key()).join());
            }
            var owner = ConversationOwner.console();
            for (int i = 2; i < 100; i++) db.createConversation(owner).join();
            db.completionCandidates(owner);
            db.ready().join();
            db.countConversations(owner).join(); // Worker barrier after queued refreshes.
            assertEquals(100, db.completionCandidates(owner).size());
            var privateOwner = ConversationOwner.player(UUID.randomUUID());
            var own = db.createConversation(privateOwner).join();
            db.completionCandidates(privateOwner); db.countConversations(owner).join();
            assertEquals(List.of(own.key()), db.completionCandidates(privateOwner).stream().map(ConversationRef::key).toList());
        }
    }
}
