package net.leaderos.auth.shared.security;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Binds accounts to the Xbox identity (XUID) of a Bedrock player and keeps an AuthMe-style session
 * for that binding.
 *
 * <p>A binding is created only after the player proved the account password (and TFA when the
 * panel asked for it) while connected through Floodgate. Later logins of a verified Floodgate
 * player with that XUID may skip the password while the session is alive:</p>
 * <ul>
 *     <li><b>Idle limit</b> - every Xbox login and every logout extends the session; after
 *     {@link Policy#getIdleMillis()} without any login the password is required again.</li>
 *     <li><b>Absolute limit</b> - the password is required at least every
 *     {@link Policy#getMaxAgeMillis()} even for active players, so they keep their password and
 *     their website account in use.</li>
 * </ul>
 * <p>The decision never relies on the name prefix. An account keeps its first binding: another XUID
 * that logs in with the password does not take it over (that would let a leaked password plant a
 * permanent passwordless login). Checking and extending a session is one conditional UPDATE, so
 * concurrent logins, logouts and unlinks cannot race.</p>
 */
public final class BedrockLinkStore {

    /** Bindings without any login or password verification for this long are deleted by {@link #purge}. */
    public static final long RETENTION_MILLIS = TimeUnit.DAYS.toMillis(365);
    /** Tolerated clock difference between servers that share the table. */
    private static final long CLOCK_SKEW_MILLIS = 60_000L;

    public enum BindResult {
        BOUND,
        REFRESHED,
        CONFLICT,
        ERROR
    }

    public enum TrustResult {
        /** The session is alive; it was extended. */
        TRUSTED,
        /** The account has no binding. */
        NOT_BOUND,
        /** The account is bound to another Xbox account. */
        OTHER_XUID,
        /** No login for longer than the idle limit. */
        EXPIRED_IDLE,
        /** The last password login is older than the absolute limit. */
        EXPIRED_AGE,
        /** Invalid input or the database could not be used; never trusted. */
        ERROR;

        public boolean isExpired() {
            return this == EXPIRED_IDLE || this == EXPIRED_AGE;
        }
    }

    /** Session limits. */
    public static final class Policy {
        private final long idleMillis;
        private final long maxAgeMillis;

        private Policy(long idleMillis, long maxAgeMillis) {
            this.idleMillis = idleMillis;
            this.maxAgeMillis = maxAgeMillis;
        }

        /**
         * @param idleDays   days without any login after which the password is required (1-365)
         * @param maxAgeDays days after the last password login after which it is required (1-365)
         */
        public static Policy ofDays(int idleDays, int maxAgeDays) {
            return new Policy(TimeUnit.DAYS.toMillis(clampDays(idleDays)), TimeUnit.DAYS.toMillis(clampDays(maxAgeDays)));
        }

        public static Policy ofMillis(long idleMillis, long maxAgeMillis) {
            if (idleMillis <= 0 || maxAgeMillis <= 0) {
                throw new IllegalArgumentException("limits must be positive");
            }
            return new Policy(idleMillis, maxAgeMillis);
        }

        public static int clampDays(int days) {
            return Math.max(1, Math.min(365, days));
        }

        public long getIdleMillis() {
            return idleMillis;
        }

        public long getMaxAgeMillis() {
            return maxAgeMillis;
        }
    }

    /** A stored binding. */
    public static final class Link {
        private final String xuid;
        private final long boundAt;
        private final long verifiedAt;
        private final long lastSeenAt;

        public Link(String xuid, long boundAt, long verifiedAt, long lastSeenAt) {
            this.xuid = xuid;
            this.boundAt = boundAt;
            this.verifiedAt = verifiedAt;
            this.lastSeenAt = lastSeenAt;
        }

        public String getXuid() {
            return xuid;
        }

        public long getBoundAt() {
            return boundAt;
        }

        /** Last password-verified login. */
        public long getVerifiedAt() {
            return verifiedAt;
        }

        /** Last login or logout of the bound player. */
        public long getLastSeenAt() {
            return lastSeenAt;
        }

        /**
         * Pure evaluation of this binding for a connecting Floodgate player (does not extend anything).
         */
        public TrustResult evaluate(String xuid, Policy policy, long now) {
            if (!isValidXuid(xuid) || policy == null) {
                return TrustResult.ERROR;
            }
            if (!this.xuid.equals(xuid)) {
                return TrustResult.OTHER_XUID;
            }
            // A timestamp from the future (clock moved back, tampered row) never counts as fresh.
            if (verifiedAt > now + CLOCK_SKEW_MILLIS || now - verifiedAt > policy.maxAgeMillis) {
                return TrustResult.EXPIRED_AGE;
            }
            if (lastSeenAt > now + CLOCK_SKEW_MILLIS || now - lastSeenAt > policy.idleMillis) {
                return TrustResult.EXPIRED_IDLE;
            }
            return TrustResult.TRUSTED;
        }
    }

    private final DataSource dataSource;
    private final String table;
    private final String legacyTable;
    private final RegistrationSecurityStore.Dialect dialect;
    private final RegistrationSecurityStore.ErrorSink errorSink;

    public BedrockLinkStore(DataSource dataSource, String prefix, RegistrationSecurityStore.Dialect dialect,
            RegistrationSecurityStore.ErrorSink errorSink) {
        if (dataSource == null) {
            throw new IllegalArgumentException("Data source cannot be null");
        }
        if (prefix == null || !prefix.matches("[A-Za-z0-9_]{1,32}")) {
            throw new IllegalArgumentException("Database prefix must match [A-Za-z0-9_]{1,32}");
        }
        this.dataSource = dataSource;
        this.table = prefix + "bedrock_links_v2";
        this.legacyTable = prefix + "bedrock_links_v1";
        this.dialect = dialect;
        this.errorSink = errorSink;
    }

    /**
     * Creates the table and moves bindings of 1.1.x (without sessions) into it once.
     */
    public boolean initialize() {
        String create = "CREATE TABLE IF NOT EXISTS " + table + " ("
                + "account_key VARCHAR(64) PRIMARY KEY NOT NULL, xuid VARCHAR(20) NOT NULL, "
                + "bound_at BIGINT NOT NULL, verified_at BIGINT NOT NULL, last_seen_at BIGINT NOT NULL)"
                + (dialect == RegistrationSecurityStore.Dialect.MYSQL
                        ? " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4" : "");
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(create);
            migrateLegacy(connection);
            return true;
        } catch (SQLException exception) {
            report("Could not initialize the Bedrock link table", exception);
            return false;
        }
    }

    private void migrateLegacy(Connection connection) {
        try (Statement probe = connection.createStatement()) {
            probe.executeQuery("SELECT 1 FROM " + legacyTable + " WHERE 1 = 0").close();
        } catch (SQLException absent) {
            return;
        }
        String insert = (dialect == RegistrationSecurityStore.Dialect.MYSQL ? "INSERT IGNORE INTO " : "INSERT OR IGNORE INTO ")
                + table + " (account_key, xuid, bound_at, verified_at, last_seen_at) "
                + "SELECT account_key, xuid, bound_at, verified_at, verified_at FROM " + legacyTable;
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(insert);
            // Dropped so an unlink in the new table can never be undone by a later import.
            statement.execute("DROP TABLE " + legacyTable);
        } catch (SQLException exception) {
            report("Could not move the old Bedrock links; they stay in " + legacyTable, exception);
        }
    }

    /**
     * Binds an account to an XUID after a password-verified login, or refreshes it; both start a
     * fresh session.
     *
     * @param account player name
     * @param xuid    XUID reported by Floodgate
     * @param now     current time in milliseconds
     * @return what happened
     */
    public BindResult bind(String account, String xuid, long now) {
        String key;
        try {
            key = accountKey(account);
        } catch (IllegalArgumentException invalid) {
            return BindResult.ERROR;
        }
        if (!isValidXuid(xuid)) {
            return BindResult.ERROR;
        }
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO " + table
                    + " (account_key, xuid, bound_at, verified_at, last_seen_at) VALUES (?, ?, ?, ?, ?)")) {
                insert.setString(1, key);
                insert.setString(2, xuid);
                insert.setLong(3, now);
                insert.setLong(4, now);
                insert.setLong(5, now);
                insert.executeUpdate();
                return BindResult.BOUND;
            } catch (SQLException duplicate) {
                // The primary key decides races; the row exists now.
            }
            try (PreparedStatement update = connection.prepareStatement("UPDATE " + table
                    + " SET verified_at = ?, last_seen_at = ? WHERE account_key = ? AND xuid = ?")) {
                update.setLong(1, now);
                update.setLong(2, now);
                update.setString(3, key);
                update.setString(4, xuid);
                if (update.executeUpdate() == 1) {
                    return BindResult.REFRESHED;
                }
            }
            Link existing = find(connection, key);
            if (existing == null) {
                report("Could not store the Bedrock link of " + key, null);
                return BindResult.ERROR;
            }
            return BindResult.CONFLICT;
        } catch (SQLException exception) {
            report("Could not store the Bedrock link", exception);
            return BindResult.ERROR;
        }
    }

    /**
     * Decides whether a connecting Floodgate player may skip the password and, if so, extends its
     * session - atomically, in one conditional UPDATE.
     *
     * @param account player name
     * @param xuid    XUID reported by Floodgate for the connecting player
     * @param policy  session limits
     * @param now     current time in milliseconds
     * @return {@link TrustResult#TRUSTED} only when the session was alive and has been extended
     */
    public TrustResult trust(String account, String xuid, Policy policy, long now) {
        String key;
        try {
            key = accountKey(account);
        } catch (IllegalArgumentException invalid) {
            return TrustResult.ERROR;
        }
        if (!isValidXuid(xuid) || policy == null) {
            return TrustResult.ERROR;
        }
        try (Connection connection = dataSource.getConnection()) {
            if (extend(connection, key, xuid, policy, now) == 1) {
                return TrustResult.TRUSTED;
            }
            // Not extended: tell why, for the message the player gets.
            Link link = find(connection, key);
            if (link == null) {
                return TrustResult.NOT_BOUND;
            }
            TrustResult result = link.evaluate(xuid, policy, now);
            // Valid but not updated means the row changed in between; never trust on a retry path.
            return result == TrustResult.TRUSTED ? TrustResult.ERROR : result;
        } catch (SQLException exception) {
            report("Could not check the Bedrock session", exception);
            return TrustResult.ERROR;
        }
    }

    /**
     * Extends a live session when the bound player leaves, so the idle limit counts from the last
     * time the player was online. Expired sessions are not revived.
     *
     * @return true when the session was extended
     */
    public boolean touch(String account, String xuid, Policy policy, long now) {
        String key;
        try {
            key = accountKey(account);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        if (!isValidXuid(xuid) || policy == null) {
            return false;
        }
        try (Connection connection = dataSource.getConnection()) {
            return extend(connection, key, xuid, policy, now) == 1;
        } catch (SQLException exception) {
            report("Could not extend the Bedrock session", exception);
            return false;
        }
    }

    private int extend(Connection connection, String key, String xuid, Policy policy, long now) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement("UPDATE " + table
                + " SET last_seen_at = ? WHERE account_key = ? AND xuid = ?"
                + " AND verified_at >= ? AND verified_at <= ? AND last_seen_at >= ? AND last_seen_at <= ?")) {
            update.setLong(1, now);
            update.setString(2, key);
            update.setString(3, xuid);
            update.setLong(4, now - policy.maxAgeMillis);
            update.setLong(5, now + CLOCK_SKEW_MILLIS);
            update.setLong(6, now - policy.idleMillis);
            update.setLong(7, now + CLOCK_SKEW_MILLIS);
            return update.executeUpdate();
        }
    }

    /**
     * @param account player name
     * @return the binding of an account, or null when there is none or it could not be read
     */
    public Link find(String account) {
        String key;
        try {
            key = accountKey(account);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        try (Connection connection = dataSource.getConnection()) {
            return find(connection, key);
        } catch (SQLException exception) {
            report("Could not read the Bedrock link", exception);
            return null;
        }
    }

    /**
     * Removes the binding of an account.
     *
     * @return true when a binding was removed
     */
    public boolean unbind(String account) {
        String key;
        try {
            key = accountKey(account);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        try (Connection connection = dataSource.getConnection();
                PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM " + table + " WHERE account_key = ?")) {
            delete.setString(1, key);
            return delete.executeUpdate() > 0;
        } catch (SQLException exception) {
            report("Could not remove the Bedrock link", exception);
            return false;
        }
    }

    /**
     * Console maintenance: removes every binding, so every Bedrock player needs the password once more. A password
     * login afterwards binds the account again.
     *
     * @return number of removed bindings, or -1 on error
     */
    public int purgeAll() {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement delete = connection.prepareStatement("DELETE FROM " + table)) {
            int removed = delete.executeUpdate();
            // A 1.1.x table left behind by a failed move would bring the bindings back at the next start.
            try (Statement legacy = connection.createStatement()) {
                legacy.executeUpdate("DELETE FROM " + legacyTable);
            } catch (SQLException absent) {
                // Normal: the old table was moved and dropped.
            }
            return removed;
        } catch (SQLException exception) {
            report("Could not clear the Bedrock links", exception);
            return -1;
        }
    }

    /**
     * Deletes bindings that were neither used nor verified for {@link #RETENTION_MILLIS}.
     *
     * @return number of deleted bindings, or -1 on error
     */
    public int purge(long now) {
        long cutoff = now - RETENTION_MILLIS;
        try (Connection connection = dataSource.getConnection();
                PreparedStatement delete = connection.prepareStatement(
                        "DELETE FROM " + table + " WHERE last_seen_at < ? AND verified_at < ?")) {
            delete.setLong(1, cutoff);
            delete.setLong(2, cutoff);
            return delete.executeUpdate();
        } catch (SQLException exception) {
            report("Could not purge old Bedrock links", exception);
            return -1;
        }
    }

    public static boolean isValidXuid(String xuid) {
        if (xuid == null || xuid.isEmpty() || xuid.length() > 20) {
            return false;
        }
        for (int i = 0; i < xuid.length(); i++) {
            char c = xuid.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return !"0".equals(xuid);
    }

    static String accountKey(String account) {
        if (account == null) {
            throw new IllegalArgumentException("Account cannot be null");
        }
        String value = account.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.length() > 64) {
            throw new IllegalArgumentException("Invalid account");
        }
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                throw new IllegalArgumentException("Invalid account");
            }
        }
        return value;
    }

    private Link find(Connection connection, String key) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT xuid, bound_at, verified_at, last_seen_at FROM " + table + " WHERE account_key = ?")) {
            select.setString(1, key);
            try (ResultSet result = select.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                return new Link(result.getString(1), result.getLong(2), result.getLong(3), result.getLong(4));
            }
        }
    }

    private void report(String message, Throwable throwable) {
        if (errorSink != null) {
            errorSink.error(message, throwable);
        }
    }
}
