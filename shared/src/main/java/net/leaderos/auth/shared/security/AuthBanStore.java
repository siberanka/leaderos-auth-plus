package net.leaderos.auth.shared.security;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.LongSupplier;

public final class AuthBanStore {
    private final DataSource dataSource;
    private final String prefix;
    private final RegistrationSecurityStore.Dialect dialect;
    private final RegistrationSecurityStore.ErrorSink errorSink;
    private LongSupplier clock = System::currentTimeMillis;

    public AuthBanStore(DataSource dataSource, String prefix, RegistrationSecurityStore.Dialect dialect,
            RegistrationSecurityStore.ErrorSink errorSink) {
        if (dataSource == null) { throw new IllegalArgumentException("Data source cannot be null"); }
        if (prefix == null || !prefix.matches("[A-Za-z0-9_]{1,32}")) {
            throw new IllegalArgumentException("Database prefix must match [A-Za-z0-9_]{1,32}");
        }
        this.dataSource = dataSource;
        this.prefix = prefix;
        this.dialect = dialect;
        this.errorSink = errorSink;
    }

    void setClock(LongSupplier clock) { this.clock = clock; }
    private String sql(String rawSql) { return rawSql.replace("{prefix}", prefix); }
    private void report(String message, Throwable error) {
        if (errorSink != null) { errorSink.error(message, error); }
    }

    public boolean initialize() {
        String query = "CREATE TABLE IF NOT EXISTS {prefix}auth_bans_v1 ("
                + "account_key VARCHAR(64) PRIMARY KEY NOT NULL, display_name VARCHAR(32) NOT NULL, "
                + "reason VARCHAR(255) NOT NULL, created_at BIGINT NOT NULL, expires_at BIGINT NOT NULL)"
                + (dialect == RegistrationSecurityStore.Dialect.MYSQL ? " ENGINE=InnoDB" : "");
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql(query));
            return true;
        } catch (SQLException | RuntimeException exception) {
            report("Could not initialize authentication ban schema", exception);
            return false;
        }
    }

    public boolean ban(String playerName, String reason, long durationMillis) {
        try {
            String account = RegistrationSecurityStore.normalizeAccount(playerName);
            String displayName = playerName.trim();
            if (displayName.length() > 32) { displayName = displayName.substring(0, 32); }
            long time = clock.getAsLong();
            long expires = durationMillis <= 0 ? 0
                    : time > Long.MAX_VALUE - durationMillis ? Long.MAX_VALUE : time + durationMillis;
            String query = dialect == RegistrationSecurityStore.Dialect.SQLITE
                    ? "INSERT INTO {prefix}auth_bans_v1 (account_key, display_name, reason, created_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?) ON CONFLICT(account_key) DO UPDATE SET "
                            + "display_name = excluded.display_name, reason = excluded.reason, "
                            + "created_at = excluded.created_at, expires_at = excluded.expires_at"
                    : "INSERT INTO {prefix}auth_bans_v1 (account_key, display_name, reason, created_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?) ON DUPLICATE KEY UPDATE display_name = VALUES(display_name), "
                            + "reason = VALUES(reason), created_at = VALUES(created_at), expires_at = VALUES(expires_at)";
            try (Connection connection = dataSource.getConnection();
                    PreparedStatement statement = connection.prepareStatement(sql(query))) {
                statement.setString(1, account);
                statement.setString(2, displayName);
                statement.setString(3, AltGuardPolicy.sanitizeReason(reason));
                statement.setLong(4, time);
                statement.setLong(5, expires);
                statement.executeUpdate();
                return true;
            }
        } catch (SQLException | RuntimeException exception) {
            report("Could not store authentication ban", exception);
            return false;
        }
    }

    public Ban findActive(String playerName) {
        try {
            String account = RegistrationSecurityStore.normalizeAccount(playerName);
            long time = clock.getAsLong();
            try (Connection connection = dataSource.getConnection()) {
                try (PreparedStatement statement = connection.prepareStatement(sql(
                        "SELECT reason, created_at, expires_at FROM {prefix}auth_bans_v1 WHERE account_key = ?"))) {
                    statement.setString(1, account);
                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) { return null; }
                        long expires = result.getLong(3);
                        if (expires == 0 || expires > time) {
                            return new Ban(result.getString(1), result.getLong(2), expires);
                        }
                    }
                }
                try (PreparedStatement statement = connection.prepareStatement(sql(
                        "DELETE FROM {prefix}auth_bans_v1 WHERE account_key = ? AND expires_at <> 0 "
                                + "AND expires_at <= ?"))) {
                    statement.setString(1, account);
                    statement.setLong(2, time);
                    statement.executeUpdate();
                }
            }
        } catch (SQLException | RuntimeException exception) {
            report("Could not find authentication ban", exception);
        }
        return null;
    }

    public boolean unban(String playerName) {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(sql(
                        "DELETE FROM {prefix}auth_bans_v1 WHERE account_key = ?"))) {
            statement.setString(1, RegistrationSecurityStore.normalizeAccount(playerName));
            return statement.executeUpdate() > 0;
        } catch (SQLException | RuntimeException exception) {
            report("Could not remove authentication ban", exception);
            return false;
        }
    }

    public static final class Ban {
        private final String reason;
        private final long createdAt;
        private final long expiresAt;
        private Ban(String reason, long createdAt, long expiresAt) {
            this.reason = reason; this.createdAt = createdAt; this.expiresAt = expiresAt;
        }
        public String getReason() { return reason; }
        public long getCreatedAt() { return createdAt; }
        public long getExpiresAt() { return expiresAt; }
        public boolean isPermanent() { return expiresAt == 0; }
    }
}
