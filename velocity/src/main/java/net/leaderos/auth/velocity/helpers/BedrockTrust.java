package net.leaderos.auth.velocity.helpers;

import com.velocitypowered.api.proxy.Player;
import net.leaderos.auth.shared.Shared;
import net.leaderos.auth.shared.enums.SessionState;
import net.leaderos.auth.shared.model.response.GameSessionResponse;
import net.leaderos.auth.shared.security.BedrockLinkStore;
import net.leaderos.auth.velocity.Velocity;
import org.geysermc.floodgate.api.FloodgateApi;
import org.geysermc.floodgate.api.player.FloodgatePlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Passwordless login for Bedrock players whose account is bound to their Xbox identity (XUID),
 * with an AuthMe-style session that expires after a configurable time without any login and a
 * password login required at least every few weeks. Only Bedrock trust is affected; the panel
 * session is a separate system. The identity always comes from the Floodgate API for the player's
 * UUID; names are never trusted.
 */
public final class BedrockTrust {

    private final Velocity plugin;
    /** XUIDs of online Bedrock players whose session is live, so their logout extends it. */
    private final Map<UUID, String> liveSessions = new ConcurrentHashMap<>();
    /** Changes on every console purge; a check that overlapped a purge never logs anyone in. */
    private final AtomicLong generation = new AtomicLong();

    public BedrockTrust(Velocity plugin) {
        this.plugin = plugin;
    }

    public static boolean isFloodgateAvailable() {
        try {
            Class.forName("org.geysermc.floodgate.api.FloodgateApi");
            return Velocity.getInstance().getServer().getPluginManager().isLoaded("floodgate");
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    public static boolean isBedrockPlayer(Player player) {
        return floodgateXuid(player) != null;
    }

    public boolean isEnabled() {
        return plugin.getConfigFile().getSettings().getBedrock().isTrustXbox() && isFloodgateAvailable()
                && store() != null;
    }

    /**
     * Checks the Xbox session of a player that would otherwise need the password and extends it
     * when it is alive (one atomic update).
     *
     * @return {@link BedrockLinkStore.TrustResult#TRUSTED} when the player may skip the password
     */
    public BedrockLinkStore.TrustResult check(Player player, GameSessionResponse session) {
        if (!isEnabled() || session == null || session.getState() != SessionState.LOGIN_REQUIRED) {
            return BedrockLinkStore.TrustResult.NOT_BOUND;
        }
        String xuid = floodgateXuid(player);
        if (xuid == null) {
            return BedrockLinkStore.TrustResult.NOT_BOUND;
        }
        long checkedIn = generation.get();
        BedrockLinkStore.TrustResult result = store().trust(player.getUsername(), xuid, policy(),
                System.currentTimeMillis());
        if (result == BedrockLinkStore.TrustResult.TRUSTED && checkedIn != generation.get()) {
            result = BedrockLinkStore.TrustResult.NOT_BOUND;
        }
        Shared.getDebugAPI().send("Bedrock session of " + player.getUsername() + ": " + result, false);
        if (result == BedrockLinkStore.TrustResult.TRUSTED) {
            liveSessions.put(player.getUniqueId(), xuid);
        }
        return result;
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
            liveSessions.clear();
        }
    }

    /**
     * Logout: a live session counts from the time the player was last online.
     */
    public void onDisconnect(Player player) {
        String xuid = liveSessions.remove(player.getUniqueId());
        if (xuid == null || !isEnabled()) {
            return;
        }
        String name = player.getUsername();
        BedrockLinkStore store = store();
        BedrockLinkStore.Policy policy = policy();
        plugin.getServer().getScheduler().buildTask(plugin,
                () -> store.touch(name, xuid, policy, System.currentTimeMillis())).schedule();
    }

    /**
     * Binds the account to the player's XUID after a password (and TFA) verified login or a registration.
     */
    public void rememberVerified(Player player) {
        if (!isEnabled()) {
            return;
        }
        String xuid = floodgateXuid(player);
        if (xuid == null) {
            return;
        }
        String name = player.getUsername();
        UUID uuid = player.getUniqueId();
        BedrockLinkStore store = store();
        plugin.getServer().getScheduler().buildTask(plugin, () -> {
            BedrockLinkStore.BindResult result = store.bind(name, xuid, System.currentTimeMillis());
            if (result == BedrockLinkStore.BindResult.BOUND || result == BedrockLinkStore.BindResult.REFRESHED) {
                liveSessions.put(uuid, xuid);
            }
            if (result == BedrockLinkStore.BindResult.CONFLICT) {
                plugin.getLogger().warn(name + " logged in with its password from an Xbox account that is not the "
                        + "one bound to it; passwordless Bedrock login stays with the original Xbox account. Use "
                        + "/leaderosauth unlinkbedrock " + name + " if the owner changed Xbox accounts.");
            } else if (result == BedrockLinkStore.BindResult.BOUND) {
                ChatUtil.sendConsoleInfo(name + " is now bound to its Xbox account for Bedrock logins.");
            }
        }).schedule();
    }

    private BedrockLinkStore store() {
        return plugin.getDatabase() == null ? null : plugin.getDatabase().getBedrockLinkStore();
    }

    public BedrockLinkStore.Policy policy() {
        return BedrockLinkStore.Policy.ofDays(plugin.getConfigFile().getSettings().getBedrock().getTrustIdleDays(),
                plugin.getConfigFile().getSettings().getBedrock().getTrustMaxAgeDays());
    }

    /**
     * @return the XUID Floodgate verified for this player, or null for Java players
     */
    public static String floodgateXuid(Player player) {
        if (player == null || !isFloodgateAvailable()) {
            return null;
        }
        try {
            FloodgateApi api = FloodgateApi.getInstance();
            if (!api.isFloodgatePlayer(player.getUniqueId())) {
                return null;
            }
            FloodgatePlayer floodgatePlayer = api.getPlayer(player.getUniqueId());
            if (floodgatePlayer == null) {
                return null;
            }
            String xuid = floodgatePlayer.getXuid();
            return BedrockLinkStore.isValidXuid(xuid) ? xuid : null;
        } catch (Exception | LinkageError unavailable) {
            return null;
        }
    }
}
