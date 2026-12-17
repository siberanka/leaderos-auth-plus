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

    public AltGuardPolicy(boolean enabled, int windowDays, Map<Integer, Action> actions,
            Collection<String> exemptAccounts) {
        this(enabled, windowDays, actions, exemptAccounts, 0);
    }

    /**
     * @param sharedIpThreshold an address used by at least this many distinct accounts within the window is
     *                          treated as shared (carrier-grade NAT, cafe, VPN) and ignored for ranking; 0 disables,
     *                          values are clamped to 2..256 (the per-address read limit)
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
        this.enabled = enabled;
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
        return entry == null ? Action.NONE : entry.getValue();
    }

    /**
     * Action for an evaluated account. Accounts the plugin already knows (recorded earlier, including everything
     * recorded before the guard was enabled) are never refused, kicked or banned: their action is capped at the
     * highest recording action (NONE, WARN or TITLE) configured at or below their rank. Only accounts the plugin
     * has never seen can be refused.
     */
    public Action actionFor(View view) {
        Action action = actionFor(view.getRank());
        if (!view.isKnown() || action.records()) {
            return action;
        }
        Action capped = Action.NONE;
        for (Action candidate : actions.headMap(view.getRank(), true).values()) {
            if (candidate.records()) {
                capped = candidate;
            }
        }
        return capped;
    }

    public int getSharedIpThreshold() { return sharedIpThreshold; }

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
        public View(List<String> orderedAccounts, Map<String, String> displayNames, boolean member,
                int rank, boolean truncated) {
            this(orderedAccounts, displayNames, member, rank, truncated, false, false);
        }
        public View(List<String> orderedAccounts, Map<String, String> displayNames, boolean member,
                int rank, boolean truncated, boolean known, boolean sharedIp) {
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
        /** The account was recorded before this evaluation: it can be warned, never refused. */
        public boolean isKnown() { return known; }
        /** The current address was treated as shared and ignored for ranking. */
        public boolean isSharedIp() { return sharedIp; }
    }

    public static final class Admission {
        private final Action action;
        private final View view;
        private final boolean recorded;
        private final boolean error;

        private Admission(Action action, View view, boolean recorded, boolean error) {
            this.action = action; this.view = view; this.recorded = recorded; this.error = error;
        }
        public static Admission decided(Action action, View view, boolean recorded) {
            return new Admission(action, view, recorded, false);
        }
        public static Admission error() { return new Admission(Action.NONE, null, false, true); }
        public Action getAction() { return action; }
        public View getView() { return view; }
        public boolean isRecorded() { return recorded; }
        public boolean isError() { return error; }
    }
}
