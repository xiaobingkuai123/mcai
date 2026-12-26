package cn.xiaobingkuai123.mcai;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

/** All JDBC work and transaction ordering are owned by the database worker. */
public final class ConversationRepository implements AutoCloseable {
    public static final class SessionLimitException extends IllegalStateException {
        private final int limit;

        SessionLimitException(int limit) {
            super("Maximum sessions per owner: " + limit);
            this.limit = limit;
        }

        public int limit() { return limit; }
    }

    private static final String KEY = "owner_type=? AND owner_key=? AND session_no=?";
    private static final String SELECT = """
            SELECT c.*, (SELECT COUNT(*) FROM messages m WHERE m.owner_type=c.owner_type
                AND m.owner_key=c.owner_key AND m.session_no=c.session_no AND m.role='user') AS rounds
            FROM conversations c WHERE c.owner_type=? AND c.owner_key=?
            """;
    private static final String[] SCHEMA = {
        """
        CREATE TABLE conversations (
            owner_type TEXT NOT NULL, owner_key TEXT NOT NULL,
            session_no INTEGER NOT NULL CHECK(session_no BETWEEN 1 AND 2147483647),
            generation TEXT NOT NULL DEFAULT (hex(randomblob(16))),
            title TEXT NOT NULL DEFAULT '新会话', title_status TEXT NOT NULL DEFAULT 'NOT_STARTED',
            created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, last_provider TEXT, last_model TEXT,
            PRIMARY KEY(owner_type, owner_key, session_no)) WITHOUT ROWID
        """,
        "CREATE INDEX idx_conversations_owner ON conversations(owner_type, owner_key, updated_at DESC, session_no DESC)",
        """
        CREATE TABLE owner_state (
            owner_type TEXT NOT NULL, owner_key TEXT NOT NULL, active_session_no INTEGER,
            locked INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(owner_type, owner_key),
            FOREIGN KEY(owner_type, owner_key, active_session_no)
                REFERENCES conversations(owner_type, owner_key, session_no)) WITHOUT ROWID
        """,
        // Composite ON DELETE SET NULL would also erase the owner and its lock.
        """
        CREATE TRIGGER clear_active BEFORE DELETE ON conversations BEGIN
            UPDATE owner_state SET active_session_no=NULL WHERE owner_type=OLD.owner_type
                AND owner_key=OLD.owner_key AND active_session_no=OLD.session_no;
        END
        """,
        """
        CREATE TABLE messages (
            owner_type TEXT NOT NULL, owner_key TEXT NOT NULL, session_no INTEGER NOT NULL,
            sequence INTEGER NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, provider TEXT, protocol TEXT,
            provider_metadata_json TEXT NOT NULL DEFAULT '{}' CHECK(json_valid(provider_metadata_json)),
            block_type TEXT, signature TEXT, created_at INTEGER NOT NULL,
            PRIMARY KEY(owner_type, owner_key, session_no, sequence),
            FOREIGN KEY(owner_type, owner_key, session_no) REFERENCES conversations ON DELETE CASCADE) WITHOUT ROWID
        """,
        """
        CREATE TABLE round_audits (
            owner_type TEXT NOT NULL, owner_key TEXT NOT NULL, session_no INTEGER NOT NULL,
            first_sequence INTEGER NOT NULL, last_sequence INTEGER NOT NULL,
            group_id TEXT, option_id TEXT, connection_id TEXT NOT NULL, protocol TEXT NOT NULL, model TEXT NOT NULL,
            config_version INTEGER NOT NULL, listed_points INTEGER NOT NULL, charged_points INTEGER NOT NULL,
            parameters_json TEXT NOT NULL CHECK(json_valid(parameters_json)), created_at INTEGER NOT NULL,
            PRIMARY KEY(owner_type, owner_key, session_no, first_sequence),
            FOREIGN KEY(owner_type, owner_key, session_no) REFERENCES conversations ON DELETE CASCADE) WITHOUT ROWID
        """
    };

    private static final Set<String> EXPECTED_SCHEMA = Set.copyOf(Arrays.stream(SCHEMA).map(String::strip).toList());

