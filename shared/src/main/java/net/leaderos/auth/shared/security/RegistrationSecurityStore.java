package net.leaderos.auth.shared.security;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashMap;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Durable and transactionally serialized registration limiter shared by all
 * platforms. Registration attempts are reserved before the remote API call,
 * closing the classic check-then-increment race.
 */
public final class RegistrationSecurityStore {

    public enum Dialect {
        SQLITE,
        MYSQL
    }

    public interface ErrorSink {
        void error(String message, Throwable throwable);
    }

    private static final int MAX_GRAPH_NODES = 100_000;
    private static final String MIGRATION_KEY = "legacy-import-v1";

    private final DataSource dataSource;
    private final String prefix;
    private final Dialect dialect;
    private final ErrorSink errorSink;
    private final int ipv6PrefixLength;
    private LongSupplier clock = System::currentTimeMillis;

    void setClock(LongSupplier clock) { this.clock = clock; }
    private long now() { return clock.getAsLong(); }

    public RegistrationSecurityStore(DataSource dataSource, String prefix, Dialect dialect,
            int ipv6PrefixLength, ErrorSink errorSink) {
        if (dataSource == null) {
            throw new IllegalArgumentException("Data source cannot be null");
        }
        if (prefix == null || !prefix.matches("[A-Za-z0-9_]{1,32}")) {
            throw new IllegalArgumentException("Database prefix must match [A-Za-z0-9_]{1,32}");
        }
        this.dataSource = dataSource;
        this.prefix = prefix;
        this.dialect = dialect;
        this.errorSink = errorSink;
        this.ipv6PrefixLength = IpAddressNormalizer.clampIpv6Prefix(ipv6PrefixLength);
    }

    public boolean initialize() {
        try (Connection connection = dataSource.getConnection()) {
            createSchema(connection);
            boolean migrated = migrateLegacyData(connection);
            // Seed only after a complete migration, so imported history is never left unadmitted.
            if (migrated) {
                seedAdmittedAccounts(connection);
            }
            return migrated;
        } catch (SQLException exception) {
            report("Could not initialize registration security schema", exception);
            return false;
        }
    }

