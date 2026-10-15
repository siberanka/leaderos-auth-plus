package net.leaderos.auth.bungee.listener;

import net.leaderos.auth.bungee.Bungee;
import net.leaderos.auth.bungee.configuration.Config;
import net.leaderos.auth.shared.Shared;
import net.leaderos.auth.shared.enums.SessionState;
import net.leaderos.auth.shared.helpers.AuthUtil;
import net.leaderos.auth.shared.helpers.UserAgentUtil;
import net.leaderos.auth.shared.model.response.GameSessionResponse;
import net.leaderos.auth.shared.security.BedrockLinkStore;
import net.md_5.bungee.api.connection.PendingConnection;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.event.LoginEvent;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.event.EventHandler;
import net.md_5.bungee.event.EventPriority;
import org.geysermc.floodgate.api.FloodgateApi;
import org.geysermc.floodgate.api.player.FloodgatePlayer;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Proxy-side session awareness. While a player logs in to the proxy, the LeaderOS panel is asked for
 * the player's game session with the same name, IP and user agent the auth server uses. If the panel
 * reports a valid session - or, with bedrock.trust-xbox, the player is a Floodgate player whose XUID
 * is bound to the account - the player is marked authenticated before its first server is chosen,
 * so it goes where it asked to instead of the auth server. The panel keeps the last word; any error
 * or timeout falls back to the auth server.
 */
public class SessionListener implements Listener {

    /** A decision must be used by the first server connection right after the login. */
    private static final long DECISION_TTL_MILLIS = 60_000L;
    private static final int MAX_DECISIONS = 100_000;

    private final Bungee plugin;
    private final Map<UUID, Decision> decisions = new ConcurrentHashMap<>();

