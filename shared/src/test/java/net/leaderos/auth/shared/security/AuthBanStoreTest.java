package net.leaderos.auth.shared.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class AuthBanStoreTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void permanentBanNormalizesNameAndSanitizesReason() throws Exception {
        DataSource source = dataSource("permanent.db");
        AuthBanStore store = new AuthBanStore(source, "test_", RegistrationSecurityStore.Dialect.SQLITE, null);
        assertTrue(store.initialize());
        assertTrue(store.ban("Steve", "bad\nreason", 0));
        AuthBanStore.Ban ban = store.findActive("steve");
        assertNotNull(ban);
        assertTrue(ban.isPermanent());
        assertEquals("badreason", ban.getReason());
        assertTrue(store.unban("STEVE"));
        assertFalse(store.unban("steve"));
    }

    @Test
    void expiredBanIsRemoved() throws Exception {
        DataSource source = dataSource("expiry.db");
        AuthBanStore store = new AuthBanStore(source, "test_", RegistrationSecurityStore.Dialect.SQLITE, null);
        AtomicLong clock = new AtomicLong(1_000_000_000_000L);
        store.setClock(clock::get);
        assertTrue(store.initialize());
        assertTrue(store.ban("Steve", "reason", 60_000));
        assertNotNull(store.findActive("Steve"));
        clock.addAndGet(60_001);
        assertNull(store.findActive("Steve"));
        try (Connection connection = source.getConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM test_auth_bans_v1")) {
            assertTrue(result.next());
            assertEquals(0, result.getInt(1));
        }
    }

    @Test
    void invalidPrefixIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new AuthBanStore(dataSource("invalid.db"),
                "bad-prefix", RegistrationSecurityStore.Dialect.SQLITE, null));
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