    public RegistrationDecision reserve(String rawIp, String playerName, int maximumAccounts,
            int reservationTimeoutSeconds) {
        if (maximumAccounts < 1) {
            return RegistrationDecision.denied(RegistrationDecision.Status.SECURITY_ERROR, 0,
                    Collections.emptyList());
        }

        final String ip;
        final String accountKey;
        try {
            ip = IpAddressNormalizer.normalize(rawIp, ipv6PrefixLength);
            accountKey = normalizeAccount(playerName);
        } catch (IllegalArgumentException exception) {
            report("Rejected registration because its identity could not be normalized", exception);
            return RegistrationDecision.denied(RegistrationDecision.Status.SECURITY_ERROR, 0,
                    Collections.emptyList());
        }

        try (Connection connection = dataSource.getConnection()) {
            beginLockedTransaction(connection);
            try {
                long now = now();
                deleteExpiredReservations(connection, now);

                if (hasPendingReservation(connection, accountKey, now)) {
                    rollback(connection);
                    return RegistrationDecision.denied(RegistrationDecision.Status.ALREADY_PENDING, 0,
                            Collections.emptyList());
                }

                Network network = loadNetwork(connection, ip, accountKey, now);
                boolean alreadyKnown = network.registeredAccounts.contains(accountKey);
                int projectedCount = network.allAccounts.size() + (alreadyKnown ? 0 : 1);
                List<String> names = getDisplayNames(connection, network.registeredAccounts);
                if (projectedCount > maximumAccounts) {
                    rollback(connection);
                    return RegistrationDecision.denied(RegistrationDecision.Status.LIMIT_REACHED,
                            network.allAccounts.size(), names);
                }

                String token = UUID.randomUUID().toString();
                long timeoutMillis = Math.max(120, Math.min(3600, reservationTimeoutSeconds)) * 1000L;
                try (PreparedStatement statement = connection.prepareStatement(sql(
                        "INSERT INTO {prefix}registration_reservations_v2 "
                                + "(token, ipaddr, account_key, display_name, created_at, expires_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?)"))) {
                    statement.setString(1, token);
                    statement.setString(2, ip);
                    statement.setString(3, accountKey);
                    statement.setString(4, safeDisplayName(playerName));
                    statement.setLong(5, now);
                    statement.setLong(6, now + timeoutMillis);
                    statement.executeUpdate();
                }
                connection.commit();
                return RegistrationDecision.allowed(token, network.allAccounts.size(), names);
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException | RuntimeException exception) {
            report("Registration security reservation failed; registration was denied (fail-closed)", exception);
            return RegistrationDecision.denied(RegistrationDecision.Status.SECURITY_ERROR, 0,
                    Collections.emptyList());
        }
    }

    public boolean commit(String token, String uuid, String playerName, String rawIp) {
        if (token == null || token.isEmpty()) {
            report("Refused to commit a registration without a reservation token", null);
            return false;
        }
        try (Connection connection = dataSource.getConnection()) {
            beginLockedTransaction(connection);
            try {
                Reservation reservation = findReservation(connection, token);
                if (reservation == null) {
                    rollback(connection);
                    report("Registration reservation expired before it could be committed: " + token, null);
                    return false;
                }
                String suppliedAccount = normalizeAccount(playerName);
                String suppliedIp = IpAddressNormalizer.normalize(rawIp, ipv6PrefixLength);
                if (!reservation.accountKey.equals(suppliedAccount) || !reservation.ip.equals(suppliedIp)) {
                    rollback(connection);
                    report("Registration reservation identity mismatch", null);
                    return false;
                }

                upsertAccount(connection, reservation.accountKey, uuid, safeDisplayName(playerName),
                        now());
                upsertLink(connection, reservation.ip, reservation.accountKey, now());
                deleteReservation(connection, token);
                connection.commit();
                return true;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException | RuntimeException exception) {
            report("Could not commit registration security record", exception);
            return false;
        }
    }

    public void release(String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(sql(
                        "DELETE FROM {prefix}registration_reservations_v2 WHERE token = ?"))) {
            statement.setString(1, token);
            statement.executeUpdate();
        } catch (SQLException exception) {
            report("Could not release registration reservation " + token, exception);
        }
    }

    /**
     * Records an authenticated login while the alt guard is not enforcing (disabled): the account is admitted and
     * trusted, so turning the guard on later never refuses an account that already played.
     */
    public boolean recordAuthenticatedAccount(String uuid, String playerName, String rawIp) {
        return record(uuid, playerName, rawIp, true, true);
    }

    /** Records an authenticated login of an exempt account: admitted, but not trusted. */
    public boolean recordExemptAccount(String uuid, String playerName, String rawIp) {
        return record(uuid, playerName, rawIp, true, false);
    }

    /**
     * Records a fresh registration without admitting it: the account still has to pass alt guard admission
     * when it finishes authentication, so registering can never turn a new account into a known one.
     */
    public boolean recordRegisteredAccount(String uuid, String playerName, String rawIp) {
        return record(uuid, playerName, rawIp, false, false);
    }

    private boolean record(String uuid, String playerName, String rawIp, boolean admit, boolean trust) {
        try {
            String accountKey = normalizeAccount(playerName);
            String ip = IpAddressNormalizer.normalize(rawIp, ipv6PrefixLength);
            try (Connection connection = dataSource.getConnection()) {
                beginLockedTransaction(connection);
                try {
                    long now = now();
                    upsertAccount(connection, accountKey, uuid, safeDisplayName(playerName), now);
                    upsertLink(connection, ip, accountKey, now);
                    if (admit) {
                        markAdmitted(connection, accountKey, now);
                    }
                    if (trust) {
                        markTrusted(connection, accountKey, now);
                    }
                    connection.commit();
                    return true;
                } catch (SQLException | RuntimeException exception) {
                    rollback(connection);
                    throw exception;
                }
            }
        } catch (SQLException | RuntimeException exception) {
            report("Could not record authenticated account for registration security", exception);
            return false;
        }
    }

    public List<String> getNetworkAccountNames(String rawIp, String excludedPlayerName) {
        try (Connection connection = dataSource.getConnection()) {
            String ip = IpAddressNormalizer.normalize(rawIp, ipv6PrefixLength);
            String excluded = excludedPlayerName == null ? null : normalizeAccount(excludedPlayerName);
            Network network = loadNetwork(connection, ip, excluded, now());
            Set<String> accounts = new LinkedHashSet<>(network.registeredAccounts);
            if (excluded != null) {
                accounts.remove(excluded);
            }
            return getDisplayNames(connection, accounts);
        } catch (SQLException | RuntimeException exception) {
            report("Could not retrieve linked account network", exception);
            return Collections.emptyList();
        }
    }

    public AltGuardPolicy.View evaluateAltNetwork(String rawIp, String playerName, long cutoffMillis) {
        return evaluateAltNetwork(rawIp, playerName, cutoffMillis, 0);
    }

    public AltGuardPolicy.View evaluateAltNetwork(String rawIp, String playerName, AltGuardPolicy policy) {
        return evaluateAltNetwork(rawIp, playerName, policy.cutoffMillis(now()),
                policy.getEffectiveSharedIpThreshold());
    }

    public AltGuardPolicy.View evaluateAltNetwork(String rawIp, String playerName, long cutoffMillis,
            int sharedThreshold) {
        try (Connection connection = dataSource.getConnection()) {
            return computeView(connection, IpAddressNormalizer.normalize(rawIp, ipv6PrefixLength),
                    normalizeAccount(playerName), cutoffMillis, sharedThreshold);
        } catch (SQLException | RuntimeException exception) {
            report("Could not evaluate registration security network", exception);
            return null;
        }
    }

    public AltGuardPolicy.Admission admitAuthenticated(String uuid, String playerName, String rawIp,
            AltGuardPolicy policy) {
        try {
            String account = normalizeAccount(playerName);
            String ip = IpAddressNormalizer.normalize(rawIp, ipv6PrefixLength);
            if (!policy.isEnabled()) {
                return recordAuthenticatedAccount(uuid, playerName, rawIp)
                        ? AltGuardPolicy.Admission.decided(AltGuardPolicy.Action.NONE, null, true)
                        : AltGuardPolicy.Admission.error();
            }
            if (policy.isExempt(playerName)) {
                return recordExemptAccount(uuid, playerName, rawIp)
                        ? AltGuardPolicy.Admission.decided(AltGuardPolicy.Action.NONE, null, true)
                        : AltGuardPolicy.Admission.error();
            }
            try (Connection connection = dataSource.getConnection()) {
                try {
                    beginLockedTransaction(connection);
                    long time = now();
                    deleteExpiredReservations(connection, time);
                    AltGuardPolicy.View view = computeView(connection, ip, account, policy.cutoffMillis(time),
                            policy.getEffectiveSharedIpThreshold());
                    AltGuardPolicy.Verdict verdict = policy.judge(view);
                    if (!verdict.getAction().records() || !verdict.isRecord()) {
                        // Refused: nothing is written, so a refusal can never change anyone's rank, and refused
                        // attempts can never make an address count as shared.
                        rollback(connection);
                        return AltGuardPolicy.Admission.decided(verdict, view, false);
                    }
                    upsertAccount(connection, account, uuid, safeDisplayName(playerName), time);
                    upsertLink(connection, ip, account, time);
                    markAdmitted(connection, account, time);
                    try (PreparedStatement statement = connection.prepareStatement(sql(
                            "DELETE FROM {prefix}registration_reservations_v2 WHERE account_key = ?"))) {
                        statement.setString(1, account);
                        statement.executeUpdate();
                    }
                    connection.commit();
                    return AltGuardPolicy.Admission.decided(verdict, view, true);
                } catch (SQLException | RuntimeException exception) {
                    rollback(connection);
                    throw exception;
                }
            }
        } catch (SQLException | RuntimeException exception) {
            report("Could not admit authenticated account for registration security", exception);
            return AltGuardPolicy.Admission.error();
        }
    }

    private static final int MAX_NETWORK_ACCOUNTS = 256;
    private static final int MAX_NETWORK_ADDRESSES = 512;
    /** Address hops followed from the account (its own addresses and the current one are hop 1). */
    private static final int MAX_ADDRESS_HOPS = 3;
    private static final int ROW_LIMIT = 4096;
    private static final int IN_CHUNK = 200;

    /**
     * Evaluates a login of {@code account} from {@code ip}.
     * <p>
     * The network is the connected history of admitted accounts within the window: starting from the account's
     * own addresses, every admitted account seen on an address is added, then every address of those accounts,
     * up to three address hops and at most 256 accounts and 512 addresses. Each hop costs a few batched queries.
     * Accounts that were never admitted (refused registrations) are neither counted nor followed, and a shared
     * address (linked to at least {@code sharedThreshold} admitted accounts) is skipped. The current address is
     * always explored, even when the address cap was reached.
     * When the current address is not part of that history yet, it is explored last: admitted accounts found
     * only through it mean the login would merge two histories.
     * <p>
     * Ranks follow registration time among admitted accounts. An account that is not admitted is ranked after
     * all of them; for it, pending registrations on the current address count as well.
     */
    private AltGuardPolicy.View computeView(Connection connection, String ip, String account, long cutoff,
            int sharedThreshold) throws SQLException {
        Graph graph = new Graph(connection, cutoff, sharedThreshold > 0 ? sharedThreshold : Integer.MAX_VALUE);
        boolean known = isAdmitted(connection, account);
        boolean trusted = known && isTrusted(connection, account);
        graph.visitedAccounts.add(account);
        Map<String, List<String>> own = graph.addressesOf(Collections.singletonList(account));
        List<String> ownIps = own.getOrDefault(account, Collections.emptyList());
        boolean member = !ownIps.isEmpty();
        graph.walk(ownIps);
        boolean merge = false;
        if (!graph.visitedIps.contains(ip)) {
            int before = graph.known.size();
            graph.reserve(ip);
            graph.walk(Collections.singletonList(ip));
            merge = graph.known.size() > before;
        }
        boolean sharedIp = graph.sharedIps.contains(ip);

        Map<String, Long> times = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        Set<String> members = new LinkedHashSet<>(graph.known);
        if (!known && !sharedIp) {
            // Pending registrations on this address hold their place against other new accounts.
            try (PreparedStatement statement = connection.prepareStatement(sql(
                    "SELECT account_key, display_name, created_at FROM {prefix}registration_reservations_v2 "
                            + "WHERE ipaddr = ? AND expires_at >= ? LIMIT 256"))) {
                statement.setString(1, ip);
                statement.setLong(2, now());
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        String key = result.getString(1);
                        if (!key.equals(account) && members.add(key)) {
                            names.put(key, result.getString(2));
                            times.put(key, result.getLong(3));
                        }
                    }
                }
            }
        }
        List<String> lookups = new ArrayList<>(members);
        lookups.add(account);
        for (List<String> chunk : chunks(lookups)) {
            try (PreparedStatement statement = connection.prepareStatement(sql(
                    "SELECT account_key, display_name, registered_at FROM {prefix}registration_accounts_v2 "
                            + "WHERE account_key IN (" + placeholders(chunk.size()) + ")"))) {
                bind(statement, chunk, 1);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        names.put(result.getString(1), result.getString(2));
                        times.put(result.getString(1), result.getLong(3));
                    }
                }
            }
        }
        for (String key : lookups) {
            names.putIfAbsent(key, key);
        }
        List<String> ordered = new ArrayList<>(members);
        if (known) {
            ordered.add(account);
        }
        ordered.sort((left, right) -> {
            int comparison = Long.compare(times.getOrDefault(left, Long.MAX_VALUE),
                    times.getOrDefault(right, Long.MAX_VALUE));
            return comparison != 0 ? comparison : left.compareTo(right);
        });
        if (!known) {
            ordered.add(account);
        }
        int rank = ordered.indexOf(account) + 1;
        return new AltGuardPolicy.View(ordered, names, member, rank, graph.truncated, known, sharedIp, trusted,
                merge, members.size());
    }

    private static List<List<String>> chunks(List<String> values) {
        List<List<String>> chunks = new ArrayList<>();
        for (int i = 0; i < values.size(); i += IN_CHUNK) {
            chunks.add(values.subList(i, Math.min(values.size(), i + IN_CHUNK)));
        }
        return chunks;
    }

    private static String placeholders(int count) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < count; i++) {
            builder.append(i == 0 ? "?" : ", ?");
        }
        return builder.toString();
    }

    private static int bind(PreparedStatement statement, List<String> values, int first) throws SQLException {
        int index = first;
        for (String value : values) {
            statement.setString(index++, value);
        }
        return index;
    }

    /** Bounded breadth-first walk, one hop at a time, over admitted accounts and their addresses. */
    private final class Graph {
        private final Connection connection;
        private final long cutoff;
        private final int sharedThreshold;
        private final Set<String> visitedIps = new HashSet<>();
        private final Set<String> visitedAccounts = new HashSet<>();
        private final Set<String> sharedIps = new HashSet<>();
        private final Set<String> known = new LinkedHashSet<>();
        private boolean truncated;
        private String reserved;

        private Graph(Connection connection, long cutoff, int sharedThreshold) {
            this.connection = connection;
            this.cutoff = cutoff;
            this.sharedThreshold = sharedThreshold;
        }

        /** Lets the current address in past the address cap, so a full history can never hide a merge. */
        private void reserve(String address) {
            reserved = address;
        }

        /** Walks from the given addresses (hop 1) through addresses not visited yet. */
        private void walk(List<String> start) throws SQLException {
            List<String> frontier = admit(start);
            for (int hop = 1; !frontier.isEmpty(); hop++) {
                List<String> found = new ArrayList<>();
                Map<String, List<String>> accounts = accountsOn(frontier);
                for (String address : frontier) {
                    if (sharedIps.contains(address)) {
                        continue;
                    }
                    for (String other : accounts.getOrDefault(address, Collections.emptyList())) {
                        if (!visitedAccounts.add(other)) {
                            continue;
                        }
                        if (known.size() >= MAX_NETWORK_ACCOUNTS) {
                            truncated = true;
                            return;
                        }
                        known.add(other);
                        found.add(other);
                    }
                }
                if (hop >= MAX_ADDRESS_HOPS || found.isEmpty()) {
                    return;
                }
                List<String> next = new ArrayList<>();
                for (List<String> addresses : addressesOf(found).values()) {
                    next.addAll(addresses);
                }
                frontier = admit(next);
            }
        }

        private List<String> admit(List<String> addresses) {
            List<String> fresh = new ArrayList<>();
            for (String address : addresses) {
                if (visitedIps.contains(address)) {
                    continue;
                }
                if (visitedIps.size() >= MAX_NETWORK_ADDRESSES && !address.equals(reserved)) {
                    truncated = true;
                    continue;
                }
                visitedIps.add(address);
                fresh.add(address);
            }
            return fresh;
        }

        /**
         * Admitted accounts per address. An address linked to at least {@code sharedThreshold} admitted accounts
         * is marked shared: carrier-grade NAT, cafe or VPN, not one person's history. Shared addresses are
         * counted with GROUP BY and never read row by row.
         */
        private Map<String, List<String>> accountsOn(List<String> addresses) throws SQLException {
            List<String> candidates = new ArrayList<>();
            for (List<String> chunk : chunks(addresses)) {
                Set<String> crowded = new HashSet<>();
                try (PreparedStatement statement = connection.prepareStatement(sql(
                        "SELECT l.ipaddr FROM {prefix}registration_links_v2 l "
                                + "JOIN {prefix}alt_guard_admitted_v1 a ON a.account_key = l.account_key "
                                + "WHERE l.ipaddr IN (" + placeholders(chunk.size()) + ") AND l.last_seen >= ? "
                                + "GROUP BY l.ipaddr HAVING COUNT(*) >= ?"))) {
                    int index = bind(statement, chunk, 1);
                    statement.setLong(index++, cutoff);
                    statement.setInt(index, sharedThreshold);
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next()) {
                            crowded.add(result.getString(1));
                        }
                    }
                }
                for (String address : chunk) {
                    if (crowded.contains(address)) {
                        sharedIps.add(address);
                    } else {
                        candidates.add(address);
                    }
                }
            }
            Map<String, List<String>> accounts = new HashMap<>();
            for (List<String> chunk : chunks(candidates)) {
                try (PreparedStatement statement = connection.prepareStatement(sql(
                        "SELECT l.ipaddr, l.account_key FROM {prefix}registration_links_v2 l "
                                + "JOIN {prefix}alt_guard_admitted_v1 a ON a.account_key = l.account_key "
                                + "WHERE l.ipaddr IN (" + placeholders(chunk.size()) + ") AND l.last_seen >= ?"))) {
                    int index = bind(statement, chunk, 1);
                    statement.setLong(index, cutoff);
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next()) {
                            accounts.computeIfAbsent(result.getString(1), key -> new ArrayList<>())
                                    .add(result.getString(2));
                        }
                    }
                }
            }
            return accounts;
        }

        /** Addresses per account inside the window (at most {@value #ROW_LIMIT} rows per batch). */
        private Map<String, List<String>> addressesOf(List<String> accounts) throws SQLException {
            Map<String, List<String>> addresses = new LinkedHashMap<>();
            for (List<String> chunk : chunks(accounts)) {
                try (PreparedStatement statement = connection.prepareStatement(sql(
                        "SELECT account_key, ipaddr FROM {prefix}registration_links_v2 "
                                + "WHERE account_key IN (" + placeholders(chunk.size()) + ") AND last_seen >= ? "
                                + "ORDER BY last_seen DESC LIMIT " + ROW_LIMIT))) {
                    int index = bind(statement, chunk, 1);
                    statement.setLong(index, cutoff);
                    int rows = 0;
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next()) {
                            addresses.computeIfAbsent(result.getString(1), key -> new ArrayList<>())
                                    .add(result.getString(2));
                            rows++;
                        }
                    }
                    truncated |= rows == ROW_LIMIT;
                }
            }
            return addresses;
        }
    }

    /**
     * Removes an account from the security records (account row, address links and reservations). Its next
     * login is treated as a new account; the rest of its network re-ranks on their next evaluation.
     * @return true if anything was removed, false if nothing matched, null on a database error
     */
    public Boolean forgetAccount(String playerName) {
        String account = normalizeAccount(playerName);
        try (Connection connection = dataSource.getConnection()) {
            try {
                beginLockedTransaction(connection);
                int removed = 0;
                for (String table : new String[]{"registration_accounts_v2", "registration_links_v2",
                        "registration_reservations_v2", "alt_guard_admitted_v1", "alt_guard_trusted_v1"}) {
                    try (PreparedStatement statement = connection.prepareStatement(sql(
                            "DELETE FROM {prefix}" + table + " WHERE account_key = ?"))) {
                        statement.setString(1, account);
                        removed += statement.executeUpdate();
                    }
                }
                connection.commit();
                return removed > 0;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException | RuntimeException exception) {
            report("Could not remove account from registration security", exception);
            return null;
        }
    }

    /** Alt guard history: accounts, address links, admission and trust records. */
    private static final String[] HISTORY_TABLES = {"registration_links_v2", "registration_accounts_v2",
            "alt_guard_admitted_v1", "alt_guard_trusted_v1"};
    /** Address history of the alt list (/alts, join and register alerts); iptable references playertable. */
    private static final String[] LEGACY_HISTORY_TABLES = {"iptable", "registrationtable", "playertable"};

    /**
     * Console maintenance: deletes the whole alt guard history in one locked transaction - every account, address
     * link, admission and trust record, and the address history of the alt list. Every account's next login is
     * judged as if it were the first one. Kept on purpose: website accounts (never stored here), bans, Xbox
     * sessions, registrations still in progress (they expire within minutes) and the upgrade markers, so the old
     * history is never imported or trusted again.
     * @return number of deleted rows, or -1 on a database error (nothing is deleted then)
     */
    public long purgeAltGuardHistory() {
        try (Connection connection = dataSource.getConnection()) {
            try {
                beginLockedTransaction(connection);
                long removed = 0;
                for (String table : HISTORY_TABLES) {
                    removed += deleteAll(connection, table);
                }
                for (String table : LEGACY_HISTORY_TABLES) {
                    if (tableExists(connection, table)) {
                        removed += deleteAll(connection, table);
                    }
                }
                connection.commit();
                return removed;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException | RuntimeException exception) {
            report("Could not clear the alt guard history", exception);
            return -1;
        }
    }

    private int deleteAll(Connection connection, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql("DELETE FROM {prefix}" + table))) {
            return statement.executeUpdate();
        }
    }

    private boolean tableExists(Connection connection, String table) throws SQLException {
        try (ResultSet tables = connection.getMetaData().getTables(connection.getCatalog(), null,
                prefix + table, new String[]{"TABLE"})) {
            if (tables.next()) {
                return true;
            }
        }
        // Identifier case differs between databases; ask again in upper case (H2, some MySQL setups).
        try (ResultSet tables = connection.getMetaData().getTables(connection.getCatalog(), null,
                (prefix + table).toUpperCase(Locale.ROOT), new String[]{"TABLE"})) {
            return tables.next();
        }
    }

    /**
     * Staff inspection: evaluates an account from its most recent address (or with no address when it has none).
     * @return the view, or null on a database error
     */
    public AltGuardPolicy.View inspectAccount(String playerName, AltGuardPolicy policy) {
        String account = normalizeAccount(playerName);
        try (Connection connection = dataSource.getConnection()) {
            String ip = "";
            try (PreparedStatement statement = connection.prepareStatement(sql(
                    "SELECT ipaddr FROM {prefix}registration_links_v2 WHERE account_key = ? "
                            + "ORDER BY last_seen DESC LIMIT 1"))) {
                statement.setString(1, account);
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next()) { ip = result.getString(1); }
                }
            }
            return computeView(connection, ip, account, policy.cutoffMillis(now()),
                    policy.getEffectiveSharedIpThreshold());
        } catch (SQLException | RuntimeException exception) {
            report("Could not inspect alt guard account", exception);
            return null;
        }
    }

    /**
     * Marks an account as admitted and trusted (staff decision, or a login while the guard is off and no address
     * history is kept): from now on it can be warned, never refused or banned by the alt guard.
     * @return true on success, null on a database error
     */
    public Boolean allowAccount(String playerName) {
        String account = normalizeAccount(playerName);
        try (Connection connection = dataSource.getConnection()) {
            try {
                beginLockedTransaction(connection);
                markAdmitted(connection, account, now());
                markTrusted(connection, account, now());
                connection.commit();
                return true;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException | RuntimeException exception) {
            report("Could not mark account as admitted", exception);
            return null;
        }
    }

    private boolean isAdmitted(Connection connection, String account) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT 1 FROM {prefix}alt_guard_admitted_v1 WHERE account_key = ?"))) {
            statement.setString(1, account);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private boolean isTrusted(Connection connection, String account) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT 1 FROM {prefix}alt_guard_trusted_v1 WHERE account_key = ?"))) {
            statement.setString(1, account);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private void markTrusted(Connection connection, String account, long time) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql((dialect == Dialect.SQLITE
                ? "INSERT OR IGNORE INTO" : "INSERT IGNORE INTO")
                + " {prefix}alt_guard_trusted_v1 (account_key, trusted_at) VALUES (?, ?)"))) {
            statement.setString(1, account);
            statement.setLong(2, time);
            statement.executeUpdate();
        }
    }

    private void markAdmitted(Connection connection, String account, long time) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql((dialect == Dialect.SQLITE
                ? "INSERT OR IGNORE INTO" : "INSERT IGNORE INTO")
                + " {prefix}alt_guard_admitted_v1 (account_key, admitted_at) VALUES (?, ?)"))) {
            statement.setString(1, account);
            statement.setLong(2, time);
            statement.executeUpdate();
        }
    }

    /**
     * One-time upgrade step: every account recorded before admission tracking existed (1.3.0 and older,
     * including accounts above any limit) is treated as already admitted, so enabling the alt guard never locks
     * out an existing account.
     */
    private void seedAdmittedAccounts(Connection connection) throws SQLException {
        // Finish whatever the migration left open, then take the lock before the first read: servers sharing
        // one MySQL database start in parallel and must not decide on a snapshot taken before the lock.
        connection.setAutoCommit(true);
        try {
            beginLockedTransaction(connection);
            if (!metadataExists(connection, "alt_guard_admitted_seeded")) {
                execute(connection, (dialect == Dialect.SQLITE ? "INSERT OR IGNORE INTO" : "INSERT IGNORE INTO")
                        + " {prefix}alt_guard_admitted_v1 (account_key, admitted_at)"
                        + " SELECT account_key, registered_at FROM {prefix}registration_accounts_v2");
                insertMetadata(connection, "alt_guard_admitted_seeded", Long.toString(now()));
            }
            if (!metadataExists(connection, "alt_guard_trusted_seeded")) {
                // 1.3.2 upgrade: every account admitted so far keeps the 1.3.1 promise (never refused). Only
                // accounts admitted from now on are held to the network limit.
                execute(connection, (dialect == Dialect.SQLITE ? "INSERT OR IGNORE INTO" : "INSERT IGNORE INTO")
                        + " {prefix}alt_guard_trusted_v1 (account_key, trusted_at)"
                        + " SELECT account_key, admitted_at FROM {prefix}alt_guard_admitted_v1");
                insertMetadata(connection, "alt_guard_trusted_seeded", Long.toString(now()));
            }
            connection.commit();
        } catch (SQLException | RuntimeException exception) {
            rollback(connection);
            throw exception;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    private void createSchema(Connection connection) throws SQLException {
        execute(connection, withMysqlEngine("CREATE TABLE IF NOT EXISTS {prefix}alt_guard_trusted_v1 ("
                + "account_key VARCHAR(64) PRIMARY KEY NOT NULL, trusted_at BIGINT NOT NULL)"));
        execute(connection, withMysqlEngine("CREATE TABLE IF NOT EXISTS {prefix}alt_guard_admitted_v1 ("
                + "account_key VARCHAR(64) PRIMARY KEY NOT NULL, admitted_at BIGINT NOT NULL)"));
        execute(connection, withMysqlEngine("CREATE TABLE IF NOT EXISTS {prefix}registration_accounts_v2 ("
                + "account_key VARCHAR(64) PRIMARY KEY NOT NULL, uuid VARCHAR(36), "
                + "display_name VARCHAR(32) NOT NULL, registered_at BIGINT NOT NULL)"));

        String links = "CREATE TABLE IF NOT EXISTS {prefix}registration_links_v2 ("
                + "ipaddr VARCHAR(64) NOT NULL, account_key VARCHAR(64) NOT NULL, last_seen BIGINT NOT NULL, "
                + "PRIMARY KEY (ipaddr, account_key)"
                + (dialect == Dialect.MYSQL ? ", INDEX registration_links_account_idx (account_key)" : "")
                + ")";
        execute(connection, withMysqlEngine(links));

        String reservations = "CREATE TABLE IF NOT EXISTS {prefix}registration_reservations_v2 ("
                + "token VARCHAR(36) PRIMARY KEY NOT NULL, ipaddr VARCHAR(64) NOT NULL, "
                + "account_key VARCHAR(64) NOT NULL UNIQUE, display_name VARCHAR(32) NOT NULL, "
                + "created_at BIGINT NOT NULL, expires_at BIGINT NOT NULL"
                + (dialect == Dialect.MYSQL ? ", INDEX registration_reservations_ip_idx (ipaddr)" : "")
                + ")";
        execute(connection, withMysqlEngine(reservations));

        execute(connection, withMysqlEngine("CREATE TABLE IF NOT EXISTS {prefix}registration_lock_v2 ("
                + "id INTEGER PRIMARY KEY NOT NULL, version BIGINT NOT NULL)"));
        execute(connection, withMysqlEngine("CREATE TABLE IF NOT EXISTS {prefix}registration_meta_v2 ("
                + "meta_key VARCHAR(64) PRIMARY KEY NOT NULL, meta_value VARCHAR(255) NOT NULL)"));

        if (dialect == Dialect.SQLITE) {
            execute(connection, "CREATE INDEX IF NOT EXISTS {prefix}registration_links_account_idx "
                    + "ON {prefix}registration_links_v2(account_key)");
            execute(connection, "CREATE INDEX IF NOT EXISTS {prefix}registration_reservations_ip_idx "
                    + "ON {prefix}registration_reservations_v2(ipaddr)");
            execute(connection, "INSERT OR IGNORE INTO {prefix}registration_lock_v2 (id, version) VALUES (1, 0)");
        } else {
            execute(connection, "INSERT IGNORE INTO {prefix}registration_lock_v2 (id, version) VALUES (1, 0)");
        }
    }

    private boolean migrateLegacyData(Connection connection) {
        try {
            beginLockedTransaction(connection);
            if (metadataExists(connection, MIGRATION_KEY)) {
                connection.commit();
                return true;
            }

            // Import the complete historical account/IP graph first.
            try (PreparedStatement statement = connection.prepareStatement(sql(
                    "SELECT p.uuid, p.name, i.ipaddr FROM {prefix}iptable i "
                            + "INNER JOIN {prefix}playertable p ON i.playerid = p.id"));
                    ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String account = normalizeAccount(result.getString("name"));
                    String ip = IpAddressNormalizer.normalize(result.getString("ipaddr"), ipv6PrefixLength);
                    long now = now();
                    upsertAccount(connection, account, result.getString("uuid"),
                            safeDisplayName(result.getString("name")), now);
                    upsertLink(connection, ip, account, now);
                }
            }

            // Preserve counters from older versions with conservative anonymous slots.
            try (PreparedStatement statement = connection.prepareStatement(sql(
                    "SELECT ipaddr, count FROM {prefix}registrationtable"));
                    ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String ip = IpAddressNormalizer.normalize(result.getString("ipaddr"), ipv6PrefixLength);
                    int legacyCount = Math.max(0, result.getInt("count"));
                    int knownCount = countDirectRegisteredAccounts(connection, ip);
                    for (int i = knownCount; i < legacyCount; i++) {
                        String key = "legacy:" + shortHash(ip) + ":" + i;
                        upsertAccount(connection, key, null, "legacy-account-" + (i + 1),
                                now());
                        upsertLink(connection, ip, key, now());
                    }
                }
            }

            insertMetadata(connection, MIGRATION_KEY, Long.toString(now()));
            connection.commit();
            return true;
        } catch (SQLException | RuntimeException exception) {
            rollback(connection);
            report("Could not migrate legacy registration security data", exception);
            return false;
        }
    }

    private void beginLockedTransaction(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "UPDATE {prefix}registration_lock_v2 SET version = version + 1 WHERE id = 1"))) {
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Registration lock row is missing");
            }
        }
    }

    private Network loadNetwork(Connection connection, String initialIp, String initialAccount, long now)
            throws SQLException {
        Set<String> ips = new LinkedHashSet<>();
        Set<String> accounts = new LinkedHashSet<>();
        Set<String> registered = new LinkedHashSet<>();
        Queue<Node> queue = new ArrayDeque<>();
        if (initialIp != null) {
            ips.add(initialIp);
            queue.add(Node.ip(initialIp));
        }
        if (initialAccount != null && accountExists(connection, initialAccount)) {
            accounts.add(initialAccount);
            registered.add(initialAccount);
            queue.add(Node.account(initialAccount));
        }

        while (!queue.isEmpty()) {
            if (ips.size() + accounts.size() > MAX_GRAPH_NODES) {
                throw new SQLException("Registration identity graph exceeded safety limit");
            }
            Node node = queue.remove();
            if (node.ip) {
                loadAccountsForIp(connection, node.value, now, accounts, registered, queue);
            } else {
                loadIpsForAccount(connection, node.value, now, ips, queue);
            }
        }
        return new Network(accounts, registered);
    }

    private void loadAccountsForIp(Connection connection, String ip, long now, Set<String> accounts,
            Set<String> registered, Queue<Node> queue) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT account_key FROM {prefix}registration_links_v2 WHERE ipaddr = ?"))) {
            statement.setString(1, ip);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String account = result.getString(1);
                    registered.add(account);
                    if (accounts.add(account)) {
                        queue.add(Node.account(account));
                    }
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT account_key FROM {prefix}registration_reservations_v2 "
                        + "WHERE ipaddr = ? AND expires_at >= ?"))) {
            statement.setString(1, ip);
            statement.setLong(2, now);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String account = result.getString(1);
                    if (accounts.add(account)) {
                        queue.add(Node.account(account));
                    }
                }
            }
        }
    }

    private void loadIpsForAccount(Connection connection, String account, long now, Set<String> ips,
            Queue<Node> queue) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT ipaddr FROM {prefix}registration_links_v2 WHERE account_key = ?"))) {
            statement.setString(1, account);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String ip = result.getString(1);
                    if (ips.add(ip)) {
                        queue.add(Node.ip(ip));
                    }
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT ipaddr FROM {prefix}registration_reservations_v2 "
                        + "WHERE account_key = ? AND expires_at >= ?"))) {
            statement.setString(1, account);
            statement.setLong(2, now);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String ip = result.getString(1);
                    if (ips.add(ip)) {
                        queue.add(Node.ip(ip));
                    }
                }
            }
        }
    }

    private void upsertAccount(Connection connection, String account, String uuid, String displayName, long now)
            throws SQLException {
        String statementSql = dialect == Dialect.SQLITE
                ? "INSERT INTO {prefix}registration_accounts_v2 "
                        + "(account_key, uuid, display_name, registered_at) VALUES (?, ?, ?, ?) "
                        + "ON CONFLICT(account_key) DO UPDATE SET uuid = COALESCE(excluded.uuid, uuid), "
                        + "display_name = excluded.display_name"
                : "INSERT INTO {prefix}registration_accounts_v2 "
                        + "(account_key, uuid, display_name, registered_at) VALUES (?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE uuid = COALESCE(VALUES(uuid), uuid), "
                        + "display_name = VALUES(display_name)";
        try (PreparedStatement statement = connection.prepareStatement(sql(statementSql))) {
            statement.setString(1, account);
            statement.setString(2, uuid);
            statement.setString(3, displayName);
            statement.setLong(4, now);
            statement.executeUpdate();
        }
    }

    private void upsertLink(Connection connection, String ip, String account, long now) throws SQLException {
        String statementSql = dialect == Dialect.SQLITE
                ? "INSERT INTO {prefix}registration_links_v2 (ipaddr, account_key, last_seen) VALUES (?, ?, ?) "
                        + "ON CONFLICT(ipaddr, account_key) DO UPDATE SET last_seen = excluded.last_seen"
                : "INSERT INTO {prefix}registration_links_v2 (ipaddr, account_key, last_seen) VALUES (?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE last_seen = VALUES(last_seen)";
        try (PreparedStatement statement = connection.prepareStatement(sql(statementSql))) {
            statement.setString(1, ip);
            statement.setString(2, account);
            statement.setLong(3, now);
            statement.executeUpdate();
        }
    }

    private List<String> getDisplayNames(Connection connection, Set<String> accounts) throws SQLException {
        List<String> names = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT display_name FROM {prefix}registration_accounts_v2 WHERE account_key = ?"))) {
            for (String account : accounts) {
                statement.setString(1, account);
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next()) {
                        names.add(result.getString(1));
                    }
                }
            }
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    private boolean accountExists(Connection connection, String account) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT 1 FROM {prefix}registration_accounts_v2 WHERE account_key = ?"))) {
            statement.setString(1, account);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private boolean hasPendingReservation(Connection connection, String account, long now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT 1 FROM {prefix}registration_reservations_v2 "
                        + "WHERE account_key = ? AND expires_at >= ?"))) {
            statement.setString(1, account);
            statement.setLong(2, now);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private Reservation findReservation(Connection connection, String token) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT ipaddr, account_key FROM {prefix}registration_reservations_v2 WHERE token = ?"))) {
            statement.setString(1, token);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new Reservation(result.getString(1), result.getString(2)) : null;
            }
        }
    }

    private void deleteExpiredReservations(Connection connection, long now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "DELETE FROM {prefix}registration_reservations_v2 WHERE expires_at < ?"))) {
            statement.setLong(1, now);
            statement.executeUpdate();
        }
    }

    private void deleteReservation(Connection connection, String token) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "DELETE FROM {prefix}registration_reservations_v2 WHERE token = ?"))) {
            statement.setString(1, token);
            statement.executeUpdate();
        }
    }

    private int countDirectRegisteredAccounts(Connection connection, String ip) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT COUNT(*) FROM {prefix}registration_links_v2 WHERE ipaddr = ?"))) {
            statement.setString(1, ip);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getInt(1) : 0;
            }
        }
    }

    private boolean metadataExists(Connection connection, String key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "SELECT 1 FROM {prefix}registration_meta_v2 WHERE meta_key = ?"))) {
            statement.setString(1, key);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private void insertMetadata(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql(
                "INSERT INTO {prefix}registration_meta_v2 (meta_key, meta_value) VALUES (?, ?)"))) {
            statement.setString(1, key);
            statement.setString(2, value);
            statement.executeUpdate();
        }
    }

    private void execute(Connection connection, String rawSql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql(rawSql));
        }
    }

    private String sql(String rawSql) {
        return rawSql.replace("{prefix}", prefix);
    }

    private String withMysqlEngine(String statement) {
        return dialect == Dialect.MYSQL ? statement + " ENGINE=InnoDB" : statement;
    }

    static String normalizeAccount(String playerName) {
        if (playerName == null) {
            throw new IllegalArgumentException("Player name cannot be null");
        }
        String value = playerName.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty() || value.length() > 64 || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid player name");
        }
        return fullHash(value);
    }

    private static String safeDisplayName(String playerName) {
        String value = playerName == null ? "unknown" : playerName.trim().replaceAll("[\\p{Cntrl}]", "?");
        return value.length() > 32 ? value.substring(0, 32) : value;
    }

    private static String shortHash(String value) {
        return fullHash(value).substring(0, 24);
    }

    private static String fullHash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder output = new StringBuilder();
            for (byte item : digest) {
                output.append(String.format("%02x", item));
            }
            return output.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void report(String message, Throwable throwable) {
        if (errorSink != null) {
            errorSink.error(message, throwable);
        }
    }

    private static void rollback(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
        }
    }

    private static final class Node {
        private final boolean ip;
        private final String value;

        private Node(boolean ip, String value) {
            this.ip = ip;
            this.value = value;
        }

        private static Node ip(String value) {
            return new Node(true, value);
        }

        private static Node account(String value) {
            return new Node(false, value);
        }
    }

    private static final class Network {
        private final Set<String> allAccounts;
        private final Set<String> registeredAccounts;

        private Network(Set<String> allAccounts, Set<String> registeredAccounts) {
            this.allAccounts = new HashSet<>(allAccounts);
            this.registeredAccounts = new LinkedHashSet<>(registeredAccounts);
        }
    }

    private static final class Reservation {
        private final String ip;
        private final String accountKey;

        private Reservation(String ip, String accountKey) {
            this.ip = ip;
            this.accountKey = accountKey;
        }
    }
}
