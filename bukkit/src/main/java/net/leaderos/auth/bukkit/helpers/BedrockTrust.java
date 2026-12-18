package net.leaderos.auth.bukkit.helpers;

import net.leaderos.auth.bukkit.Bukkit;
import net.leaderos.auth.bukkit.configuration.Config;
import net.leaderos.auth.shared.Shared;
import net.leaderos.auth.shared.enums.SessionState;
import net.leaderos.auth.shared.model.response.GameSessionResponse;
import net.leaderos.auth.shared.security.BedrockLinkStore;
import org.bukkit.entity.Player;
import org.geysermc.floodgate.api.FloodgateApi;
import org.geysermc.floodgate.api.player.FloodgatePlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Passwordless login for Bedrock players whose account is bound to their Xbox identity (XUID),
 * with an AuthMe-style session: it expires after a configurable time without any login, and the
 * password is required at least every few weeks. Only Bedrock trust is affected; the panel session
 * is a separate system.
 *
 * <p>The identity always comes from the Floodgate API for the player's UUID; names are never
 * trusted. Checking and extending the session is one atomic database update.</p>
 */
public class BedrockTrust {

    public enum Outcome {
        /** Logged in through the Xbox session. */
        TRUSTED,
        /** A binding exists but its session expired; the player has to use the password. */
        EXPIRED,
        /** Nothing to do (Java player, no binding, trust off). */
        NONE
    }

    private final Bukkit plugin;
    /** Decisions made during the async pre-login, keyed by UUID. */
    private final Map<UUID, Decision> decisions = new ConcurrentHashMap<>();
    /** XUIDs of online Bedrock players whose session is live, so their logout extends it. */
    private final Map<UUID, String> liveSessions = new ConcurrentHashMap<>();
    /** Changes on every console purge; a check that overlapped a purge never logs anyone in. */
    private final AtomicLong generation = new AtomicLong();

    public BedrockTrust(Bukkit plugin) {
        this.plugin = plugin;
    }

    public boolean isEnabled() {
        return plugin.getConfigFile().getSettings().getBedrock().isTrustXbox()
                && BedrockSupport.isFloodgateAvailable() && store() != null;
    }

    /**
     * Async pre-login: decides for accounts that would otherwise need the password.
     *
     * @return true when the player logs in through its Xbox session
     */
    public boolean decideAtPreLogin(UUID uuid, String name, GameSessionResponse session) {
        decisions.remove(uuid);
        long now = System.currentTimeMillis();
        // Logins that never reached the join leave nothing behind for long.
        decisions.values().removeIf(decision -> now - decision.created > 60_000L);
        if (!isEnabled() || session == null || session.getState() != SessionState.LOGIN_REQUIRED) {
            return false;
        }
        String xuid = floodgateXuid(uuid);
        if (xuid == null) {
            // Java player, or Floodgate does not know the player yet: look again at the join.
            decisions.put(uuid, new Decision(null, null, now, generation.get()));
            return false;
        }
        long checkedIn = generation.get();
        BedrockLinkStore.TrustResult result = store().trust(name, xuid, policy(), now);
        if (result == BedrockLinkStore.TrustResult.TRUSTED && checkedIn != generation.get()) {
            result = BedrockLinkStore.TrustResult.NOT_BOUND;
        }
        decisions.put(uuid, new Decision(result, xuid, now, checkedIn));
        Shared.getDebugAPI().send("Bedrock session of " + name + ": " + result, false);
        return result == BedrockLinkStore.TrustResult.TRUSTED;
    }

    /**
     * Join (main/entity thread): finishes the decision. A check that could not run at pre-login runs
     * asynchronously now and logs the player in when it succeeds.
     */
    public Outcome onJoin(Player player, GameSessionResponse session) {
        Decision decision = decisions.remove(player.getUniqueId());
        if (decision == null || session == null) {
            return Outcome.NONE;
        }
        if (decision.result != null) {
            if (decision.result == BedrockLinkStore.TrustResult.TRUSTED && session.isAuthenticated()
                    && decision.generation == generation.get()) {
                liveSessions.put(player.getUniqueId(), decision.xuid);
                return Outcome.TRUSTED;
            }
            return decision.result.isExpired() ? Outcome.EXPIRED : Outcome.NONE;
        }
        if (session.getState() != SessionState.LOGIN_REQUIRED || !isEnabled()) {
            return Outcome.NONE;
        }
        String xuid = floodgateXuid(player.getUniqueId());
        if (xuid == null) {
            return Outcome.NONE;
        }
        String name = player.getName();
        BedrockLinkStore store = store();
        BedrockLinkStore.Policy policy = policy();
        plugin.getFoliaLib().getScheduler().runAsync((task) -> {
            long checkedIn = generation.get();
            BedrockLinkStore.TrustResult result = store.trust(name, xuid, policy, System.currentTimeMillis());
            plugin.getFoliaLib().getScheduler().runAtEntity(player, (entityTask) -> {
                if (!player.isOnline() || plugin.isAuthenticated(player)) {
                    return;
                }
                if (result == BedrockLinkStore.TrustResult.TRUSTED && checkedIn == generation.get()) {
                    liveSessions.put(player.getUniqueId(), xuid);
                    plugin.completeTrustedBedrockLogin(player);
                } else if (result.isExpired()) {
                    sendExpired(player);
                }
            });
        });
        return Outcome.NONE;
    }

