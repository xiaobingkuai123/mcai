package cn.xiaobingkuai123.mcai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class SessionLocatorTest {
    @TempDir Path data;

    @Test void parserHasOneStrictGrammarForEveryOperation() {
        for (String action : List.of("open", "view", "delete", "rename")) {
            boolean rename = action.equals("rename");
            for (String value : List.of("1", "#1")) {
                var args = new ArrayList<>(List.of("session", action, value));
                if (rename) args.add("new name");
                var locator = SessionLocator.parse(args.toArray(String[]::new), 2, rename);
                assertFalse(locator.internalId()); assertEquals(1, locator.number()); assertEquals(3, locator.nextArgument());
            }
            var args = new ArrayList<>(List.of("session", action, "--id", "105"));
            if (rename) args.add("new name");
            var locator = SessionLocator.parse(args.toArray(String[]::new), 2, rename);
            assertTrue(locator.internalId()); assertEquals(105, locator.number()); assertEquals(4, locator.nextArgument());
            for (String address : List.of("", "0", "-1", "+1", "#0", "#-1", "##1", "2147483648", "9223372036854775808", "--id", "--id 0", "--id -1", "--id #1", "--id --id 1", "1 --id", "id 1", "1 extra", "--id 105 --id")) {
                var invalid = new ArrayList<>(List.of("session", action));
                if (!address.isEmpty()) invalid.addAll(List.of(address.split(" ")));
                if (rename && !address.equals("1 extra")) invalid.add("name");
                // Multiple words after a rename address are a valid name.
                if (rename && (address.equals("1 extra") || address.equals("id 1"))) continue;
                assertThrows(IllegalArgumentException.class, () -> SessionLocator.parse(invalid.toArray(String[]::new), 2, rename), action + " " + address);
            }
        }
        assertEquals(Long.MAX_VALUE, SessionLocator.parse(new String[]{"--id", Long.toString(Long.MAX_VALUE)}, 0, false).number());
        assertThrows(IllegalArgumentException.class, () -> SessionLocator.parse(new String[]{"1"}, 0, true));
    }

    @Test void packagedHelpAndPermissionsDescribeUnambiguousAddresses() throws Exception {
        for (String locale : List.of("zh_CN", "en_US")) {
            var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                    new java.io.InputStreamReader(getClass().getResourceAsStream("/lang/" + locale + ".yml"), java.nio.charset.StandardCharsets.UTF_8));
            for (String action : List.of("open", "view", "rename", "delete")) {
                assertFalse(yaml.getString("help-session-" + action).contains("<ID>"));
                assertFalse(yaml.getString("help-session-" + action).contains("--id"));
            }
            assertTrue(org.bukkit.ChatColor.stripColor(org.bukkit.ChatColor.translateAlternateColorCodes('&',
                    yaml.getString("session-command-row"))).startsWith("#{id}"));
            assertTrue(yaml.getString("help-session-internal-id").contains("--id"));
            assertTrue(yaml.getString("help-admin-session-view").contains("/ai admin session view --id"));
            assertTrue(yaml.getString("session-review-header").contains("{owner}"));
            assertTrue(yaml.getString("session-review-header").contains("{number}"));
            assertTrue(yaml.getString("session-review-header").contains("{id}"));
        }
        var permissions = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                new java.io.InputStreamReader(getClass().getResourceAsStream("/plugin.yml"), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("op", permissions.getString("permissions.mcai.admin.session.view.default"));
        assertTrue(permissions.getBoolean("permissions.mcai.admin.children.mcai.admin.session.view"));
    }

    private ConversationRepository repository() {
        return new ConversationRepository(data.resolve("sessions.db").toFile(), 5000, 100,
                id -> CompletableFuture.completedFuture(100));
    }

    @Test void scopeResolutionNeverFallsBackAndReusedNumberCannotRedirectOldReferences() {
        var alice = ConversationOwner.player(UUID.randomUUID());
        var bob = ConversationOwner.player(UUID.randomUUID());
        try (var db = repository()) {
            var other = db.createConversation(bob).join();
            var first = db.createConversation(alice).join();
            var second = db.createConversation(alice).join();
            assertNotEquals(first.id(), first.historyNo());
            for (String address : List.of("1", "#1")) {
                var locator = SessionLocator.parse(new String[]{address}, 0, false);
                assertEquals(first.id(), locator.resolve(db, alice).join().id());
                assertEquals(other.id(), locator.resolve(db, bob).join().id());
            }
            assertEquals(first, SessionLocator.parse(new String[]{"--id", Long.toString(first.id())}, 0, false).resolve(db, alice).join());
            assertThrows(CompletionException.class, () -> SessionLocator.parse(new String[]{"--id", Long.toString(other.id())}, 0, false).resolve(db, alice).join());
            // ID exists but display number does not: there is no fallback.
            db.createConversation(bob).join();
            var highId = db.createConversation(bob).join();
            assertThrows(CompletionException.class, () -> SessionLocator.parse(new String[]{Long.toString(highId.id())}, 0, false).resolve(db, bob).join());
            long confirmedId = SessionLocator.parse(new String[]{"1"}, 0, false).resolve(db, alice).join().id();
            db.deleteConversation(alice, confirmedId).join();
            var replacement = db.createConversation(alice).join();
            assertEquals(1, replacement.historyNo()); assertTrue(replacement.id() > confirmedId);
            assertEquals(replacement.id(), SessionLocator.parse(new String[]{"1"}, 0, false).resolve(db, alice).join().id());
            assertThrows(CompletionException.class, () -> db.deleteConversation(alice, confirmedId).join());
            assertThrows(CompletionException.class, () -> db.setActiveConversation(alice, confirmedId).join());
            assertThrows(CompletionException.class, () -> db.renameConversation(alice, confirmedId, "stale GUI").join());
            assertThrows(CompletionException.class, () -> db.updateTitle(alice, confirmedId, "stale title", "READY").join());
            assertThrows(CancellationException.class, () -> {
                try { db.appendRound(alice, confirmedId, List.of(new ConversationHistory.Message("user", "stale", 1), new ConversationHistory.Message("assistant", "answer", 2)), "p", "m", () -> true, null).join(); }
                catch (CompletionException e) { if (e.getCause() instanceof CancellationException cancelled) throw cancelled; throw e; }
            });
            assertEquals(replacement.id(), db.getActiveConversation(alice).join().id());
            assertEquals("NOT_STARTED", db.getConversation(alice, replacement.id()).join().titleStatus());
            assertTrue(db.loadMessages(alice, replacement.id()).join().isEmpty());
            assertEquals(2, db.countConversations(alice).join());
        }
    }

    @Test void reviewAcrossAllOwnerTypesOnlyReadsAndHasBoundedCompletion() {
        try (var db = repository()) {
            for (var owner : List.of(ConversationOwner.player(UUID.randomUUID()), ConversationOwner.publicAi(), ConversationOwner.console())) {
                var ref = db.createConversation(owner).join();
                for (int i = 0; i < 5; i++) db.appendRound(owner, ref.id(), List.of(new ConversationHistory.Message("user", "Q" + i, 1), new ConversationHistory.Message("assistant", "A", 2)), "provider", "model", () -> true, null).join();
                var active = db.createConversation(owner).join();
                var before = db.loadMessages(owner, ref.id()).join();
                var review = db.reviewConversation(ref.id(), 1).join();
                assertEquals(ref.id(), review.ref().id()); assertEquals(owner, review.ref().owner());
                assertEquals(8, review.messages().size()); assertEquals(2, review.pages());
                assertEquals(2, db.reviewConversation(ref.id(), 2).join().messages().size());
                assertThrows(CompletionException.class, () -> db.reviewConversation(ref.id(), 3).join());
                assertEquals(active.id(), db.getActiveConversation(owner).join().id());
                assertEquals(2, db.countConversations(owner).join());
                assertEquals(before, db.loadMessages(owner, ref.id()).join());
            }
            var owner = ConversationOwner.console();
            for (int i = 2; i < 100; i++) db.createConversation(owner).join();
            db.completionCandidates(owner); db.reviewCompletionCandidates();
            db.ready().join();
            db.countConversations(owner).join(); // Worker barrier after queued refreshes.
            assertEquals(100, db.completionCandidates(owner).size());
            assertEquals(100, db.reviewCompletionCandidates().size());
            var privateOwner = ConversationOwner.player(UUID.randomUUID());
            var own = db.createConversation(privateOwner).join();
            db.completionCandidates(privateOwner); db.countConversations(owner).join();
            assertEquals(List.of(own.id()), db.completionCandidates(privateOwner).stream().map(ConversationRef::id).toList());
        }
    }
}
