package net.leaderos.auth.velocity.database;

import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import net.leaderos.auth.shared.security.RegistrationDecision;
import net.leaderos.auth.shared.security.BedrockLinkStore;
import net.leaderos.auth.shared.security.RegistrationSecurityStore;
import net.leaderos.auth.shared.security.AltGuardPolicy;
import net.leaderos.auth.shared.security.AuthBanStore;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public abstract class Database {
    protected final Logger logger;
    protected HikariDataSource dataSource;
    protected String prefix;
    protected boolean debug;
    protected RegistrationSecurityStore registrationSecurityStore;
    protected AuthBanStore authBanStore;
    protected BedrockLinkStore bedrockLinkStore;
    protected int ipv6PrefixLength = 64;

    protected String initPlayer;
    protected String initIp;
    protected String initRegistration;

    protected String addPlayerEntry = "INSERT INTO {prefix}playertable (uuid, name) VALUES (?, ?);";
    protected String updatePlayerEntry = "UPDATE {prefix}playertable SET name = ? WHERE uuid = ?;";
    protected String checkPlayerEntry = "SELECT id FROM {prefix}playertable WHERE uuid = ?;";

    protected String addIpEntry;
    protected String updateIpEntry;
    protected String checkIpEntry = "SELECT EXISTS (SELECT 1 FROM {prefix}iptable INNER JOIN {prefix}playertable ON {prefix}iptable.playerid = {prefix}playertable.id WHERE ipaddr = ? AND uuid = ?);";

    protected String getAlts = "SELECT DISTINCT name FROM {prefix}iptable INNER JOIN {prefix}playertable ON {prefix}iptable.playerid = {prefix}playertable.id WHERE ipaddr IN (SELECT ipaddr FROM {prefix}iptable INNER JOIN {prefix}playertable ON {prefix}iptable.playerid = {prefix}playertable.id WHERE uuid = ?) AND uuid <> ? ORDER BY lower(name);";

    protected String incrementReg;
    protected String checkReg = "SELECT count FROM {prefix}registrationtable WHERE ipaddr = ?;";

    public Database(Logger logger, boolean debug, String prefix) {
        this.logger = logger;
        this.debug = debug;
        this.prefix = prefix;
    }

    public abstract boolean initialize();

    public void setIpv6PrefixLength(int ipv6PrefixLength) {
        this.ipv6PrefixLength = ipv6PrefixLength;
    }

    protected boolean initializeRegistrationSecurity(RegistrationSecurityStore.Dialect dialect) {
        try {
            registrationSecurityStore = new RegistrationSecurityStore(dataSource, prefix, dialect, ipv6PrefixLength,
                    (message, throwable) -> {
                        logger.error(message);
                        if (throwable != null && debug) {
                            logger.error(message, throwable);
                        }
                    });
            if (!registrationSecurityStore.initialize()) {
                return false;
            }
            AuthBanStore store = new AuthBanStore(dataSource, prefix, dialect, (message, throwable) -> {
                logger.error(message);
                if (throwable != null && debug) {
                    logger.error(message, throwable);
                }
            });
            authBanStore = store.initialize() ? store : null;
            initializeBedrockLinks(dialect);
            return true;
        } catch (RuntimeException exception) {
            logger.error("Invalid registration security database configuration: " + exception.getMessage());
            return false;
        }
    }

    private void initializeBedrockLinks(RegistrationSecurityStore.Dialect dialect) {
        BedrockLinkStore store = new BedrockLinkStore(dataSource, prefix, dialect,
                (message, throwable) -> logger.error(message
                        + (throwable != null ? ": " + throwable.getMessage() : "")));
        // Without the table Bedrock trust stays off; logins keep working with passwords.
        bedrockLinkStore = store.initialize() ? store : null;
    }

    /**
     * @return the Bedrock (XUID) link store, or null when it could not be initialized
     */
    public BedrockLinkStore getBedrockLinkStore() {
        return bedrockLinkStore;
    }

    public RegistrationDecision reserveRegistration(String ip, String playerName, int maximumAccounts,
            int reservationTimeoutSeconds) {
        if (registrationSecurityStore == null) {
            return RegistrationDecision.denied(RegistrationDecision.Status.SECURITY_ERROR, 0,
                    java.util.Collections.emptyList());
        }
        return registrationSecurityStore.reserve(ip, playerName, maximumAccounts, reservationTimeoutSeconds);
    }

    public boolean commitRegistration(String token, String uuid, String playerName, String ip) {
        return registrationSecurityStore != null
                && registrationSecurityStore.commit(token, uuid, playerName, ip);
    }

    public void releaseRegistration(String token) {
        if (registrationSecurityStore != null) {
            registrationSecurityStore.release(token);
        }
    }

    public boolean recordAuthenticatedAccount(String uuid, String playerName, String ip) {
        return registrationSecurityStore != null
                && registrationSecurityStore.recordAuthenticatedAccount(uuid, playerName, ip);
    }

    public boolean recordExemptAccount(String uuid, String playerName, String ip) {
        return registrationSecurityStore != null
                && registrationSecurityStore.recordExemptAccount(uuid, playerName, ip);
    }

    public AltGuardPolicy.View evaluateAltNetwork(String ip, String name, AltGuardPolicy policy) {
        return registrationSecurityStore == null ? null : registrationSecurityStore.evaluateAltNetwork(ip, name, policy);
    }

    public boolean recordRegisteredAccount(String uuid, String playerName, String ip) {
        return registrationSecurityStore != null
                && registrationSecurityStore.recordRegisteredAccount(uuid, playerName, ip);
    }

    public AltGuardPolicy.View inspectAltAccount(String name, AltGuardPolicy policy) {
        return registrationSecurityStore == null ? null : registrationSecurityStore.inspectAccount(name, policy);
    }

    /** @return true on success, null database error or store unavailable */
    public Boolean allowAltAccount(String name) {
        return registrationSecurityStore == null ? null : registrationSecurityStore.allowAccount(name);
    }

    /** Console maintenance: clears the whole alt guard history. @return deleted rows, or -1 on error or no store */
    public long purgeAltGuardHistory() {
        return registrationSecurityStore == null ? -1 : registrationSecurityStore.purgeAltGuardHistory();
    }

    /** @return true removed, false unknown account, null database error or store unavailable */
    public Boolean forgetAltAccount(String name) {
        return registrationSecurityStore == null ? null : registrationSecurityStore.forgetAccount(name);
    }

    public AltGuardPolicy.Admission admitAuthenticated(String uuid, String name, String ip, AltGuardPolicy policy) {
        return registrationSecurityStore == null ? AltGuardPolicy.Admission.error()
                : registrationSecurityStore.admitAuthenticated(uuid, name, ip, policy);
    }

    public AuthBanStore.Ban findActiveBan(String name) {
        return authBanStore == null ? null : authBanStore.findActive(name);
    }

    public boolean ban(String name, String reason, long millis) {
        return authBanStore != null && authBanStore.ban(name, reason, millis);
    }

    public boolean unban(String name) {
        return authBanStore != null && authBanStore.unban(name);
    }

    public List<String> getSecurityNetworkAccountNames(String ip, String excludedPlayerName) {
        return registrationSecurityStore == null
                ? new ArrayList<>()
                : registrationSecurityStore.getNetworkAccountNames(ip, excludedPlayerName);
    }

    public abstract boolean hasAccountLimitReached(String ip, int max);

    public abstract int purge(int expirationTime);

    public abstract List<String> getAltsByName(String playerName);

    public abstract int deletePlayerAlts(String playerName);

    protected String replacePrefix(String statement) {
        return statement.replace("{prefix}", prefix);
    }

    public void closeDataSource() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }

    protected Connection getConnection() {
        try {
            return dataSource.getConnection();
        } catch (SQLException e) {
            logger.warn("Error getting database connection: " + e.getMessage());
        }
        return null;
    }

    protected boolean executeStatement(String statement) {
        Connection connection = getConnection();
        if (connection == null) {
            return false;
        }
        try (Connection conn = connection;
                PreparedStatement stmt = conn.prepareStatement(statement)) {
            if (debug)
                logger.info("Executing statement: " + statement);
            stmt.execute();
            return true;
        } catch (SQLException e) {
            logger.warn("Database error executing statement: " + statement + ": " + e.getMessage());
        }
        return false;
    }

    public void addOrUpdatePlayer(String uuid, String name) {
        try (Connection conn = getConnection()) {
            if (conn == null)
                return;
            boolean exists = false;
            try (PreparedStatement stmt = conn.prepareStatement(replacePrefix(checkPlayerEntry))) {
                stmt.setString(1, uuid);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next())
                        exists = true;
                }
            }
            if (!exists) {
                try (PreparedStatement stmt = conn.prepareStatement(replacePrefix(addPlayerEntry))) {
                    stmt.setString(1, uuid);
                    stmt.setString(2, name);
                    stmt.executeUpdate();
                }
            } else {
                try (PreparedStatement stmt = conn.prepareStatement(replacePrefix(updatePlayerEntry))) {
                    stmt.setString(1, name);
                    stmt.setString(2, uuid);
                    stmt.executeUpdate();
                }
            }
        } catch (SQLException e) {
            logger.warn("Error adding/updating player: " + e.getMessage());
        }
    }

    public void addOrUpdateIp(String ip, String uuid) {
        try (Connection conn = getConnection()) {
            if (conn == null)
                return;
            boolean exists = false;
            try (PreparedStatement stmt = conn.prepareStatement(replacePrefix(checkIpEntry))) {
                stmt.setString(1, ip);
                stmt.setString(2, uuid);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next())
                        exists = rs.getBoolean(1);
                }
            }
            if (!exists) {
                try (PreparedStatement stmt = conn.prepareStatement(replacePrefix(addIpEntry))) {
                    stmt.setString(1, ip);
                    stmt.setString(2, uuid);
                    stmt.executeUpdate();
                }
            } else {
                try (PreparedStatement stmt = conn.prepareStatement(replacePrefix(updateIpEntry))) {
                    stmt.setString(1, ip);
                    stmt.setString(2, uuid);
                    stmt.executeUpdate();
                }
            }
        } catch (SQLException e) {
            logger.warn("Error adding/updating ip: " + e.getMessage());
        }
    }

    public List<String> getAltNames(String uuid) {
        List<String> alts = new ArrayList<>();
        try (Connection conn = getConnection()) {
            if (conn == null)
                return alts;
            try (PreparedStatement stmt = conn.prepareStatement(replacePrefix(getAlts))) {
                stmt.setString(1, uuid);
                stmt.setString(2, uuid);
                try (ResultSet rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        alts.add(rs.getString("name"));
                    }
                }
            }
        } catch (SQLException e) {
            logger.warn("Error retrieving alts: " + e.getMessage());
        }
        return alts;
    }

    public void incrementRegistration(String ip) {
        try (Connection conn = getConnection()) {
            if (conn == null)
                return;
            try (PreparedStatement stmt = conn.prepareStatement(replacePrefix(incrementReg))) {
                stmt.setString(1, ip);
                stmt.executeUpdate();
            }
        } catch (SQLException e) {
            logger.warn("Error incrementing registration: " + e.getMessage());
        }
    }

    public boolean hasReachedRegistrationLimit(String ip, int max) {
        try (Connection conn = getConnection()) {
            if (conn == null)
                return false;
            try (PreparedStatement stmt = conn.prepareStatement(replacePrefix(checkReg))) {
                stmt.setString(1, ip);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next()) {
                        return rs.getInt("count") >= max;
                    }
                }
            }
        } catch (SQLException e) {
            logger.warn("Error checking registration limit: " + e.getMessage());
        }
        return false;
    }
}
