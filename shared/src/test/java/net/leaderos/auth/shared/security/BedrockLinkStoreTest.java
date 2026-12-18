package net.leaderos.auth.shared.security;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BedrockLinkStoreTest {

    private static final long DAY = TimeUnit.DAYS.toMillis(1);
    private static final String XUID = "2535428504466012";
    private static final String OTHER = "2535428504466013";
    /** 7 days without login, password at least every 30 days. */
    private static final BedrockLinkStore.Policy POLICY = BedrockLinkStore.Policy.ofDays(7, 30);

    @TempDir
    Path directory;

    @Test
    void bindsOnceAndTrustsOnlyTheSameXuid() {
        BedrockLinkStore store = sqlite("links.db");
        assertEquals(BedrockLinkStore.BindResult.BOUND, store.bind(".Steve", XUID, 0));

        assertEquals(BedrockLinkStore.TrustResult.TRUSTED, store.trust(".steve", XUID, POLICY, DAY));
        assertEquals(BedrockLinkStore.TrustResult.OTHER_XUID, store.trust(".steve", OTHER, POLICY, DAY));
        assertEquals(BedrockLinkStore.TrustResult.ERROR, store.trust(".steve", null, POLICY, DAY));
        assertEquals(BedrockLinkStore.TrustResult.NOT_BOUND, store.trust("nobody", XUID, POLICY, DAY));
    }

    @Test
    void anotherXuidCannotTakeOverABoundAccount() {
        BedrockLinkStore store = sqlite("conflict.db");
        assertEquals(BedrockLinkStore.BindResult.BOUND, store.bind("Victim", XUID, 0));
        assertEquals(BedrockLinkStore.BindResult.CONFLICT, store.bind("victim", OTHER, 10));
        assertEquals(XUID, store.find("VICTIM").getXuid());
    }

    @Test
    void sessionExpiresAfterTheIdleLimitAndLoginsExtendIt() {
        BedrockLinkStore store = sqlite("idle.db");
        store.bind("Alex", XUID, 0);
        // Logging in every 6 days keeps the session alive...
        assertEquals(BedrockLinkStore.TrustResult.TRUSTED, store.trust("Alex", XUID, POLICY, 6 * DAY));
        assertEquals(BedrockLinkStore.TrustResult.TRUSTED, store.trust("Alex", XUID, POLICY, 12 * DAY));
        assertEquals(12 * DAY, store.find("Alex").getLastSeenAt());
        // ...but 8 days without any login requires the password.
        assertEquals(BedrockLinkStore.TrustResult.EXPIRED_IDLE, store.trust("Alex", XUID, POLICY, 20 * DAY + 1));
        assertEquals(12 * DAY, store.find("Alex").getLastSeenAt(), "an expired session is not extended");
    }

    @Test
    void activePlayersStillNeedThePasswordAfterTheAbsoluteLimit() {
        BedrockLinkStore store = sqlite("age.db");
        store.bind("Alex", XUID, 0);
        for (long day = 5; day <= 30; day += 5) {
            assertEquals(BedrockLinkStore.TrustResult.TRUSTED, store.trust("Alex", XUID, POLICY, day * DAY));
        }
        assertEquals(BedrockLinkStore.TrustResult.EXPIRED_AGE, store.trust("Alex", XUID, POLICY, 30 * DAY + 1));
        // The password login starts a fresh session.
        assertEquals(BedrockLinkStore.BindResult.REFRESHED, store.bind("Alex", XUID, 31 * DAY));
        assertEquals(BedrockLinkStore.TrustResult.TRUSTED, store.trust("Alex", XUID, POLICY, 32 * DAY));
    }

    @Test
    void logoutExtendsOnlyLiveSessions() {
        BedrockLinkStore store = sqlite("touch.db");
        store.bind("Alex", XUID, 0);
        // Played for a long session that ended on day 6: the idle limit counts from the logout.
        assertTrue(store.touch("Alex", XUID, POLICY, 6 * DAY));
        assertEquals(BedrockLinkStore.TrustResult.TRUSTED, store.trust("Alex", XUID, POLICY, 13 * DAY - 1));
        // A logout cannot revive an expired session, and another XUID cannot extend it.
        assertFalse(store.touch("Alex", XUID, POLICY, 30 * DAY));
        assertFalse(store.touch("Alex", OTHER, POLICY, 14 * DAY));
        assertEquals(BedrockLinkStore.TrustResult.EXPIRED_IDLE, store.trust("Alex", XUID, POLICY, 30 * DAY));
    }

    @Test
    void timestampsFromTheFutureAreNeverTrusted() {
        BedrockLinkStore.Link future = new BedrockLinkStore.Link(XUID, 0, 100 * DAY, 100 * DAY);
        assertEquals(BedrockLinkStore.TrustResult.EXPIRED_AGE, future.evaluate(XUID, POLICY, DAY));
        BedrockLinkStore.Link seenInFuture = new BedrockLinkStore.Link(XUID, 0, DAY, 100 * DAY);
        assertEquals(BedrockLinkStore.TrustResult.EXPIRED_IDLE, seenInFuture.evaluate(XUID, POLICY, DAY));

        BedrockLinkStore store = sqlite("future.db");
        store.bind("Alex", XUID, 100 * DAY);
        assertEquals(BedrockLinkStore.TrustResult.EXPIRED_AGE, store.trust("Alex", XUID, POLICY, DAY));
    }

    @Test
    void unbindRemovesTrust() {
        BedrockLinkStore store = sqlite("unbind.db");
        store.bind("Alex", XUID, 0);
        assertTrue(store.unbind("ALEX"));
        assertNull(store.find("Alex"));
        assertFalse(store.unbind("Alex"));
        assertEquals(BedrockLinkStore.TrustResult.NOT_BOUND, store.trust("Alex", XUID, POLICY, 1));
        assertEquals(BedrockLinkStore.BindResult.BOUND, store.bind("Alex", "1234", 1));
    }

    @Test
    void purgeAllRemovesEverySession() {
        for (BedrockLinkStore store : new BedrockLinkStore[]{sqlite("purge.db"), mysqlDialect("purge")}) {
            store.bind("Alex", XUID, 0);
            store.bind("Steve", OTHER, 0);
            assertEquals(2, store.purgeAll());
            assertNull(store.find("Alex"));
            assertEquals(BedrockLinkStore.TrustResult.NOT_BOUND, store.trust("Steve", OTHER, POLICY, 1));
            assertFalse(store.touch("Alex", XUID, POLICY, 1));
            assertEquals(0, store.purgeAll());
            // The next password login binds again, to any XUID.
            assertEquals(BedrockLinkStore.BindResult.BOUND, store.bind("Alex", OTHER, 2));
        }
    }

    @Test
    void invalidInputIsRejected() {
        BedrockLinkStore store = sqlite("invalid.db");
        assertEquals(BedrockLinkStore.BindResult.ERROR, store.bind("Alex", "not-a-xuid", 0));
        assertEquals(BedrockLinkStore.BindResult.ERROR, store.bind("Alex", "0", 0));
        assertEquals(BedrockLinkStore.BindResult.ERROR, store.bind("Alex", "123456789012345678901", 0));
        assertEquals(BedrockLinkStore.BindResult.ERROR, store.bind("", XUID, 0));
        assertEquals(BedrockLinkStore.BindResult.ERROR, store.bind("bad\u0000name", XUID, 0));
        assertEquals(BedrockLinkStore.TrustResult.ERROR, store.trust("Alex", "1' OR '1'='1", POLICY, 0));
        assertNull(store.find(null));
        assertEquals(1, BedrockLinkStore.Policy.clampDays(-5));
        assertEquals(365, BedrockLinkStore.Policy.clampDays(10_000));
    }

    @Test
    void concurrentBindsOfOneAccountKeepASingleXuid() throws Exception {
        BedrockLinkStore store = mysqlDialect("race");
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            List<Callable<BedrockLinkStore.BindResult>> tasks = new ArrayList<>();
            for (int i = 0; i < 32; i++) {
                final String xuid = String.valueOf(1000 + i);
                tasks.add(() -> store.bind("Shared", xuid, 0));
            }
            int bound = 0;
            for (Future<BedrockLinkStore.BindResult> future : executor.invokeAll(tasks)) {
                if (future.get() == BedrockLinkStore.BindResult.BOUND) {
                    bound++;
                }
            }
            assertEquals(1, bound);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentLoginsAndUnlinkNeverTrustAfterTheUnlink() throws Exception {
        BedrockLinkStore store = mysqlDialect("unlink_race");
        store.bind("Alex", XUID, 0);
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            List<Callable<BedrockLinkStore.TrustResult>> logins = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                logins.add(() -> store.trust("Alex", XUID, POLICY, DAY));
            }
            List<Future<BedrockLinkStore.TrustResult>> futures = new ArrayList<>();
            for (Callable<BedrockLinkStore.TrustResult> login : logins) {
                futures.add(executor.submit(login));
            }
            assertTrue(store.unbind("Alex"));
            for (Future<BedrockLinkStore.TrustResult> future : futures) {
                BedrockLinkStore.TrustResult result = future.get();
                assertTrue(result == BedrockLinkStore.TrustResult.TRUSTED
                        || result == BedrockLinkStore.TrustResult.NOT_BOUND, result.name());
            }
            assertEquals(BedrockLinkStore.TrustResult.NOT_BOUND, store.trust("Alex", XUID, POLICY, DAY));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void migratesBindingsFromTheFirstTableOnce() throws Exception {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + directory.resolve("migrate.db"));
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE test_bedrock_links_v1 (account_key VARCHAR(64) PRIMARY KEY NOT NULL, "
                    + "xuid VARCHAR(20) NOT NULL, bound_at BIGINT NOT NULL, verified_at BIGINT NOT NULL)");
            statement.execute("INSERT INTO test_bedrock_links_v1 VALUES ('alex', '" + XUID + "', 0, " + DAY + ")");
        }
        BedrockLinkStore store = initialized(source, RegistrationSecurityStore.Dialect.SQLITE);
        BedrockLinkStore.Link link = store.find("Alex");
        assertNotNull(link);
        assertEquals(DAY, link.getLastSeenAt(), "the old verification starts the session");
        assertTrue(store.unbind("Alex"));
        // Restart: the old table is gone, so the unlink stays.
        assertTrue(store.initialize());
        assertNull(store.find("Alex"));
    }

    @Test
    void purgeDeletesOnlyLongUnusedBindings() {
        BedrockLinkStore store = sqlite("purge.db");
        store.bind("Old", XUID, 0);
        store.bind("Recent", OTHER, 300 * DAY);
        assertEquals(1, store.purge(BedrockLinkStore.RETENTION_MILLIS + 1));
        assertNull(store.find("Old"));
        assertNotNull(store.find("Recent"));
    }

    @Test
    void unreachableDatabaseFailsClosed() throws SQLException {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:closed_links;MODE=MySQL;DB_CLOSE_DELAY=-1");
        BedrockLinkStore store = new BedrockLinkStore(source, "test_", RegistrationSecurityStore.Dialect.MYSQL,
                (message, error) -> { });
        // Table never created.
        assertNull(store.find("Alex"));
        assertEquals(BedrockLinkStore.BindResult.ERROR, store.bind("Alex", XUID, 0));
        assertEquals(BedrockLinkStore.TrustResult.ERROR, store.trust("Alex", XUID, POLICY, 0));
        assertFalse(store.touch("Alex", XUID, POLICY, 0));
    }

    private BedrockLinkStore sqlite(String file) {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + directory.resolve(file) + "?busy_timeout=30000");
        return initialized(source, RegistrationSecurityStore.Dialect.SQLITE);
    }

    private BedrockLinkStore mysqlDialect(String name) {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + name + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        return initialized(source, RegistrationSecurityStore.Dialect.MYSQL);
    }

    private static BedrockLinkStore initialized(DataSource source, RegistrationSecurityStore.Dialect dialect) {
        BedrockLinkStore store = new BedrockLinkStore(source, "test_", dialect, (message, error) -> { });
        assertTrue(store.initialize());
        return store;
    }
}
