package net.leaderos.auth.bukkit.helpers;

import net.leaderos.auth.bukkit.Bukkit;
import net.leaderos.auth.bukkit.configuration.Language;
import net.leaderos.auth.bukkit.configuration.Config;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.metadata.MetadataValue;
import net.leaderos.auth.shared.security.RegistrationDecision;
import net.leaderos.auth.shared.security.AltGuardPolicy;
import net.leaderos.auth.shared.security.AuthBanStore;

import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

public class AltAccountManager {

    private final Bukkit plugin;
    private final DiscordWebhook webhook;
    private boolean superVanishEnabled = false;

    public AltAccountManager(Bukkit plugin) {
        this.plugin = plugin;
        this.webhook = new DiscordWebhook(plugin);
        this.superVanishEnabled = plugin.getServer().getPluginManager().getPlugin("SuperVanish") != null
                || plugin.getServer().getPluginManager().getPlugin("PremiumVanish") != null;
    }

    /**
     * Called after successful login or register.
     * Records the player's IP and checks for alt accounts.
     * Respects the leaderos.auth.alt.exempt permission.
     */
    public void processPlayerRecord(Player player, String ip) {
        if (ip == null || ip.isEmpty())
            return;

        if (plugin.getDatabase() == null) {
            return;
        }

        if (!plugin.getConfigFile().getSettings().getRegisterLimit().isEnabled()
                && !plugin.getConfigFile().getSettings().getAltTracker().isEnabled()) {
            // No address history is kept, but the account is still marked as admitted (name only), so turning
            // the alt guard on later never treats a long-time player as a new account.
            final String admittedName = player.getName();
            plugin.getFoliaLib().getScheduler().runAsync((task) -> plugin.getDatabase().allowAltAccount(admittedName));
            return;
        }

        final String uuid = player.getUniqueId().toString();
        final String name = player.getName();
        final boolean notificationsEnabled = plugin.getConfigFile().getSettings().getAltTracker().isEnabled()
                && !player.hasPermission("leaderos.auth.alt.exempt");

        plugin.getFoliaLib().getScheduler().runAsync((task) -> {
            // Security history must never depend on notification settings or bypass
            // permissions. This link is what stops IP rotation from resetting the limit.
            plugin.getDatabase().recordAuthenticatedAccount(uuid, name, ip);

            if (!notificationsEnabled) {
                return;
            }
            notifyAlts(player, ip, uuid, name);
        });
    }

    private void notifyAlts(Player player, String ip, String uuid, String name) {
            plugin.getDatabase().addOrUpdatePlayer(uuid, name);
            plugin.getDatabase().addOrUpdateIp(ip, uuid);

            List<String> accounts = plugin.getDatabase().getSecurityNetworkAccountNames(ip, name);
            if (!accounts.isEmpty()) {
                Language.Messages.Alt altConfig = plugin.getLangFile().getMessages().getAlt();

                // Format alt list using configurable format and separator
                String listFormat = altConfig.getJoinPlayerList();
                String separator = altConfig.getJoinPlayerSeparator();

                String formattedAlts = accounts.stream()
                        .map(acc -> listFormat.replace("{player}", acc))
                        .collect(Collectors.joining(separator));

                // Build notification string: prefix + joinPlayer + formattedAlts
                String notifyStr = altConfig.getJoinPlayerPrefix()
                        + altConfig.getJoinPlayer().replace("{player}", name)
                        + formattedAlts;

                // Build content for Discord (clean, no color codes)
                String cleanNotify = ChatColor.stripColor(
                        ChatColor.translateAlternateColorCodes('&', notifyStr));

                // Fire Discord webhook
                webhook.sendAltMessage(cleanNotify, player);

                // Back to main thread for notifying online players
                plugin.getFoliaLib().getScheduler().runNextTick((notifyTask) -> {
                    String coloredMsg = ChatColor.translateAlternateColorCodes('&', notifyStr);

                    // Log to console
                    plugin.getLogger().info(ChatColor.stripColor(coloredMsg));

                    // Notify online players with permission
                    for (Player p : plugin.getServer().getOnlinePlayers()) {
                        if (p.hasPermission("leaderos.auth.alt.notify")) {
                            if (p.hasPermission("leaderos.auth.alt.notify.seevanished") || !isVanished(player, p)) {
                                p.sendMessage(coloredMsg);
                            }
                        }
                    }
                });
            }
    }