    public SessionListener(Bungee plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onLogin(LoginEvent event) {
        PendingConnection connection = event.getConnection();
        if (connection.getUniqueId() != null) {
            decisions.remove(connection.getUniqueId());
        }
        if (event.isCancelled() || !isConfigured() || connection.getUniqueId() == null
                || connection.getAddress() == null || decisions.size() >= MAX_DECISIONS) {
            return;
        }

        String name = connection.getName();
        UUID uniqueId = connection.getUniqueId();
        String ip = connection.getAddress().getAddress().getHostAddress();
        Config.Settings settings = plugin.getConfigFile().getSettings();

        event.registerIntent(plugin);
        plugin.getProxy().getScheduler().runAsync(plugin, () -> {
            try {
                GameSessionResponse session = AuthUtil.checkGameSession(name, ip,
                        UserAgentUtil.generateUserAgent(false))
                        .get(settings.getSessionCheckTimeoutMillis(), TimeUnit.MILLISECONDS);
                if (!session.isStatus() || session.getState() == null
                        || (session.getUsername() != null && !session.getUsername().equals(name))) {
                    return;
                }
                if (session.getState() == SessionState.HAS_SESSION && settings.isSession()) {
                    decisions.put(uniqueId, new Decision(name, true, null, System.currentTimeMillis()));
                } else if (session.getState() == SessionState.LOGIN_REQUIRED && plugin.getBedrockDatabase() != null) {
                    // Bedrock only: check and extend the Xbox session in one atomic update.
                    String xuid = floodgateXuid(uniqueId);
                    if (xuid != null) {
                        BedrockLinkStore.TrustResult result = plugin.getBedrockDatabase().getStore().trust(name, xuid,
                                bedrockPolicy(), System.currentTimeMillis());
                        Shared.getDebugAPI().send("Bedrock session of " + name + ": " + result, false);
                        if (result == BedrockLinkStore.TrustResult.TRUSTED) {
                            decisions.put(uniqueId, new Decision(name, false, xuid, System.currentTimeMillis()));
                        }
                    }
                }
            } catch (Exception failure) {
                // Timeouts and panel errors leave the decision to the auth server.
                Shared.getDebugAPI().send("Proxy session check for " + name + " failed: " + failure, false);
            } finally {
                event.completeIntent(plugin);
            }
        });
    }

    /**
     * Applies the login decision of a player at its first server connection.
     *
     * @return true when the player was marked authenticated
     */
    public boolean applyFirstConnection(ProxiedPlayer player) {
        Decision decision = decisions.remove(player.getUniqueId());
        if (decision == null || !decision.name.equals(player.getName())
                || System.currentTimeMillis() - decision.created > DECISION_TTL_MILLIS) {
            return false;
        }
        if (decision.sessionValid) {
            plugin.setAuthenticated(player, true);
            Shared.getDebugAPI().send(player.getName() + " has a valid panel session; skipping the auth server.",
                    false);
            return true;
        }
        if (decision.xuid != null && decision.xuid.equals(floodgateXuid(player.getUniqueId()))) {
            plugin.setAuthenticated(player, true);
            plugin.getLogger().info(player.getName() + " logged in with the Xbox account bound to it; skipping the "
                    + "auth server.");
            return true;
        }
        return false;
    }

    public void forget(UUID player) {
        if (player != null) {
            decisions.remove(player);
        }
    }

    /**
     * The player left the network: an authenticated Bedrock player's live Xbox session counts from
     * now. Expired sessions are never revived (the update is conditional).
     */
    public void onDisconnect(ProxiedPlayer player) {
        if (plugin.getBedrockDatabase() == null || !plugin.isAuthenticated(player)) {
            return;
        }
        String xuid = floodgateXuid(player.getUniqueId());
        if (xuid == null) {
            return;
        }
        String name = player.getName();
        BedrockLinkStore store = plugin.getBedrockDatabase().getStore();
        BedrockLinkStore.Policy policy = bedrockPolicy();
        plugin.getProxy().getScheduler().runAsync(plugin,
                () -> store.touch(name, xuid, policy, System.currentTimeMillis()));
    }

    private BedrockLinkStore.Policy bedrockPolicy() {
        Config.Settings.Bedrock bedrock = plugin.getConfigFile().getSettings().getBedrock();
        return BedrockLinkStore.Policy.ofDays(bedrock.getTrustIdleDays(), bedrock.getTrustMaxAgeDays());
    }

    public void sweep(long now) {
        Iterator<Decision> iterator = decisions.values().iterator();
        while (iterator.hasNext()) {
            if (now - iterator.next().created > DECISION_TTL_MILLIS) {
                iterator.remove();
            }
        }
    }

    private boolean isConfigured() {
        Config.Settings settings = plugin.getConfigFile().getSettings();
        String url = settings.getUrl();
        String apiKey = settings.getApiKey();
        return (settings.isSession() || plugin.getBedrockDatabase() != null)
                && url != null && !url.isEmpty() && !"https://yourwebsite.com".equals(url)
                && apiKey != null && !apiKey.isEmpty() && !"YOUR_API_KEY".equals(apiKey);
    }

    /**
     * @return the XUID Floodgate verified for this connection, or null for Java players
     */
    private String floodgateXuid(UUID uniqueId) {
        if (uniqueId == null || plugin.getProxy().getPluginManager().getPlugin("floodgate") == null) {
            return null;
        }
        try {
            FloodgateApi api = FloodgateApi.getInstance();
            if (!api.isFloodgatePlayer(uniqueId)) {
                return null;
            }
            FloodgatePlayer floodgatePlayer = api.getPlayer(uniqueId);
            String xuid = floodgatePlayer == null ? null : floodgatePlayer.getXuid();
            return BedrockLinkStore.isValidXuid(xuid) ? xuid : null;
        } catch (Exception | LinkageError unavailable) {
            return null;
        }
    }

    private static final class Decision {
        private final String name;
        private final boolean sessionValid;
        /** XUID whose Xbox session was confirmed and extended at login. */
        private final String xuid;
        private final long created;

        private Decision(String name, boolean sessionValid, String xuid, long created) {
            this.name = name;
            this.sessionValid = sessionValid;
            this.xuid = xuid;
            this.created = created;
        }
    }
}