    @FunctionalInterface
    private interface SqlWork<T> { T run(Connection db) throws SQLException; }
    @FunctionalInterface
    private interface Row<T> { T read(ResultSet row) throws SQLException; }

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "McAI SQLite"));
    private final CompletableFuture<Void> ready;
    private final String url;
    private final int busyTimeout;
    private final int sessionLimit;
    private final java.util.function.Function<UUID, CompletableFuture<Integer>> playerSessionLimit;


    ConversationRepository(File databaseFile, int busyTimeout, int sessionLimit,
                           java.util.function.Function<UUID, CompletableFuture<Integer>> playerSessionLimit) {
        if (busyTimeout < 0 || sessionLimit < 1) throw new IllegalArgumentException("Invalid database settings");
        File absoluteFile = databaseFile.getAbsoluteFile();
        this.url = "jdbc:sqlite:" + absoluteFile;
        this.busyTimeout = busyTimeout;
        this.sessionLimit = sessionLimit;
        this.playerSessionLimit = Objects.requireNonNull(playerSessionLimit);
        ready = CompletableFuture.runAsync(() -> {
            try {
                Files.createDirectories(absoluteFile.toPath().getParent());
                Class.forName("org.sqlite.JDBC");
                try (Connection db = connect()) {
                    transaction(db, conn -> {
                        // SQLite may retain trailing newlines on tables but not triggers.
                        var actual = new HashSet<>(all(conn,
                                "SELECT sql FROM sqlite_schema WHERE name NOT GLOB 'sqlite_*'", r -> r.getString(1).strip()));
                        if (actual.isEmpty()) {
                            for (String sql : SCHEMA) execute(conn, sql);
                        } else if (!actual.equals(EXPECTED_SCHEMA)) {
                            throw new SQLException("Unexpected McAI session database schema. Check ai.sessions.database.file.");
                        }
                        recoverTitles(conn);
                        return null;
                    });
                    String mode = one(db, "PRAGMA journal_mode=WAL", r -> r.getString(1));
                    if (!"wal".equalsIgnoreCase(mode)) throw new SQLException("SQLite did not enable WAL");
                }
            } catch (IOException | ClassNotFoundException | SQLException e) {
                throw new CompletionException("Could not initialize McAI SQLite", e);
            }
        }, worker);
    }

    public CompletableFuture<Void> ready() { return ready.copy(); }

    private Connection connect() throws SQLException {
        Connection db = DriverManager.getConnection(url);
        try {
            execute(db, "PRAGMA busy_timeout=" + busyTimeout);
            execute(db, "PRAGMA foreign_keys=ON");
            return db;
        } catch (SQLException | RuntimeException e) {
            try { db.close(); } catch (SQLException close) { e.addSuppressed(close); }
            throw e;
        }
    }

    private <T> CompletableFuture<T> submit(SqlWork<T> work) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                ready.join();
                try (Connection db = connect()) {
                    return work.run(db);
                } catch (SQLException e) {
                    throw new CompletionException("McAI SQLite operation failed", e);
                }
            }, worker);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private <T> CompletableFuture<T> write(SqlWork<T> work) {
        return submit(db -> transaction(db, work));
    }

    private static <T> T transaction(Connection db, SqlWork<T> work) throws SQLException {
        execute(db, "BEGIN IMMEDIATE");
        try {
            T result = work.run(db);
            execute(db, "COMMIT");
            return result;
        } catch (SQLException | RuntimeException | Error e) {
            try { execute(db, "ROLLBACK"); } catch (SQLException rollback) { e.addSuppressed(rollback); }
            throw e;
        }
    }

    private static PreparedStatement prepare(Connection db, String sql, Object... values) throws SQLException {
        PreparedStatement statement = db.prepareStatement(sql);
        try {
            int index = 1;
            for (Object value : values) {
                // Bind composite keys in primary-key order; a pinned target adds one guard.
                if (value instanceof SessionTarget target) {
                    SessionKey key = target.key();
                    statement.setString(index++, key.owner().type().name());
                    statement.setString(index++, key.owner().key());
                    statement.setInt(index++, key.number());
                    if (target instanceof SessionStamp stamp) statement.setString(index++, stamp.generation());
                } else statement.setObject(index++, value);
            }
            return statement;
        } catch (SQLException | RuntimeException e) {
            try { statement.close(); } catch (SQLException close) { e.addSuppressed(close); }
            throw e;
        }
    }

    private static void execute(Connection db, String sql) throws SQLException {
        try (PreparedStatement statement = prepare(db, sql)) { statement.execute(); }
    }

    private static int update(Connection db, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(db, sql, values)) { return statement.executeUpdate(); }
    }

    private static <T> T one(Connection db, String sql, Row<T> reader, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(db, sql, values); ResultSet rs = statement.executeQuery()) {
            return rs.next() ? reader.read(rs) : null;
        }
    }

    private static <T> List<T> all(Connection db, String sql, Row<T> reader, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(db, sql, values); ResultSet rs = statement.executeQuery()) {
            List<T> rows = new ArrayList<>();
            while (rs.next()) rows.add(reader.read(rs));
            return List.copyOf(rows);
        }
    }

    private static ConversationRef ref(ConversationOwner owner, ResultSet rs) throws SQLException {
        var key = new SessionKey(owner, rs.getInt("session_no"));
        return new ConversationRef(new SessionStamp(key, rs.getString("generation")), rs.getString("title"),
                rs.getString("title_status"), rs.getLong("created_at"), rs.getLong("updated_at"),
                rs.getString("last_provider"), rs.getString("last_model"), rs.getInt("rounds"));
    }

    private static String guard(SessionTarget target) {
        return target instanceof SessionStamp ? " AND generation=?" : "";
    }

    private static ConversationRef require(Connection db, SessionTarget target) throws SQLException {
        ConversationRef result = one(db, SELECT + " AND c.session_no=?" + guard(target),
                rs -> ref(target.key().owner(), rs), target);
        if (result == null) throw new NoSuchElementException("Session not found");
        return result;
    }

    private static ConversationRef active(Connection db, ConversationOwner owner) throws SQLException {
        return one(db, SELECT + """
                AND c.session_no=(SELECT s.active_session_no FROM owner_state s
                          WHERE s.owner_type=c.owner_type AND s.owner_key=c.owner_key)
                """, rs -> ref(owner, rs), owner.type().name(), owner.key());
    }

    private static void activate(Connection db, SessionKey key) throws SQLException {
        update(db, """
                INSERT INTO owner_state(owner_type, owner_key, active_session_no) VALUES(?,?,?)
                ON CONFLICT(owner_type, owner_key) DO UPDATE SET active_session_no=excluded.active_session_no
                """, key);
    }

    private static int count(Connection db, ConversationOwner owner) throws SQLException {
        return one(db, "SELECT COUNT(*) FROM conversations WHERE owner_type=? AND owner_key=?",
                rs -> rs.getInt(1), owner.type().name(), owner.key());
    }

    private <T> CompletableFuture<T> writeWithLimit(ConversationOwner owner, LimitedWrite<T> operation) {
        CompletableFuture<Integer> limit = owner.type() == ConversationOwner.Type.PLAYER
                ? playerSessionLimit.apply(UUID.fromString(owner.key()))
                : CompletableFuture.completedFuture(sessionLimit);
        return limit.thenCompose(value -> write(db -> operation.run(db, value == null ? 1 : Math.max(1, value))));
    }

    @FunctionalInterface
    private interface LimitedWrite<T> { T run(Connection db, int limit) throws SQLException; }

    private ConversationRef create(Connection db, ConversationOwner owner, int limit) throws SQLException {
        if (count(db, owner) >= limit) throw new SessionLimitException(limit);
        String type = owner.type().name();
        String key = owner.key();
        // Allocate the first gap within the same write transaction as insertion.
        long number = 1;
        try (PreparedStatement statement = prepare(db,
                "SELECT session_no FROM conversations WHERE owner_type=? AND owner_key=? ORDER BY session_no",
                type, key); ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                long occupied = rows.getLong(1);
                if (occupied > number) break;
                if (occupied == number) number++;
            }
        }
        if (number > Integer.MAX_VALUE) throw new IllegalStateException("Session numbers exhausted");
        long now = System.currentTimeMillis();
        var address = new SessionKey(owner, (int) number);
        update(db, "INSERT INTO conversations(owner_type,owner_key,session_no,created_at,updated_at) VALUES(?,?,?,?,?)",
                address, now, now);
        activate(db, address);
        return require(db, address);
    }

    public CompletableFuture<ConversationRef> createConversation(ConversationOwner owner) {
        return writeWithLimit(owner, (db, limit) -> create(db, owner, limit));
    }

    public CompletableFuture<ConversationRef> getActiveConversation(ConversationOwner owner) {
        return writeWithLimit(owner, (db, limit) -> {
            ConversationRef current = active(db, owner);
            return current == null ? create(db, owner, limit) : current;
        });
    }

    record Session(ConversationRef ref, List<ConversationHistory.Message> messages) {}

    CompletableFuture<Session> loadActiveSession(ConversationOwner owner) {
        return writeWithLimit(owner, (db, limit) -> {
            ConversationRef current = active(db, owner);
            if (current == null) current = create(db, owner, limit);
            return new Session(current, messages(db, current.key()));
        });
    }

    public CompletableFuture<ConversationRef> setActiveConversation(SessionTarget target) {
        return write(db -> {
            ConversationRef current = require(db, target);
            activate(db, current.key());
            return current;
        });
    }

    /** Page numbers are zero-based. */
    public CompletableFuture<List<ConversationRef>> listConversations(ConversationOwner owner, int page, int pageSize) {
        if (page < 0 || pageSize < 1) return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid page"));
        return submit(db -> all(db, SELECT + " ORDER BY c.updated_at DESC, c.session_no DESC LIMIT ? OFFSET ?",
                rs -> ref(owner, rs), owner.type().name(), owner.key(), pageSize, (long) page * pageSize));
    }

    public CompletableFuture<Integer> countConversations(ConversationOwner owner) {
        return submit(db -> count(db, owner));
    }

    public CompletableFuture<ConversationRef> getConversation(SessionTarget target) {
        return submit(db -> require(db, target));
    }

    /** Read-only: never creates a session or changes the active selection. */
    CompletableFuture<SessionReview> reviewConversation(SessionKey key, int page) {
        if (page < 1) return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid review page"));
        return submit(db -> {
            ConversationRef conversation = require(db, key);
            int count = one(db, "SELECT COUNT(*) FROM messages WHERE " + KEY, rs -> rs.getInt(1), key);
            int pages = Math.max(1, Math.ceilDiv(count, 8));
            if (page > pages) throw new IllegalArgumentException("Invalid review page");
            List<ConversationHistory.Message> rows = all(db,
                    "SELECT * FROM messages WHERE " + KEY + " ORDER BY sequence LIMIT 8 OFFSET ?", rs ->
                    new ConversationHistory.Message(rs.getString("role"), rs.getString("content"), rs.getLong("created_at")),
                    key, (long)(page - 1) * 8);
            return new SessionReview(conversation, rows, page, pages);
        });
    }

    record SessionReview(ConversationRef ref, List<ConversationHistory.Message> messages, int page, int pages) {}

    private record CompletionSnapshot(List<ConversationRef> rows, long expires) {}
    private final Map<ConversationOwner, CompletionSnapshot> completionSnapshots = new LinkedHashMap<>(16, .75f, true);
    private final Set<ConversationOwner> completionPending = new HashSet<>();

    /** Bounded, nonblocking hints only. Execution always resolves and authorizes again. */
    List<ConversationRef> completionCandidates(ConversationOwner owner) {
        synchronized (completionSnapshots) {
            long now = System.nanoTime();
            CompletionSnapshot cached = completionSnapshots.get(owner);
            if ((cached == null || cached.expires() < now) && completionPending.size() < 128 && completionPending.add(owner)) {
                var query = listConversations(owner, 0, 100);
                query.whenComplete((rows, error) -> {
                    synchronized (completionSnapshots) {
                        completionPending.remove(owner);
                        if (error == null) {
                            completionSnapshots.put(owner, new CompletionSnapshot(rows, System.nanoTime() + TimeUnit.SECONDS.toNanos(2)));
                            while (completionSnapshots.size() > 128) completionSnapshots.remove(completionSnapshots.keySet().iterator().next());
                        }
                    }
                });
            }
            return cached == null ? List.of() : cached.rows();
        }
    }

    private static List<ConversationHistory.Message> messages(Connection db, SessionKey key) throws SQLException {
        return all(db, "SELECT * FROM messages WHERE " + KEY + " ORDER BY sequence", rs ->
                new ConversationHistory.Message(rs.getString("role"), rs.getString("content"), rs.getLong("created_at"),
                        rs.getString("block_type"), rs.getString("signature"), rs.getString("provider"),
                        rs.getString("protocol"), rs.getString("provider_metadata_json")), key);
    }

    public CompletableFuture<List<ConversationHistory.Message>> loadMessages(SessionTarget target) {
        return submit(db -> {
            if (one(db, "SELECT 1 FROM conversations WHERE " + KEY + guard(target), rs -> true, target) == null)
                throw new NoSuchElementException("Session not found");
            return messages(db, target.key());
        });
    }

    private static final Gson GSON = new Gson();

    private static String metadata(String json) {
        if (json == null) return "{}";
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            JsonElement parsed = GSON.getAdapter(JsonElement.class).read(reader);
            if (parsed != null && reader.peek() == JsonToken.END_DOCUMENT) return json;
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("Invalid provider metadata JSON");
        }
        throw new IllegalArgumentException("Invalid provider metadata JSON");
    }



    record Audit(String group,String option,String connection,String protocol,String model,long version,int listedPoints,int chargedPoints,String parameters) {}

    CompletableFuture<Void> appendRound(SessionStamp stamp,List<ConversationHistory.Message> messages,
            String provider,String model,java.util.function.BooleanSupplier stillCurrent,Audit audit) {
        List<ConversationHistory.Message> snapshot = List.copyOf(messages);
        return write(db -> {
            SessionKey key = stamp.key();
            if (!stillCurrent.getAsBoolean() || one(db, """
                    SELECT 1 FROM conversations c JOIN owner_state s USING(owner_type,owner_key)
                    WHERE owner_type=? AND owner_key=? AND c.session_no=? AND c.generation=?
                      AND c.session_no=s.active_session_no
                    """, rs -> true, stamp) == null) {
                throw new CancellationException("Session is no longer active");
            }
            if (snapshot.size() < 2 || !"user".equals(snapshot.getFirst().role()) ||
                    snapshot.subList(1, snapshot.size()).stream().anyMatch(m -> !"assistant".equals(m.role()))) {
                throw new IllegalArgumentException("Expected one user message followed by assistant messages");
            }
            long sequence = one(db, "SELECT COALESCE(MAX(sequence),0) FROM messages WHERE " + KEY,
                    rs -> rs.getLong(1), key);
            long firstSequence=sequence+1;
            for (ConversationHistory.Message message : snapshot) {
                ProviderResponseMetadata.requireWithinLimit(message.providerMetadataJson());
                update(db, """
                        INSERT INTO messages(owner_type, owner_key, session_no, sequence, role, content, provider, protocol,
                            provider_metadata_json, block_type, signature, created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                        """, key, ++sequence, message.role(), message.content(), message.provider(), message.protocol(),
                        metadata(message.providerMetadataJson()), message.blockType(), message.signature(), message.time());
            }
            if(audit!=null)update(db,"""
                INSERT INTO round_audits(owner_type,owner_key,session_no,first_sequence,last_sequence,group_id,option_id,connection_id,
                  protocol,model,config_version,listed_points,charged_points,parameters_json,created_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,key,firstSequence,sequence,audit.group(),audit.option(),audit.connection(),audit.protocol(),audit.model(),
                audit.version(),audit.listedPoints(),audit.chargedPoints(),metadata(audit.parameters()),System.currentTimeMillis());
            update(db, "UPDATE conversations SET updated_at=?, last_provider=?, last_model=? WHERE " + KEY,
                    System.currentTimeMillis(), provider, model, key);
            return null;
        });
    }

    CompletableFuture<List<Audit>> audits(SessionKey key) {
        return submit(db -> all(db, "SELECT * FROM round_audits WHERE " + KEY + " ORDER BY first_sequence",
                r -> new Audit(r.getString("group_id"), r.getString("option_id"), r.getString("connection_id"),
                        r.getString("protocol"), r.getString("model"), r.getLong("config_version"),
                        r.getInt("listed_points"), r.getInt("charged_points"), r.getString("parameters_json")), key));
    }

    private static void recoverTitles(Connection db) throws SQLException {
        execute(db, "UPDATE conversations SET title_status='FALLBACK' WHERE title_status='GENERATING'");
    }

    CompletableFuture<Boolean> claimTitleGeneration(SessionStamp stamp, String fallback) {
        return write(db -> update(db, "UPDATE conversations SET title_status='GENERATING', title=COALESCE(?,title) WHERE "
                + KEY + guard(stamp) + " AND title_status='NOT_STARTED'", fallback, stamp) == 1);
    }

    public CompletableFuture<Boolean> updateTitle(SessionStamp stamp, String title, String status) {
        return write(db -> {
            if (title == null || title.isBlank() || !Set.of("READY", "FALLBACK").contains(status))
                throw new IllegalArgumentException("Invalid title or status");
            return update(db, "UPDATE conversations SET title=?, title_status=? WHERE " + KEY + guard(stamp)
                    + " AND title_status='GENERATING'", title, status, stamp) == 1;
        });
    }

    static final int MAX_SESSION_NAME = 64;

    static boolean validSessionName(String name) {
        return name != null && !name.isBlank() && name.codePointCount(0, name.length()) <= MAX_SESSION_NAME
                && name.codePoints().noneMatch(c -> Character.isISOControl(c) || c == 0xA7
                || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                || Character.getType(c) == Character.LINE_SEPARATOR || Character.getType(c) == Character.PARAGRAPH_SEPARATOR);
    }

    CompletableFuture<ConversationRef> renameConversation(SessionTarget target, String name) {
        if (!validSessionName(name)) return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid session name"));
        return write(db -> {
            if (update(db, "UPDATE conversations SET title=?, title_status='READY', updated_at=? WHERE " + KEY + guard(target),
                    name.strip(), System.currentTimeMillis(), target) == 0) throw new NoSuchElementException("Session not found");
            return require(db, target);
        });
    }

    public CompletableFuture<ConversationRef> deleteConversation(SessionTarget target) {
        ConversationOwner owner = target.key().owner();
        return writeWithLimit(owner, (db, limit) -> {
            if (update(db, "DELETE FROM conversations WHERE " + KEY + guard(target), target) == 0)
                throw new NoSuchElementException("Session not found");
            ConversationRef current = active(db, owner);
            if (current != null) return current;
            ConversationRef latest = one(db, SELECT + " ORDER BY c.updated_at DESC, c.session_no DESC LIMIT 1",
                    rs -> ref(owner, rs), owner.type().name(), owner.key());
            if (latest == null) return create(db, owner, limit);
            activate(db, latest.key());
            return latest;
        });
    }

    public CompletableFuture<ConversationRef> deleteAllConversations(ConversationOwner owner) {
        return writeWithLimit(owner, (db, limit) -> {
            update(db, "DELETE FROM conversations WHERE owner_type=? AND owner_key=?", owner.type().name(), owner.key());
            return create(db, owner, limit);
        });
    }

    public CompletableFuture<Void> setLocked(ConversationOwner owner, boolean locked) {
        return write(db -> {
            update(db, """
                    INSERT INTO owner_state(owner_type, owner_key, locked) VALUES(?,?,?)
                    ON CONFLICT(owner_type, owner_key) DO UPDATE SET locked=excluded.locked
                    """, owner.type().name(), owner.key(), locked ? 1 : 0);
            return null;
        });
    }

    public CompletableFuture<Boolean> isLocked(ConversationOwner owner) {
        return submit(db -> Boolean.TRUE.equals(one(db, "SELECT locked FROM owner_state WHERE owner_type=? AND owner_key=?",
                rs -> rs.getBoolean(1), owner.type().name(), owner.key())));
    }

    /** Stops accepting work and drains accepted transactions before returning. */
    @Override
    public void close() { worker.close(); }
}