    public void admitThen(Player player, String ip, Runnable onAllowed) {
        Config.Settings.AltGuard config = plugin.getConfigFile().getSettings().getAltGuard();
        if (!config.isEnabled()) {
            processPlayerRecord(player, ip);
            plugin.getFoliaLib().getScheduler().runAtEntity(player, task -> {
                if (player.isOnline()) {
                    onAllowed.run();
                }
            });
            return;
        }
        plugin.getFoliaLib().getScheduler().runAtEntity(player, ownerTask -> {
        boolean exempt = player.hasPermission("leaderos.auth.alt.exempt");
        boolean notificationsEnabled = plugin.getConfigFile().getSettings().getAltTracker().isEnabled() && !exempt;
        String uuid = player.getUniqueId().toString();
        String name = player.getName();
        AltGuardPolicy policy = config.toPolicy();
        plugin.getFoliaLib().getScheduler().runAsync(task -> {
            AltGuardPolicy.Admission admission;
            if (plugin.getDatabase() == null) {
                admission = AltGuardPolicy.Admission.error();
            } else if (exempt) {
                admission = plugin.getDatabase().recordExemptAccount(uuid, name, ip)
                        ? AltGuardPolicy.Admission.decided(AltGuardPolicy.Action.NONE, null, true)
                        : AltGuardPolicy.Admission.error();
            } else {
                admission = plugin.getDatabase().admitAuthenticated(uuid, name, ip, policy);
            }
            if (admission.isError()) {
                plugin.getLogger().warning("Alt guard: admission could not be evaluated.");
            }
            if (admission.getView() != null && admission.getView().isTruncated()) {
                plugin.getLogger().warning("Alt guard: network evaluation reached its row limit.");
            }
            plugin.getFoliaLib().getScheduler().runAtEntity(player, entityTask -> {
                if (!player.isOnline()) {
                    return;
                }
                if (admission.isError()) {
                    onAllowed.run();
                    return;
                }
                AltGuardPolicy.Action action = admission.getAction();
                if (!action.records() && policy.isMonitor()) {
                    // A DENY was normally logged at login already; a merge can also appear here when the network
                    // changed between login and authentication.
                    if (action != AltGuardPolicy.Action.DENY
                        || admission.getReason() == AltGuardPolicy.Reason.MERGE_OVER_LIMIT) {
                        plugin.getLogger().info("Alt guard (monitor): " + name + " would be " + action
                                + (admission.getView() == null ? "" : " (rank " + admission.getView().getRank() + ", "
                                + admission.getReason() + ")") + ".");
                    }
                    onAllowed.run();
                    return;
                }
                if (action == AltGuardPolicy.Action.DENY || action == AltGuardPolicy.Action.KICK) {
                    player.kickPlayer(ChatUtil.color(plugin.getLangFile().getMessages().getAltGuard().getDenied()));
                    return;
                }
                if (action == AltGuardPolicy.Action.BAN) {
                    new AltPunisher(plugin).punish(player);
                    return;
                }
                if (notificationsEnabled) {
                    plugin.getFoliaLib().getScheduler().runAsync(notifyTask -> notifyAlts(player, ip, uuid, name));
                }
                Language.Messages.AltGuard messages = plugin.getLangFile().getMessages().getAltGuard();
                if (action == AltGuardPolicy.Action.TITLE) {
                    TitleUtil.sendTitle(player, ChatUtil.color(messages.getTitleTop()),
                            ChatUtil.color(messages.getTitleBottom()), 0, 100, 0);
                }
                if (action == AltGuardPolicy.Action.WARN || action == AltGuardPolicy.Action.TITLE) {
                    player.sendMessage(ChatUtil.color(messages.getWarning()));
                }
                onAllowed.run();
            });
        });
        });
    }