    public void sendExpired(Player player) {
        ChatUtil.sendMessage(player, plugin.getLangFile().getMessages().getLogin().getBedrockTrustExpired());
    }

    /**
     * Binds the account to the player's XUID after a password (and TFA) verified login or a
     * registration; this also starts a fresh session.
     */
    public void rememberVerified(Player player) {
        if (!isEnabled()) {
            return;
        }
        String xuid = floodgateXuid(player.getUniqueId());
        if (xuid == null) {
            return;
        }
        String name = player.getName();
        UUID uuid = player.getUniqueId();
        BedrockLinkStore store = store();
        plugin.getFoliaLib().getScheduler().runAsync((task) -> {
            BedrockLinkStore.BindResult result = store.bind(name, xuid, System.currentTimeMillis());
            if (result == BedrockLinkStore.BindResult.CONFLICT) {
                plugin.getLogger().warning(name + " logged in with its password from an Xbox account that is not "
                        + "the one bound to it; passwordless Bedrock login stays with the original Xbox account. "
                        + "Use /leaderosauth unlinkbedrock " + name + " if the owner changed Xbox accounts.");
                return;
            }
            if (result == BedrockLinkStore.BindResult.BOUND) {
                ChatUtil.sendConsoleInfo(name + " is now bound to its Xbox account for Bedrock logins.");
            }
            if (result == BedrockLinkStore.BindResult.BOUND || result == BedrockLinkStore.BindResult.REFRESHED) {
                liveSessions.put(uuid, xuid);
            }
        });
    }

    /**
     * Logout: a live session counts from the time the player was last online.
     */
    public void onQuit(Player player) {
        UUID uuid = player.getUniqueId();
        decisions.remove(uuid);
        String xuid = liveSessions.remove(uuid);
        if (xuid == null || !isEnabled()) {
            return;
        }
        String name = player.getName();
        BedrockLinkStore store = store();
        BedrockLinkStore.Policy policy = policy();
        plugin.getFoliaLib().getScheduler().runAsync((task) -> store.touch(name, xuid, policy, System.currentTimeMillis()));
    }

    /**
     * Console purge: removes every Xbox session from the database and from memory. Checks that ran while the purge
     * was in progress are discarded, so nobody logs in through a session that was just removed.
     *
     * @return number of removed sessions, or -1 when the database is unavailable or failed
     */
    public int purgeAll() {
        BedrockLinkStore store = store();
        generation.incrementAndGet();
        try {
            return store == null ? -1 : store.purgeAll();
        } finally {
            generation.incrementAndGet();
            decisions.clear();
            liveSessions.clear();
        }
    }

    public void forget(UUID uuid) {
        decisions.remove(uuid);
    }

    public BedrockLinkStore.Policy policy() {
        Config.Settings.Bedrock bedrock = plugin.getConfigFile().getSettings().getBedrock();
        return BedrockLinkStore.Policy.ofDays(bedrock.getTrustIdleDays(), bedrock.getTrustMaxAgeDays());
    }

    private BedrockLinkStore store() {
        return plugin.getDatabase() == null ? null : plugin.getDatabase().getBedrockLinkStore();
    }

    /**
     * @return the XUID Floodgate verified for this player, or null for Java players
     */
    public static String floodgateXuid(UUID uuid) {
        if (uuid == null || !BedrockSupport.isFloodgateAvailable()) {
            return null;
        }
        try {
            FloodgateApi api = FloodgateApi.getInstance();
            if (!api.isFloodgatePlayer(uuid)) {
                return null;
            }
            FloodgatePlayer floodgatePlayer = api.getPlayer(uuid);
            if (floodgatePlayer == null) {
                return null;
            }
            String xuid = floodgatePlayer.getXuid();
            return BedrockLinkStore.isValidXuid(xuid) ? xuid : null;
        } catch (Exception | LinkageError unavailable) {
            return null;
        }
    }

    private static final class Decision {
        /** Null when the check has to run at the join. */
        private final BedrockLinkStore.TrustResult result;
        private final String xuid;
        private final long created;
        private final long generation;

        private Decision(BedrockLinkStore.TrustResult result, String xuid, long created, long generation) {
            this.result = result;
            this.xuid = xuid;
            this.created = created;
            this.generation = generation;
        }
    }
}
