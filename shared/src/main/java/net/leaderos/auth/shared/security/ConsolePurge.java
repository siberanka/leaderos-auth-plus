package net.leaderos.auth.shared.security;

import java.util.Locale;

/**
 * Two-step confirmation for the console purge commands. A purge runs only when the same target is repeated with
 * {@code confirm} within {@link #CONFIRM_MILLIS} of the first request; a confirmation is used once, and only one
 * purge runs at a time.
 */
public final class ConsolePurge {

    public static final long CONFIRM_MILLIS = 30_000L;

    public enum Target {
        /** Alt guard history: accounts, address links, admission and trust records, alt list history. */
        ALTGUARD(true, false),
        /** Xbox (Bedrock) login sessions. */
        XBOX(false, true),
        /** Both. */
        ALL(true, true);

        private final boolean altGuard;
        private final boolean xbox;

        Target(boolean altGuard, boolean xbox) {
            this.altGuard = altGuard;
            this.xbox = xbox;
        }

        public boolean includesAltGuard() {
            return altGuard;
        }

        public boolean includesXbox() {
            return xbox;
        }

        /** The name typed in the command. */
        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** @return the target, or null for anything else */
        public static Target parse(String raw) {
            if (raw == null) {
                return null;
            }
            switch (raw.toLowerCase(Locale.ROOT)) {
                case "altguard":
                    return ALTGUARD;
                case "xbox":
                    return XBOX;
                case "all":
                    return ALL;
                default:
                    return null;
            }
        }
    }

    public enum Step {
        /** The request was stored; the console has to confirm it. */
        CONFIRMATION_NEEDED,
        /** Confirmed: the caller runs the purge and must call {@link #finish()} afterwards. */
        RUN,
        /** Another purge is still running. */
        BUSY
    }

    private Target pending;
    private long pendingUntil;
    private boolean running;

    /**
     * @param target    the purge target
     * @param confirmed whether {@code confirm} was typed
     * @param now       current time in milliseconds
     */
    public synchronized Step request(Target target, boolean confirmed, long now) {
        if (target == null) {
            throw new IllegalArgumentException("target");
        }
        if (running) {
            return Step.BUSY;
        }
        boolean matches = confirmed && pending == target && now <= pendingUntil && now >= pendingUntil - CONFIRM_MILLIS;
        if (!matches) {
            pending = target;
            pendingUntil = now + CONFIRM_MILLIS;
            return Step.CONFIRMATION_NEEDED;
        }
        pending = null;
        running = true;
        return Step.RUN;
    }

    public synchronized void finish() {
        running = false;
    }
}
