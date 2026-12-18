package net.leaderos.auth.shared.update;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers which release each online admin was already told about, so a notice is shown once per
 * release per connection however many times the authentication state is reported.
 */
public final class UpdateNotices {

    private final Map<UUID, ReleaseVersion> told = new ConcurrentHashMap<>();

    /**
     * @return true if the player has not been told about this release during this connection; the
     * release is recorded atomically, so concurrent callers cannot both get true
     */
    public boolean claim(UUID player, ReleaseVersion release) {
        if (player == null || release == null) {
            return false;
        }
        return !release.equals(told.put(player, release));
    }

    /** Call when the player leaves. */
    public void forget(UUID player) {
        if (player != null) {
            told.remove(player);
        }
    }
}
