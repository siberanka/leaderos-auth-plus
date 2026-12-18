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

    private AltGuardPolicy sharedPolicy(int threshold) {
        Map<Integer, AltGuardPolicy.Action> actions = new HashMap<>();
        actions.put(2, AltGuardPolicy.Action.WARN);
        actions.put(3, AltGuardPolicy.Action.TITLE);
        actions.put(4, AltGuardPolicy.Action.DENY);
        return new AltGuardPolicy(true, 30, actions, Collections.emptyList(), threshold);
    }

    @Test
    void trustedAccountsAreNeverRefused() throws Exception {
        RegistrationSecurityStore store = store("known.db");
        for (String name : new String[]{"A", "B", "C", "D", "E"}) {
            record(store, name, "10.0.0.1");
        }
        AltGuardPolicy.View view = view(store, "E");
        assertTrue(view.isKnown());
        assertTrue(view.isTrusted());
        assertEquals(5, view.getRank());
        AltGuardPolicy.Admission denied = admit(store, "E", policy);
        assertEquals(AltGuardPolicy.Action.TITLE, denied.getAction());
        assertTrue(denied.isRecorded());
        AltGuardPolicy.Admission banned = admit(store, "E", policy(true, AltGuardPolicy.Action.BAN, Collections.emptyList()));
        assertEquals(AltGuardPolicy.Action.TITLE, banned.getAction());
        Map<Integer, AltGuardPolicy.Action> onlyBan = new HashMap<>();
        onlyBan.put(4, AltGuardPolicy.Action.BAN);
        assertEquals(AltGuardPolicy.Action.NONE,
                admit(store, "E", new AltGuardPolicy(true, 30, onlyBan, Collections.emptyList())).getAction());
        assertEquals(AltGuardPolicy.Action.DENY, admit(store, "F", policy).getAction());
    }

    @Test
    void registrationDoesNotMakeAnAccountKnown() throws Exception {
        RegistrationSecurityStore store = store("registered.db");
        record(store, "A", "10.0.0.1");
        record(store, "B", "10.0.0.1");
        record(store, "C", "10.0.0.1");
        assertTrue(store.recordRegisteredAccount(uuid(), "D", "10.0.0.1"));
        AltGuardPolicy.View view = view(store, "D");
        assertFalse(view.isKnown());
        assertEquals(4, view.getRank());
        AltGuardPolicy.Admission result = admit(store, "D", policy);
        assertEquals(AltGuardPolicy.Action.DENY, result.getAction());
        assertFalse(result.isRecorded());
        assertFalse(view(store, "D").isKnown());
    }

    @Test
    void purgeClearsTheWholeHistoryAndNothingComesBack() throws Exception {
        DataSource source = dataSource("purge.db");
        RegistrationSecurityStore store = initializedStore(source);
        store.setClock(clock::get);
        for (String name : new String[]{"A", "B", "C"}) {
            assertTrue(admit(store, name, policy).isRecorded());
            clock.addAndGet(1000);
        }
        assertTrue(store.allowAccount("Old"));
        assertEquals(AltGuardPolicy.Action.DENY, admit(store, "D", policy).getAction());
        RegistrationDecision pending = store.reserve("10.0.0.9", "Pending", 3, 600);
        assertTrue(pending.isAllowed());
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO test_playertable (uuid, name) VALUES ('u1', 'A')");
            statement.execute("INSERT INTO test_iptable (ipaddr, playerid, date) VALUES ('10.0.0.1', 1, '2026-01-01')");
            statement.execute("INSERT INTO test_registrationtable (ipaddr, count) VALUES ('10.0.0.1', 5)");
        }

        assertTrue(store.purgeAltGuardHistory() > 0);

        for (String table : new String[]{"registration_accounts_v2", "registration_links_v2", "alt_guard_admitted_v1",
                "alt_guard_trusted_v1", "playertable", "iptable", "registrationtable"}) {
            assertEquals(0, count(source, "test_" + table), table);
        }
        // Registrations in progress and the upgrade markers stay.
        assertEquals(1, count(source, "test_registration_reservations_v2"));
        assertTrue(store.commit(pending.getReservationToken(), uuid(), "Pending", "10.0.0.9"));
        assertFalse(view(store, "Old").isTrusted());

        // A restart imports and trusts nothing again.
        RegistrationSecurityStore restarted = initializedStore(source);
        restarted.setClock(clock::get);
        assertFalse(restarted.evaluateAltNetwork("10.0.0.1", "A", policy).isKnown());
        // Every account starts over: the first logins after the purge fill the limit.
        assertEquals(AltGuardPolicy.Action.NONE, admit(restarted, "D", policy).getAction());
        clock.addAndGet(1000);
        assertEquals(AltGuardPolicy.Action.WARN, admit(restarted, "C", policy).getAction());
        clock.addAndGet(1000);
        assertEquals(AltGuardPolicy.Action.TITLE, admit(restarted, "B", policy).getAction());
        clock.addAndGet(1000);
        assertEquals(AltGuardPolicy.Action.DENY, admit(restarted, "A", policy).getAction());

        // Purging again is safe; an empty history purges to zero rows.
        assertTrue(restarted.purgeAltGuardHistory() > 0);
        assertEquals(0L, restarted.purgeAltGuardHistory());
    }

    @Test
    void purgeRunsAgainstConcurrentLoginsWithoutLosingTheLock() throws Exception {
        RegistrationSecurityStore store = store("purge-race.db");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch start = new CountDownLatch(1);
            java.util.List<Future<?>> tasks = new java.util.ArrayList<>();
            for (int i = 0; i < 3; i++) {
                int number = i;
                tasks.add(pool.submit(() -> {
                    start.await();
                    for (int j = 0; j < 10; j++) {
                        assertNotNull(store.admitAuthenticated(uuid(), "p" + number + "_" + j,
                                "10.1." + number + ".1", policy));
                    }
                    return null;
                }));
            }
            tasks.add(pool.submit(() -> {
                start.await();
                for (int j = 0; j < 5; j++) {
                    assertTrue(store.purgeAltGuardHistory() >= 0);
                }
                return null;
            }));
            start.countDown();
            for (Future<?> task : tasks) {
                task.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertTrue(store.purgeAltGuardHistory() >= 0);
        assertFalse(view(store, "p0_0").isKnown());
    }

    private static long count(DataSource source, String table) throws Exception {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement();
                java.sql.ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            result.next();
            return result.getLong(1);
        }
    }

    @Test
    void upgradeTreatsExistingAccountsAsKnown() throws Exception {
        DataSource source = dataSource("upgrade.db");
        RegistrationSecurityStore first = initializedStore(source);
        first.setClock(clock::get);
        for (String name : new String[]{"A", "B", "C", "D"}) {
            assertTrue(first.recordRegisteredAccount(uuid(), name, "10.0.0.1"));
            clock.addAndGet(1000);
        }
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM test_registration_meta_v2 WHERE meta_key IN "
                    + "('alt_guard_admitted_seeded', 'alt_guard_trusted_seeded')");
        }
        RegistrationSecurityStore upgraded = initializedStore(source);
        upgraded.setClock(clock::get);
        assertEquals(AltGuardPolicy.Action.TITLE, admit(upgraded, "D", policy).getAction());
        assertEquals(AltGuardPolicy.Action.DENY, admit(upgraded, "E", policy).getAction());
        // Seeding runs once: a later registration is not admitted by a restart.
        assertTrue(upgraded.recordRegisteredAccount(uuid(), "F", "10.0.0.1"));
        RegistrationSecurityStore restarted = initializedStore(source);
        restarted.setClock(clock::get);
        assertFalse(restarted.evaluateAltNetwork("10.0.0.1", "F", policy).isKnown());
        assertTrue(restarted.evaluateAltNetwork("10.0.0.1", "D", policy).isTrusted());
    }

    @Test
    void sharedAddressesAreIgnored() throws Exception {
        RegistrationSecurityStore store = store("shared.db");
        for (String name : new String[]{"A", "B", "C", "X"}) {
            record(store, name, "10.0.0.1");
        }
        // A configured threshold at or below the limit is raised to limit + 1 (here 4).
        AltGuardPolicy shared = sharedPolicy(3);
        assertEquals(4, shared.getEffectiveSharedIpThreshold());
        AltGuardPolicy.View view = store.evaluateAltNetwork("10.0.0.1", "D", shared);
        assertTrue(view.isSharedIp());
        assertEquals(1, view.getRank());
        assertEquals(AltGuardPolicy.Action.NONE, admit(store, "D", shared).getAction());
        assertEquals(AltGuardPolicy.Action.DENY, admit(store, "E", sharedPolicy(0)).getAction());
        // A shared address of the account's own history is skipped as well.
        record(store, "P", "10.0.0.9");
        record(store, "Q", "10.0.0.9");
        assertTrue(store.recordAuthenticatedAccount(uuid(), "Q", "10.0.0.1"));
        assertEquals(2, store.evaluateAltNetwork("10.0.0.9", "Q", shared).getRank());
        // Below the effective threshold an address is never shared, so one person cannot exempt their own address.
        RegistrationSecurityStore own = store("shared-own.db");
        join(own, "A", "10.0.0.1", shared);
        join(own, "B", "10.0.0.1", shared);
        join(own, "C", "10.0.0.1", shared);
        AltGuardPolicy.Admission fourth = join(own, "D", "10.0.0.1", shared);
        assertEquals(AltGuardPolicy.Action.DENY, fourth.getAction());
        assertEquals(AltGuardPolicy.Reason.NEW_ACCOUNT_OVER_LIMIT, fourth.getReason());
    }

    @Test
    void staffAllowAndForget() throws Exception {
        RegistrationSecurityStore store = store("staff.db");
        record(store, "A", "10.0.0.1");
        record(store, "B", "10.0.0.1");
        record(store, "C", "10.0.0.1");
        assertEquals(Boolean.TRUE, store.allowAccount("D"));
        assertEquals(AltGuardPolicy.Action.TITLE, admit(store, "D", policy).getAction());
        assertEquals(Boolean.TRUE, store.forgetAccount("b"));
        assertEquals(Boolean.FALSE, store.forgetAccount("nobody"));
        assertEquals(2, view(store, "C").getRank());
        AltGuardPolicy.View inspected = store.inspectAccount("C", policy);
        assertTrue(inspected.isKnown());
        assertTrue(inspected.isTrusted());
        assertEquals(2, inspected.getRank());
        assertEquals(AltGuardPolicy.Action.WARN, policy.actionFor(inspected));
        assertTrue(AltGuardStaff.formatCheck("{player} {rank}/{size} {action} {network}", "C", inspected, policy)
                .startsWith("C 2/3 WARN A, C"));
        assertTrue(new AltGuardPolicy(true, 30, null, null, 0, true).isMonitor());
        assertEquals(256, sharedPolicy(1000).getSharedIpThreshold());
        assertEquals(2, sharedPolicy(1).getSharedIpThreshold());
        assertEquals(0, sharedPolicy(-5).getSharedIpThreshold());
        assertEquals(8, sharedPolicy(0).getEffectiveSharedIpThreshold());
        assertEquals(30, sharedPolicy(30).getEffectiveSharedIpThreshold());
        assertTrue(AltGuardStaff.formatCheck("{trusted} {reason}", "C", inspected, policy).equals("true TRUSTED"));
    }

    // ---- 1.3.2: limit, merge and trust rules -------------------------------------------------------------

    private AltGuardPolicy.Admission join(RegistrationSecurityStore store, String name, String ip,
            AltGuardPolicy selected) {
        AltGuardPolicy.Admission admission = store.admitAuthenticated(uuid(), name, ip, selected);
        assertFalse(admission.isError());
        clock.addAndGet(1000);
        return admission;
    }

    private AltGuardPolicy.Verdict look(RegistrationSecurityStore store, String name, String ip) {
        return policy.judge(store.evaluateAltNetwork(ip, name, policy));
    }

    private void assertRefused(AltGuardPolicy.Admission admission, AltGuardPolicy.Reason reason) {
        assertEquals(AltGuardPolicy.Action.DENY, admission.getAction());
        assertFalse(admission.isRecorded());
        assertEquals(reason, admission.getReason());
    }

    private void assertAdmitted(AltGuardPolicy.Admission admission) {
        assertTrue(admission.getAction().records(), () -> "refused: " + admission.getReason());
        assertTrue(admission.isRecorded());
    }

    @Test
    void newAccountIsRefusedOnceTheNetworkHoldsTheLimit() throws Exception {
        RegistrationSecurityStore store = store("limit.db");
        assertEquals(3, policy.getLimit());
        assertEquals(AltGuardPolicy.Action.NONE, join(store, "A", "10.0.0.1", policy).getAction());
        assertEquals(AltGuardPolicy.Action.WARN, join(store, "B", "10.0.0.1", policy).getAction());
        assertEquals(AltGuardPolicy.Action.TITLE, join(store, "C", "10.0.0.1", policy).getAction());
        AltGuardPolicy.Verdict preLogin = look(store, "D", "10.0.0.1");
        assertEquals(AltGuardPolicy.Action.DENY, preLogin.getAction());
        assertEquals(AltGuardPolicy.Reason.NEW_ACCOUNT_OVER_LIMIT, preLogin.getReason());
        assertRefused(join(store, "D", "10.0.0.1", policy), AltGuardPolicy.Reason.NEW_ACCOUNT_OVER_LIMIT);
        // The same new account from a fresh address is a separate history and is let in.
        assertAdmitted(join(store, "D", "10.0.0.2", policy));
        // Existing accounts keep working and keep their ranks.
        assertAdmitted(join(store, "C", "10.0.0.1", policy));
        assertEquals(3, view(store, "C").getRank());
    }

    @Test
    void mergingHistoriesKeepsOnlyTheOldestAccounts() throws Exception {
        RegistrationSecurityStore store = store("merge.db");
        join(store, "A", "10.0.0.1", policy);
        join(store, "B", "10.0.0.1", policy);
        join(store, "C", "10.0.0.1", policy);
        // The player changes address and opens a fourth account there: nothing links it yet.
        assertAdmitted(join(store, "D", "10.0.0.2", policy));
        // Logging in with the old main from the new address joins the histories; the main is among the oldest.
        AltGuardPolicy.View merged = store.evaluateAltNetwork("10.0.0.2", "A", policy);
        assertTrue(merged.isMerge());
        assertEquals(1, merged.getRank());
        assertAdmitted(join(store, "A", "10.0.0.2", policy));
        // The newest account is now over the limit, from any address.
        assertRefused(join(store, "D", "10.0.0.2", policy), AltGuardPolicy.Reason.RANK_OVER_LIMIT);
        assertRefused(join(store, "D", "10.0.0.1", policy), AltGuardPolicy.Reason.RANK_OVER_LIMIT);
        assertRefused(join(store, "D", "10.0.0.3", policy), AltGuardPolicy.Reason.RANK_OVER_LIMIT);
        // The three oldest keep working from every address.
        assertAdmitted(join(store, "B", "10.0.0.2", policy));
        assertAdmitted(join(store, "C", "10.0.0.3", policy));
    }

    @Test
    void newerAccountCannotJoinAnOlderHistory() throws Exception {
        RegistrationSecurityStore store = store("join.db");
        join(store, "A", "10.0.0.1", policy);
        join(store, "B", "10.0.0.1", policy);
        join(store, "C", "10.0.0.1", policy);
        join(store, "D", "10.0.0.2", policy);
        // The new account tries the old address: it would be fourth in the combined history, nothing is written.
        AltGuardPolicy.Admission refused = join(store, "D", "10.0.0.1", policy);
        assertRefused(refused, AltGuardPolicy.Reason.MERGE_OVER_LIMIT);
        assertTrue(refused.getView().isMerge());
        assertEquals(4, view(store, "D").getRank());
        assertFalse(store.evaluateAltNetwork("10.0.0.2", "D", policy).isMerge());
        assertAdmitted(join(store, "D", "10.0.0.2", policy));
        // A new account on the second address is refused once D and an old account share it.
        join(store, "A", "10.0.0.2", policy);
        assertRefused(join(store, "E", "10.0.0.2", policy), AltGuardPolicy.Reason.NEW_ACCOUNT_OVER_LIMIT);
    }

    @Test
    void historyIsFollowedAcrossEveryAddress() throws Exception {
        RegistrationSecurityStore store = store("transitive.db");
        join(store, "A", "10.0.0.1", policy);
        join(store, "B", "10.0.0.1", policy);
        join(store, "C", "10.0.0.1", policy);
        join(store, "D", "10.0.0.2", policy);
        join(store, "E", "10.0.0.3", policy);
        assertAdmitted(join(store, "D", "10.0.0.3", policy));
        assertAdmitted(join(store, "A", "10.0.0.3", policy));
        // E never used A's address, but A and D link it to the whole history (three hops away).
        AltGuardPolicy.View view = store.evaluateAltNetwork("10.0.0.3", "E", policy);
        java.util.List<String> names = new java.util.ArrayList<>();
        for (String key : view.getOrderedAccounts()) {
            names.add(view.getDisplayNames().get(key));
        }
        assertEquals(Arrays.asList("A", "B", "C", "D", "E"), names);
        assertRefused(join(store, "E", "10.0.0.3", policy), AltGuardPolicy.Reason.RANK_OVER_LIMIT);
        assertRefused(join(store, "D", "10.0.0.2", policy), AltGuardPolicy.Reason.RANK_OVER_LIMIT);
        // A new account on any address of the history is refused; on an unrelated address it is a new history.
        assertRefused(join(store, "F", "10.0.0.2", policy), AltGuardPolicy.Reason.NEW_ACCOUNT_OVER_LIMIT);
        assertAdmitted(join(store, "F", "10.0.0.8", policy));
    }

    @Test
    void refusedLoginsCannotDisplaceAnyone() throws Exception {
        RegistrationSecurityStore store = store("displace.db");
        join(store, "A", "10.0.0.1", policy);
        join(store, "B", "10.0.0.1", policy);
        join(store, "C", "10.0.0.1", policy);
        for (int i = 0; i < 20; i++) {
            assertTrue(store.recordRegisteredAccount(uuid(), "Spam" + i, "10.0.0.1"));
            assertRefused(join(store, "Spam" + i, "10.0.0.1", policy),
                    AltGuardPolicy.Reason.NEW_ACCOUNT_OVER_LIMIT);
        }
        // Refused registrations are neither counted nor followed, and they never make the address shared.
        AltGuardPolicy shared = sharedPolicy(4);
        assertFalse(store.evaluateAltNetwork("10.0.0.1", "Z", shared).isSharedIp());
        assertEquals(AltGuardPolicy.Action.DENY, admit(store, "Z", shared).getAction());
        for (String name : new String[]{"A", "B", "C"}) {
            assertAdmitted(join(store, name, "10.0.0.1", policy));
        }
        assertEquals(3, view(store, "C").getRank());
        // A refused registration that comes back from another address still carries its own history.
        assertRefused(join(store, "Spam0", "10.0.0.5", policy), AltGuardPolicy.Reason.NEW_ACCOUNT_OVER_LIMIT);
    }

    @Test
    void ownerOfAnAccountIsNeverNeededToRefuseIt() throws Exception {
        // Nothing an outsider does without logging in (connecting with someone's name, registering other
        // names) is recorded, so ranks of existing accounts never change through such attempts.
        RegistrationSecurityStore store = store("outsider.db");
        join(store, "Victim", "10.0.0.1", policy);
        join(store, "X1", "10.0.0.7", policy);
        join(store, "X2", "10.0.0.7", policy);
        join(store, "X3", "10.0.0.7", policy);
        for (int i = 0; i < 5; i++) {
            look(store, "Victim", "10.0.0.7");
            assertTrue(store.recordRegisteredAccount(uuid(), "Fake" + i, "10.0.0.1"));
        }
        assertEquals(1, view(store, "Victim").getRank());
        assertAdmitted(join(store, "Victim", "10.0.0.1", policy));
        assertFalse(store.evaluateAltNetwork("10.0.0.1", "Victim", policy).isMerge());
    }

    @Test
    void trustedHistoryIsKeptButCannotGrow() throws Exception {
        RegistrationSecurityStore store = store("trusted-grow.db");
        for (String name : new String[]{"T1", "T2", "T3", "T4", "T5"}) {
            record(store, name, "10.0.0.1");
        }
        for (String name : new String[]{"T1", "T2", "T3", "T4", "T5"}) {
            AltGuardPolicy.Admission admission = join(store, name, "10.0.0.1", policy);
            assertAdmitted(admission);
            assertEquals(AltGuardPolicy.Reason.TRUSTED, admission.getReason());
        }
        assertRefused(join(store, "N", "10.0.0.1", policy), AltGuardPolicy.Reason.NEW_ACCOUNT_OVER_LIMIT);
        // A new account made elsewhere is let in until a trusted account joins that address.
        assertAdmitted(join(store, "K", "10.0.0.2", policy));
        assertRefused(join(store, "K", "10.0.0.1", policy), AltGuardPolicy.Reason.MERGE_OVER_LIMIT);
        assertAdmitted(join(store, "T2", "10.0.0.2", policy));
        assertRefused(join(store, "K", "10.0.0.2", policy), AltGuardPolicy.Reason.RANK_OVER_LIMIT);
        // Staff can still let a refused account in.
        assertEquals(Boolean.TRUE, store.allowAccount("K"));
        assertEquals(AltGuardPolicy.Reason.TRUSTED, join(store, "K", "10.0.0.2", policy).getReason());
    }

    @Test
    void banIsOnlyUsedWhenEnabled() throws Exception {
        Map<Integer, AltGuardPolicy.Action> actions = new HashMap<>();
        actions.put(2, AltGuardPolicy.Action.WARN);
        actions.put(4, AltGuardPolicy.Action.BAN);
        AltGuardPolicy off = new AltGuardPolicy(true, 30, actions, null, 0, false, false);
        AltGuardPolicy on = new AltGuardPolicy(true, 30, actions, null, 0, false, true);
        assertEquals(AltGuardPolicy.Action.DENY, off.actionFor(4));
        assertEquals(AltGuardPolicy.Action.BAN, on.actionFor(9));
        assertEquals(3, off.getLimit());
        RegistrationSecurityStore store = store("ban.db");
        join(store, "A", "10.0.0.1", off);
        join(store, "B", "10.0.0.1", off);
        join(store, "C", "10.0.0.1", off);
        assertEquals(AltGuardPolicy.Action.DENY, join(store, "D", "10.0.0.1", off).getAction());
        assertEquals(AltGuardPolicy.Action.BAN, join(store, "D", "10.0.0.1", on).getAction());
        // A known account over the limit is only ever refused, never banned or kicked.
        join(store, "E", "10.0.0.2", on);
        join(store, "A", "10.0.0.2", on);
        assertEquals(AltGuardPolicy.Action.DENY, join(store, "E", "10.0.0.2", on).getAction());
        actions.put(4, AltGuardPolicy.Action.KICK);
        AltGuardPolicy kick = new AltGuardPolicy(true, 30, actions, null, 0, false, false);
        assertEquals(AltGuardPolicy.Action.KICK, join(store, "F", "10.0.0.1", kick).getAction());
        assertEquals(AltGuardPolicy.Action.DENY, join(store, "E", "10.0.0.2", kick).getAction());
    }

    @Test
    void withoutARefusingRankThereIsNoLimit() throws Exception {
        Map<Integer, AltGuardPolicy.Action> actions = new HashMap<>();
        actions.put(2, AltGuardPolicy.Action.WARN);
        actions.put(3, AltGuardPolicy.Action.TITLE);
        AltGuardPolicy warnOnly = new AltGuardPolicy(true, 30, actions, null, 3, false, false);
        assertEquals(Integer.MAX_VALUE, warnOnly.getLimit());
        assertEquals(3, warnOnly.getEffectiveSharedIpThreshold());
        RegistrationSecurityStore store = store("nolimit.db");
        for (int i = 0; i < 8; i++) {
            assertAdmitted(join(store, "P" + i, "10.0.0.1", warnOnly));
        }
    }

    @Test
    void oldLinksLeaveTheHistory() throws Exception {
        RegistrationSecurityStore store = store("expiry.db");
        join(store, "A", "10.0.0.1", policy);
        join(store, "B", "10.0.0.1", policy);
        join(store, "C", "10.0.0.1", policy);
        join(store, "D", "10.0.0.2", policy);
        join(store, "A", "10.0.0.2", policy);
        assertRefused(join(store, "D", "10.0.0.2", policy), AltGuardPolicy.Reason.RANK_OVER_LIMIT);
        clock.addAndGet(31L * 86_400_000L);
        // Nobody used the addresses inside the window: the histories are no longer linked.
        assertAdmitted(join(store, "D", "10.0.0.2", policy));
        assertAdmitted(join(store, "C", "10.0.0.1", policy));
    }

    @Test
    void upgradeFrom131TrustsEveryAdmittedAccount() throws Exception {
        DataSource source = dataSource("upgrade131.db");
        RegistrationSecurityStore first = initializedStore(source);
        first.setClock(clock::get);
        for (String name : new String[]{"A", "B", "C", "D", "E"}) {
            assertTrue(first.recordExemptAccount(uuid(), name, "10.0.0.1"));
            clock.addAndGet(1000);
        }
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM test_registration_meta_v2 WHERE meta_key = 'alt_guard_trusted_seeded'");
            statement.execute("DROP TABLE test_alt_guard_trusted_v1");
        }
        RegistrationSecurityStore upgraded = initializedStore(source);
        upgraded.setClock(clock::get);
        assertEquals(AltGuardPolicy.Reason.TRUSTED, admit(upgraded, "E", policy).getReason());
        assertEquals(AltGuardPolicy.Action.DENY, admit(upgraded, "F", policy).getAction());
        // Admitted after the upgrade: held to the limit.
        assertTrue(upgraded.recordExemptAccount(uuid(), "G", "10.0.0.2"));
        assertFalse(upgraded.evaluateAltNetwork("10.0.0.2", "G", policy).isTrusted());
    }

    @Test
    void carrierNatDoesNotJoinStrangers() throws Exception {
        RegistrationSecurityStore store = store("cgnat.db");
        // Eight players seen on one carrier NAT address before the upgrade (trusted): the address is shared.
        for (int i = 0; i < 8; i++) {
            record(store, "T" + i, "10.8.0." + i);
            record(store, "T" + i, "100.64.0.1");
        }
        AltGuardPolicy.View view = store.evaluateAltNetwork("100.64.0.1", "Newcomer", policy);
        assertTrue(view.isSharedIp());
        assertEquals(0, view.getKnownCount());
        assertAdmitted(join(store, "Newcomer", "100.64.0.1", policy));
        // Each player's own history stays their own.
        assertEquals(1, store.evaluateAltNetwork("10.8.0.3", "T3", policy).getRank());
        // On a fresh carrier address, the fourth stranger cannot be told from a fourth account: refused, and the
        // refusal writes nothing, so refused attempts can never turn an address into a shared one.
        for (int i = 0; i < 8; i++) {
            assertAdmitted(join(store, "M" + i, "10.9.0." + i, policy));
        }
        for (int i = 0; i < 3; i++) {
            assertAdmitted(join(store, "M" + i, "100.64.0.2", policy));
        }
        for (int round = 0; round < 3; round++) {
            for (int i = 3; i < 8; i++) {
                assertRefused(join(store, "M" + i, "100.64.0.2", policy), AltGuardPolicy.Reason.MERGE_OVER_LIMIT);
            }
        }
        assertFalse(store.evaluateAltNetwork("100.64.0.2", "X", policy).isSharedIp());
        // Staff can let a refused innocent in for good.
        assertEquals(Boolean.TRUE, store.allowAccount("M5"));
        assertEquals(AltGuardPolicy.Reason.TRUSTED, join(store, "M5", "100.64.0.2", policy).getReason());
        assertAdmitted(join(store, "M5", "10.9.0.5", policy));
    }

    @Test
    void historyIsFollowedForThreeAddressHops() throws Exception {
        Map<Integer, AltGuardPolicy.Action> actions = new HashMap<>();
        actions.put(2, AltGuardPolicy.Action.WARN);
        actions.put(10, AltGuardPolicy.Action.DENY);
        AltGuardPolicy wide = new AltGuardPolicy(true, 30, actions, null, 0, false, false);
        RegistrationSecurityStore store = store("hops.db");
        // A chain A(.1) B(.1 .2) C(.2 .3) D(.3 .4) E(.4 .5): each account shares one address with the next.
        String[][] chain = {{"A", "1"}, {"B", "1"}, {"B", "2"}, {"C", "2"}, {"C", "3"}, {"D", "3"}, {"D", "4"},
                {"E", "4"}, {"E", "5"}};
        for (String[] step : chain) {
            assertAdmitted(join(store, step[0], "10.0.0." + step[1], wide));
        }
        // A new account on .5 reaches E (hop 1), D (hop 2) and C (hop 3), not B or A.
        AltGuardPolicy.View far = store.evaluateAltNetwork("10.0.0.5", "F", wide);
        assertEquals(3, far.getKnownCount());
        assertFalse(far.isTruncated());
        // E starts from both of its addresses (.4 and .5 are hop 1), so it reaches D, C and B.
        assertEquals(3, store.evaluateAltNetwork("10.0.0.5", "E", wide).getKnownCount());
    }

    @Test
    void forgetRemovesTrust() throws Exception {
        RegistrationSecurityStore store = store("forget.db");
        join(store, "A", "10.0.0.1", policy);
        join(store, "B", "10.0.0.1", policy);
        join(store, "C", "10.0.0.1", policy);
        assertEquals(Boolean.TRUE, store.allowAccount("D"));
        assertEquals(Boolean.TRUE, store.forgetAccount("D"));
        assertRefused(join(store, "D", "10.0.0.1", policy), AltGuardPolicy.Reason.NEW_ACCOUNT_OVER_LIMIT);
        // Forgetting one of the three frees its place.
        assertEquals(Boolean.TRUE, store.forgetAccount("C"));
        assertAdmitted(join(store, "D", "10.0.0.1", policy));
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
