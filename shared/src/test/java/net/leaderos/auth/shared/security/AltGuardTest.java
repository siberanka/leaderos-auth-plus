package net.leaderos.auth.shared.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class AltGuardTest {
    @TempDir
    Path temporaryDirectory;

    private final AtomicLong clock = new AtomicLong(1_000_000_000_000L);
    private final AltGuardPolicy policy = policy(true, AltGuardPolicy.Action.DENY, Collections.emptyList());

    private AltGuardPolicy policy(boolean enabled, AltGuardPolicy.Action fourth, java.util.Collection<String> exempt) {
        Map<Integer, AltGuardPolicy.Action> actions = new HashMap<>();
        actions.put(2, AltGuardPolicy.Action.WARN);
        actions.put(3, AltGuardPolicy.Action.TITLE);
        actions.put(4, fourth);
        return new AltGuardPolicy(enabled, 30, actions, exempt);
    }

    private RegistrationSecurityStore store(String file) throws Exception {
        RegistrationSecurityStore store = initializedStore(dataSource(file));
        store.setClock(clock::get);
        return store;
    }

    private void record(RegistrationSecurityStore store, String name, String ip) {
        assertTrue(store.recordAuthenticatedAccount(uuid(), name, ip));
        clock.addAndGet(1000);
    }

    private AltGuardPolicy.View view(RegistrationSecurityStore store, String name) {
        return store.evaluateAltNetwork("10.0.0.1", name, policy.cutoffMillis(clock.get()));
    }

    private AltGuardPolicy.Admission admit(RegistrationSecurityStore store, String name, AltGuardPolicy selected) {
        return store.admitAuthenticated(uuid(), name, "10.0.0.1", selected);
    }

    @Test
    void ranksFollowFirstSeenOrder() throws Exception {
        RegistrationSecurityStore store = store("ranks.db");
        record(store, "A", "10.0.0.1");
        record(store, "B", "10.0.0.1");
        record(store, "C", "10.0.0.1");
        assertEquals(1, view(store, "A").getRank());
        assertEquals(2, view(store, "B").getRank());
        assertEquals(3, view(store, "C").getRank());
        assertEquals(4, view(store, "D").getRank());
        assertFalse(view(store, "D").isMember());
    }

    @Test
    void ipRotationStillCounts() throws Exception {
        RegistrationSecurityStore store = store("rotation.db");
        record(store, "A", "10.0.0.1");
        record(store, "B", "10.0.0.1");
        record(store, "C", "10.0.0.1");
        record(store, "D", "10.0.0.2");
        assertEquals(4, view(store, "D").getRank());
    }

    @Test
    void newerAccountsCannotEscalateOlderOne() throws Exception {
        RegistrationSecurityStore store = store("older.db");
        record(store, "A", "10.0.0.1");
        record(store, "X", "10.0.0.1");
        record(store, "Y", "10.0.0.1");
        record(store, "Z", "10.0.0.1");
        assertEquals(1, view(store, "A").getRank());
        AltGuardPolicy.Admission result = admit(store, "A", policy);
        assertEquals(AltGuardPolicy.Action.NONE, result.getAction());
        assertTrue(result.isRecorded());
    }

    @Test
    void returningMainKeepsRankOne() throws Exception {
        RegistrationSecurityStore store = store("returning.db");
        record(store, "A", "10.0.0.1");
        clock.addAndGet(40L * 86_400_000L);
        record(store, "B", "10.0.0.1");
        record(store, "C", "10.0.0.1");
        record(store, "D", "10.0.0.1");
        assertEquals(1, view(store, "A").getRank());
        assertFalse(view(store, "A").isMember());
        assertTrue(admit(store, "A", policy).isRecorded());
        assertEquals(2, view(store, "B").getRank());
        assertEquals(3, view(store, "C").getRank());
        assertEquals(4, view(store, "D").getRank());
    }

    @Test
    void windowIgnoresOldLinks() throws Exception {
        RegistrationSecurityStore store = store("window.db");
        record(store, "A", "10.0.0.1");
        record(store, "B", "10.0.0.1");
        record(store, "C", "10.0.0.1");
        clock.addAndGet(31L * 86_400_000L);
        assertEquals(1, view(store, "D").getRank());
    }

    @Test
    void deniedAdmissionWritesNothing() throws Exception {
        RegistrationSecurityStore store = store("denied.db");
        record(store, "A", "10.0.0.1");
        record(store, "B", "10.0.0.1");
        record(store, "C", "10.0.0.1");
        AltGuardPolicy.Admission denied = admit(store, "D", policy);
        assertEquals(AltGuardPolicy.Action.DENY, denied.getAction());
        assertFalse(denied.isRecorded());
        assertFalse(view(store, "D").isMember());
        assertEquals(4, view(store, "D").getRank());
        AltGuardPolicy.Admission banned = admit(store, "D", policy(true, AltGuardPolicy.Action.BAN, Collections.emptyList()));
        assertEquals(AltGuardPolicy.Action.BAN, banned.getAction());
        assertFalse(banned.isRecorded());
        assertFalse(view(store, "D").isMember());
        assertEquals(4, view(store, "D").getRank());
    }

    @Test
    void allowedAdmissionRecords() throws Exception {
        RegistrationSecurityStore store = store("allowed.db");
        record(store, "A", "10.0.0.1");
        AltGuardPolicy.Admission b = admit(store, "B", policy);
        assertEquals(AltGuardPolicy.Action.WARN, b.getAction());
        assertTrue(b.isRecorded());
        clock.addAndGet(1000);
        AltGuardPolicy.Admission c = admit(store, "C", policy);
        assertEquals(AltGuardPolicy.Action.TITLE, c.getAction());
        assertTrue(c.isRecorded());
        assertTrue(view(store, "C").isMember());
        assertEquals(3, view(store, "C").getRank());
    }

    @Test
    void concurrentAdmissionsAtTheBoundary() throws Exception {
        RegistrationSecurityStore store = store("concurrent.db");
        record(store, "A", "10.0.0.1");
        record(store, "B", "10.0.0.1");
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<AltGuardPolicy.Admission> c = executor.submit(() -> {
                start.await();
                return admit(store, "C", policy);
            });
            Future<AltGuardPolicy.Admission> d = executor.submit(() -> {
                start.await();
                return admit(store, "D", policy);
            });
            start.countDown();
            AltGuardPolicy.Admission first = c.get();
            AltGuardPolicy.Admission second = d.get();
            assertFalse(first.isError());
            assertFalse(second.isError());
            assertNotEquals(first.isRecorded(), second.isRecorded());
            assertEquals(AltGuardPolicy.Action.TITLE, first.isRecorded() ? first.getAction() : second.getAction());
            assertEquals(AltGuardPolicy.Action.DENY, first.isRecorded() ? second.getAction() : first.getAction());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void policy() throws Exception {
        assertEquals(AltGuardPolicy.Action.NONE, policy.actionFor(1));
        assertEquals(AltGuardPolicy.Action.DENY, policy.actionFor(9));
        assertEquals(AltGuardPolicy.Action.NONE, policy(false, AltGuardPolicy.Action.DENY, Collections.emptyList()).actionFor(9));
        Map<String, String> raw = new HashMap<>();
        raw.put("2", "warn");
        raw.put(" 3 ", "TITLE");
        raw.put("x", "BAN");
        raw.put("0", "KICK");
        raw.put("4", "nope");
        Map<Integer, AltGuardPolicy.Action> expected = new HashMap<>();
        expected.put(2, AltGuardPolicy.Action.WARN);
        expected.put(3, AltGuardPolicy.Action.TITLE);
        assertEquals(expected, AltGuardPolicy.parseActions(raw));
        AltGuardPolicy exempt = policy(true, AltGuardPolicy.Action.DENY, Arrays.asList("Steve"));
        assertTrue(exempt.isExempt("steve "));
        RegistrationSecurityStore store = store("exempt.db");
        record(store, "A", "10.0.0.1");
        record(store, "B", "10.0.0.1");
        record(store, "C", "10.0.0.1");
        assertEquals(4, view(store, "Steve").getRank());
        AltGuardPolicy.Admission result = admit(store, "Steve", exempt);
        assertEquals(AltGuardPolicy.Action.NONE, result.getAction());
        assertTrue(result.isRecorded());
    }

    @Test
    void helpers() {
        assertEquals(0, AltGuardPolicy.parseDurationMillis("permanent"));
        assertEquals(0, AltGuardPolicy.parseDurationMillis(""));
        assertEquals(1_800_000, AltGuardPolicy.parseDurationMillis("30m"));
        assertEquals(7_200_000, AltGuardPolicy.parseDurationMillis("2h"));
        assertEquals(86_400_000, AltGuardPolicy.parseDurationMillis("1d"));
        assertEquals(-1, AltGuardPolicy.parseDurationMillis("0d"));
        assertEquals(-1, AltGuardPolicy.parseDurationMillis("100001d"));
        assertEquals(-1, AltGuardPolicy.parseDurationMillis("5w"));
        assertEquals(-1, AltGuardPolicy.parseDurationMillis("1d;op"));
        assertTrue(AltGuardPolicy.isSafeCommandName("Steve_1"));
        assertTrue(AltGuardPolicy.isSafeCommandName(".BedrockGuy"));
        assertFalse(AltGuardPolicy.isSafeCommandName("a;op x"));
        assertFalse(AltGuardPolicy.isSafeCommandName("a b"));
        assertFalse(AltGuardPolicy.isSafeCommandName(""));
        assertFalse(AltGuardPolicy.isSafeCommandName("123456789012345678901234567890123"));
        assertEquals("abc", AltGuardPolicy.sanitizeReason("a\nb\r\tc"));
        char[] chars = new char[300];
        Arrays.fill(chars, 'x');
        assertEquals(200, AltGuardPolicy.sanitizeReason(new String(chars)).length());
    }

    private RegistrationSecurityStore initializedStore(DataSource source) throws Exception {
        createLegacySchema(source);
        RegistrationSecurityStore store = new RegistrationSecurityStore(source, "test_",
                RegistrationSecurityStore.Dialect.SQLITE, 64, (message, error) -> { });
        assertTrue(store.initialize());
        return store;
    }

    private DataSource dataSource(String file) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + temporaryDirectory.resolve(file) + "?busy_timeout=30000");
        return dataSource;
    }

    private static void createLegacySchema(DataSource source) throws Exception {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("CREATE TABLE IF NOT EXISTS test_playertable ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, uuid VARCHAR(36) UNIQUE, name VARCHAR(32))");
            statement.execute("CREATE TABLE IF NOT EXISTS test_iptable ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, ipaddr VARCHAR(64), playerid INTEGER, date DATETIME)");
            statement.execute("CREATE TABLE IF NOT EXISTS test_registrationtable ("
                    + "ipaddr VARCHAR(64) PRIMARY KEY, count INTEGER NOT NULL)");
        }
    }

    private static String uuid() {
        return UUID.randomUUID().toString();
    }
}