    public String checkPreLogin(String name, String ip) {
        if (plugin.getDatabase() == null) {
            return null;
        }
        AuthBanStore.Ban ban = plugin.getDatabase().findActiveBan(name);
        if (ban != null) {
            return banScreen(ban.getReason(), ban.getExpiresAt());
        }
        AltGuardPolicy policy = plugin.getConfigFile().getSettings().getAltGuard().toPolicy();
        if (!policy.isEnabled() || policy.isExempt(name)) {
            return null;
        }
        // Every DENY (new account at the limit, merge or rank over the limit) is refused here, before the player
        // can register. KICK and BAN wait for authentication, so nobody is punished by typing a name.
        AltGuardPolicy.View view = plugin.getDatabase().evaluateAltNetwork(ip, name, policy);
        if (view == null) {
            plugin.getLogger().warning("Alt guard: pre-login evaluation failed.");
            return null;
        }
        if (view.isTruncated()) {
            plugin.getLogger().warning("Alt guard: network evaluation reached its row limit.");
        }
        AltGuardPolicy.Verdict verdict = policy.judge(view);
        if (verdict.getAction() == AltGuardPolicy.Action.DENY) {
            if (policy.isMonitor()) {
                plugin.getLogger().info("Alt guard (monitor): " + name + " would be refused at login (rank "
                        + view.getRank() + ", " + verdict.getReason() + ").");
                return null;
            }
            return ChatUtil.color(plugin.getLangFile().getMessages().getAltGuard().getDenied());
        }
        return null;
    }

    String banScreen(String reason, long expiresAt) {
        String until = expiresAt == 0 ? "permanent" : Instant.ofEpochMilli(expiresAt).toString();
        String screen = plugin.getLangFile().getMessages().getAltGuard().getBanScreen();
        return ChatUtil.color(screen.replace("{reason}", reason).replace("{until}", until));
    }

    /**
     * Checks if a player is vanished. Supports PremiumVanish/SuperVanish
     * via VanishAPI, and falls back to metadata check.
     */
    private boolean isVanished(Player player, Player recipient) {
        if (player == null)
            return false;

        if (superVanishEnabled) {
            try {
                Class<?> vanishApiClass = Class.forName("de.myzelyam.api.vanish.VanishAPI");
                Object result = vanishApiClass.getMethod("canSee", Player.class, Player.class)
                        .invoke(null, recipient, player);
                if (result instanceof Boolean) {
                    return !((Boolean) result); // !canSee = vanished
                }
            } catch (Exception ignored) {
                // Fall through to metadata check
            }
        }

        // Fallback: standard metadata check
        for (MetadataValue meta : player.getMetadata("vanished")) {
            if (meta.asBoolean()) {
                return true;
            }
        }

        return false;
    }

    public RegistrationDecision reserveRegistration(String ip, String playerName) {
        Config.Settings.RegisterLimit limit = plugin.getConfigFile().getSettings().getRegisterLimit();
        if (!limit.isEnabled()) {
            return RegistrationDecision.allowed(null, 0, java.util.Collections.emptyList());
        }
        if (plugin.getDatabase() == null) {
            return RegistrationDecision.denied(RegistrationDecision.Status.SECURITY_ERROR, 0,
                    java.util.Collections.emptyList());
        }
        return plugin.getDatabase().reserveRegistration(ip, playerName,
                limit.getMaxAccountsPerIp(), limit.getReservationTimeoutSeconds());
    }

    public boolean completeRegistration(String token, Player player, String ip) {
        return completeRegistration(token, player.getUniqueId(), player.getName(), ip);
    }

    public boolean completeRegistration(String token, java.util.UUID uuid, String name, String ip) {
        if (token == null && !plugin.getConfigFile().getSettings().getAltTracker().isEnabled()) {
            return true;
        }
        if (plugin.getDatabase() == null) {
            return false;
        }
        if (token == null) {
            return plugin.getDatabase().recordRegisteredAccount(
                    uuid.toString(), name, ip);
        }
        return plugin.getDatabase().commitRegistration(token,
                uuid.toString(), name, ip);
    }

    public void cancelRegistration(String token) {
        if (plugin.getDatabase() != null) {
            plugin.getDatabase().releaseRegistration(token);
        }
    }

    public DiscordWebhook getWebhook() {
        return webhook;
    }
}
