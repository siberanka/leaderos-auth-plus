package net.leaderos.auth.shared.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AltGuardPolicy {
    public enum Action {
        NONE, WARN, TITLE, DENY, KICK, BAN;

        public boolean records() {
            return this == NONE || this == WARN || this == TITLE;
        }
    }

    private final boolean enabled;
    private final int windowDays;
    private final NavigableMap<Integer, Action> actions;
    private final Set<String> exemptAccounts;
    private final int sharedIpThreshold;
    private final boolean monitor;
    private final boolean banEnabled;
    private final int limit;

    /** Why an account was let in or refused; shown to staff and in monitor logs. */
    public enum Reason {
        /** The guard is disabled. */
        DISABLED,
        /** The account is within the limit of its network. */
        WITHIN_LIMIT,
        /** The account is trusted (existing before the upgrade, recorded while the guard was off, or allowed by
         * staff): never refused. */
        TRUSTED,
        /** An account the plugin has never admitted, in a network that is already at the limit. */
        NEW_ACCOUNT_OVER_LIMIT,
        /** A known account whose login would join another account history, and which is not among the oldest
         * accounts (up to the limit) of the combined history. */
        MERGE_OVER_LIMIT,
        /** A known account that is not among the oldest accounts (up to the limit) of its network. */
        RANK_OVER_LIMIT
    }

    public AltGuardPolicy(boolean enabled, int windowDays, Map<Integer, Action> actions,
            Collection<String> exemptAccounts) {
        this(enabled, windowDays, actions, exemptAccounts, 0);
    }

    /**
     * @param sharedIpThreshold an address used by at least this many admitted accounts within the window is
     *                          treated as shared (carrier-grade NAT, cafe, VPN) and ignored for ranking; 0 selects
     *                          the default, values are clamped to 2..256 (the per-address read limit)
     */
    public AltGuardPolicy(boolean enabled, int windowDays, Map<Integer, Action> actions,
            Collection<String> exemptAccounts, int sharedIpThreshold) {
        this(enabled, windowDays, actions, exemptAccounts, sharedIpThreshold, false);
    }

    /**
     * @param monitor when true nothing is refused, kicked or banned; accounts that would be are let in without
     *                being recorded, and the platform logs them so the limits can be tuned before enforcing
     */
    public AltGuardPolicy(boolean enabled, int windowDays, Map<Integer, Action> actions,
            Collection<String> exemptAccounts, int sharedIpThreshold, boolean monitor) {
        this(enabled, windowDays, actions, exemptAccounts, sharedIpThreshold, monitor, true);
    }

    /**
     * @param banEnabled when false a configured BAN acts as DENY: the account is refused, nobody is banned
     */
    public AltGuardPolicy(boolean enabled, int windowDays, Map<Integer, Action> actions,
            Collection<String> exemptAccounts, int sharedIpThreshold, boolean monitor, boolean banEnabled) {
        this.enabled = enabled;
        this.banEnabled = banEnabled;
        this.monitor = monitor;
        this.sharedIpThreshold = sharedIpThreshold <= 0 ? 0 : Math.max(2, Math.min(256, sharedIpThreshold));
        this.windowDays = Math.max(1, Math.min(365, windowDays));
        TreeMap<Integer, Action> copy = new TreeMap<>();
        if (actions != null) {
            for (Map.Entry<Integer, Action> entry : actions.entrySet()) {
                if (entry.getKey() != null && entry.getKey() >= 1 && entry.getValue() != null) {
                    copy.put(entry.getKey(), entry.getValue());
                }
            }
        }
        this.actions = Collections.unmodifiableNavigableMap(copy);
        int firstRefusing = Integer.MAX_VALUE;
        for (Map.Entry<Integer, Action> entry : copy.entrySet()) {
            if (!entry.getValue().records()) {
                firstRefusing = entry.getKey();
                break;
            }
        }
        this.limit = firstRefusing == Integer.MAX_VALUE ? Integer.MAX_VALUE : firstRefusing - 1;
        Set<String> exemptions = new HashSet<>();
        if (exemptAccounts != null) {
            for (String name : exemptAccounts) {
                if (name != null && !name.trim().isEmpty()) {
                    exemptions.add(name.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        this.exemptAccounts = Collections.unmodifiableSet(exemptions);
    }

    public static Map<Integer, Action> parseActions(Map<String, String> raw) {
        Map<Integer, Action> result = new TreeMap<>();
        if (raw != null) {
            for (Map.Entry<String, String> entry : raw.entrySet()) {
                try {
                    int key = Integer.parseInt(entry.getKey().trim());
                    Action action = Action.valueOf(entry.getValue().trim().toUpperCase(Locale.ROOT));
                    if (key >= 1 && key <= 1000) {
                        result.put(key, action);
                    }
                } catch (IllegalArgumentException | NullPointerException ignored) {
                }
            }
        }
        return result;
    }

    public Action actionFor(int rank) {
        Map.Entry<Integer, Action> entry = enabled ? actions.floorEntry(rank) : null;
        Action action = entry == null ? Action.NONE : entry.getValue();
        return action == Action.BAN && !banEnabled ? Action.DENY : action;
    }

    /**
     * Number of accounts a network may hold: one less than the first rank with a refusing action (DENY, KICK or
     * BAN), or {@link Integer#MAX_VALUE} when no rank refuses.
     */
    public int getLimit() { return limit; }

    public Action actionFor(View view) {
        return judge(view).getAction();
    }

    /**
     * Decides an evaluated login. Ranks follow registration time among the admitted accounts of the network; a
     * login from a new address is ranked in the history that address would join.
     * <ol>
     * <li>Trusted accounts (existing before the upgrade, recorded while the guard was off, or allowed by staff)
     * are never refused; they get at most the highest warning configured at or below their rank.</li>
     * <li>An account the plugin has never admitted is refused when its network already holds the limit, so it
     * can never push an admitted account out.</li>
     * <li>A known account is let in only while it is among the oldest accounts (up to the limit) of its network,
     * including a history its login would join. Opening an account on a new address and then logging in with an
     * older one from there therefore locks the newest account, not the older ones.</li>
     * </ol>
     * Refusing a known account is always DENY: only a never admitted account can be kicked or banned. A refused
     * login is never recorded, so it cannot change anyone's rank.
     */
    public Verdict judge(View view) {
        if (!enabled) {
            return new Verdict(Action.NONE, true, Reason.DISABLED);
        }
        int rank = view.getRank();
        if (view.isTrusted()) {
            return new Verdict(cappedAction(rank), true, Reason.TRUSTED);
        }
        if (!view.isKnown()) {
            if (view.getKnownCount() + 1 > limit) {
                Action action = actionFor(Math.max(rank, limit + 1));
                return new Verdict(action.records() ? actionFor(limit + 1) : action, false,
                        Reason.NEW_ACCOUNT_OVER_LIMIT);
            }
            return new Verdict(actionFor(rank), true, Reason.WITHIN_LIMIT);
        }
        if (rank > limit) {
            return new Verdict(Action.DENY, false, view.isMerge() ? Reason.MERGE_OVER_LIMIT : Reason.RANK_OVER_LIMIT);
        }
        return new Verdict(actionFor(rank), true, Reason.WITHIN_LIMIT);
    }

    private Action cappedAction(int rank) {
        Action capped = Action.NONE;
        for (Action candidate : actions.headMap(rank, true).values()) {
            if (candidate.records()) {
                capped = candidate;
            }
        }
        return capped;
    }

    public int getSharedIpThreshold() { return sharedIpThreshold; }

    /** Shared address threshold used when none is configured (0). */
    public static final int DEFAULT_SHARED_IP_THRESHOLD = 8;

    /**
     * The shared address threshold actually applied: the configured one, or {@value #DEFAULT_SHARED_IP_THRESHOLD}
     * when 0, and never at or below the limit, so one person can never make their own address "shared" with
     * accounts the guard admitted. It cannot be turned off: without it, one carrier NAT address would join the
     * histories of unrelated players.
     */
    public int getEffectiveSharedIpThreshold() {
        int base = sharedIpThreshold == 0 ? DEFAULT_SHARED_IP_THRESHOLD : sharedIpThreshold;
        return limit == Integer.MAX_VALUE ? base : Math.max(base, Math.min(256, limit + 1));
    }

    public boolean isBanEnabled() { return banEnabled; }

    public boolean isMonitor() { return monitor; }

    public boolean isExempt(String playerName) {
        return playerName != null && exemptAccounts.contains(playerName.trim().toLowerCase(Locale.ROOT));
    }

    public boolean isEnabled() { return enabled; }
    public int getWindowDays() { return windowDays; }
    public long cutoffMillis(long now) { return now - windowDays * 86_400_000L; }

    public static long parseDurationMillis(String text) {
        if (text == null || text.trim().isEmpty() || text.trim().equalsIgnoreCase("permanent")) {
            return 0;
        }
        Matcher matcher = Pattern.compile("^(\\d{1,6})([mhd])$").matcher(text.trim());
        if (!matcher.matches()) {
            return -1;
        }
        int amount = Integer.parseInt(matcher.group(1));
        if (amount < 1 || amount > 100000) {
            return -1;
        }
        char unit = matcher.group(2).charAt(0);
        return amount * (unit == 'm' ? 60_000L : unit == 'h' ? 3_600_000L : 86_400_000L);
    }

    public static boolean isSafeCommandName(String name) {
        return name != null && name.matches("^[A-Za-z0-9_.*]{1,32}$");
    }

    public static String sanitizeReason(String reason) {
        if (reason == null) { return ""; }
        StringBuilder clean = new StringBuilder();
        for (int i = 0; i < reason.length(); i++) {
            if (!Character.isISOControl(reason.charAt(i))) { clean.append(reason.charAt(i)); }
        }
        String value = clean.toString().trim();
        return value.length() > 200 ? value.substring(0, 200) : value;
    }

    public static final class View {
        private final List<String> orderedAccounts;
        private final Map<String, String> displayNames;
        private final boolean member;
        private final int rank;
        private final boolean truncated;
        private final boolean known;
        private final boolean sharedIp;
        private final boolean trusted;
        private final boolean merge;
        private final int knownCount;
        public View(List<String> orderedAccounts, Map<String, String> displayNames, boolean member,
                int rank, boolean truncated) {
            this(orderedAccounts, displayNames, member, rank, truncated, false, false);
        }
        public View(List<String> orderedAccounts, Map<String, String> displayNames, boolean member,
                int rank, boolean truncated, boolean known, boolean sharedIp) {
            this(orderedAccounts, displayNames, member, rank, truncated, known, sharedIp, false, false,
                    Math.max(0, rank - 1));
        }
        /**
         * @param knownCount admitted accounts in the evaluated network, not counting the evaluated account
         * @param merge      the login would link an address that joins admitted accounts from another history
         */
        public View(List<String> orderedAccounts, Map<String, String> displayNames, boolean member,
                int rank, boolean truncated, boolean known, boolean sharedIp, boolean trusted, boolean merge,
                int knownCount) {
            this.trusted = trusted;
            this.merge = merge;
            this.knownCount = knownCount;
            this.known = known;
            this.sharedIp = sharedIp;
            this.orderedAccounts = Collections.unmodifiableList(new ArrayList<>(orderedAccounts));
            this.displayNames = Collections.unmodifiableMap(new HashMap<>(displayNames));
            this.member = member;
            this.rank = rank;
            this.truncated = truncated;
        }
        public List<String> getOrderedAccounts() { return orderedAccounts; }
        public Map<String, String> getDisplayNames() { return displayNames; }
        public boolean isMember() { return member; }
        public int getRank() { return rank; }
        public boolean isTruncated() { return truncated; }
        /** The account was admitted before this evaluation. */
        public boolean isKnown() { return known; }
        /** The account is trusted: it can be warned, never refused. */
        public boolean isTrusted() { return trusted; }
        public boolean isMerge() { return merge; }
        public int getKnownCount() { return knownCount; }
        /** The current address was treated as shared and ignored for ranking. */
        public boolean isSharedIp() { return sharedIp; }
    }

    public static final class Verdict {
        private final Action action;
        private final boolean record;
        private final Reason reason;

        Verdict(Action action, boolean record, Reason reason) {
            this.action = action; this.record = record; this.reason = reason;
        }
        public Action getAction() { return action; }
        /** Whether the login is admitted and recorded (false for every refusal). */
        public boolean isRecord() { return record; }
        public Reason getReason() { return reason; }
    }

    public static final class Admission {
        private final Action action;
        private final View view;
        private final boolean recorded;
        private final boolean error;
        private final Reason reason;

        private Admission(Action action, View view, boolean recorded, boolean error, Reason reason) {
            this.action = action; this.view = view; this.recorded = recorded; this.error = error;
            this.reason = reason;
        }
        public static Admission decided(Action action, View view, boolean recorded) {
            return new Admission(action, view, recorded, false, null);
        }
        public static Admission decided(Verdict verdict, View view, boolean recorded) {
            return new Admission(verdict.getAction(), view, recorded, false, verdict.getReason());
        }
        public static Admission error() { return new Admission(Action.NONE, null, false, true, null); }
        /** The reason of the decision, or null when it was not judged (guard off, exempt or error). */
        public Reason getReason() { return reason; }
        public Action getAction() { return action; }
        public View getView() { return view; }
        public boolean isRecorded() { return recorded; }
        public boolean isError() { return error; }
    }
}
