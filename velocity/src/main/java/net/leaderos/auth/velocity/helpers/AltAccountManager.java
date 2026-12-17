package net.leaderos.auth.velocity.helpers;

import com.velocitypowered.api.proxy.Player;
import net.leaderos.auth.velocity.Velocity;
import net.leaderos.auth.velocity.configuration.Language;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import net.leaderos.auth.shared.security.AltGuardPolicy;
import net.leaderos.auth.shared.security.AuthBanStore;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import net.leaderos.auth.shared.security.RegistrationDecision;
import net.leaderos.auth.velocity.configuration.Config;

public class AltAccountManager {

    private final Velocity plugin;
    private final DiscordWebhook webhook;

    public AltAccountManager(Velocity plugin) {
        this.plugin = plugin;
        this.webhook = new DiscordWebhook(plugin);
    }

    /**
     * Called after successful login or register.
     * Records the player's IP and checks for alt accounts.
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
            final String admittedName = player.getUsername();
            plugin.getServer().getScheduler().buildTask(plugin, () -> plugin.getDatabase().allowAltAccount(admittedName)).schedule();
            return;
        }

        final String uuid = player.getUniqueId().toString();
        final String name = player.getUsername();
        final boolean notificationsEnabled = plugin.getConfigFile().getSettings().getAltTracker().isEnabled()
                && !player.hasPermission("leaderos.auth.alt.exempt");

        plugin.getServer().getScheduler().buildTask(plugin, () -> {
            plugin.getDatabase().recordAuthenticatedAccount(uuid, name, ip);

            if (!notificationsEnabled) {
                return;
            }
            notifyAlts(player, ip);
        }).schedule();
    }

    private void notifyAlts(Player player, String ip) {
            String uuid = player.getUniqueId().toString();
            String name = player.getUsername();
            plugin.getDatabase().addOrUpdatePlayer(uuid, name);
            plugin.getDatabase().addOrUpdateIp(ip, uuid);

            // Check for alts
            List<String> accounts = plugin.getDatabase().getSecurityNetworkAccountNames(ip, name);
            if (!accounts.isEmpty()) {
                Language.Messages.Alt altConfig = plugin.getLangFile().getMessages().getAlt();

                String listFormat = altConfig.getJoinPlayerList();
                String separator = altConfig.getJoinPlayerSeparator();

                String formattedAlts = accounts.stream()
                        .map(acc -> listFormat.replace("{player}", acc))
                        .collect(Collectors.joining(separator));

                String notifyStr = altConfig.getJoinPlayerPrefix()
                        + altConfig.getJoinPlayer().replace("{player}", name)
                        + formattedAlts;

                // Strip color codes for Discord
                String cleanNotify = stripColorCodes(notifyStr);

                // Fire Discord webhook
                webhook.sendAltMessage(cleanNotify, player);

                // Log to console
                plugin.getLogger().info(stripColorCodes(notifyStr));

                // Notify online players with permission
                for (Player p : plugin.getServer().getAllPlayers()) {
                    if (p.hasPermission("leaderos.auth.alt.notify")) {
                        p.sendMessage(ChatUtil.color(notifyStr));
                    }
                }
            }
    }

    public void admitThen(Player player, String ip, Runnable onAllowed) {
        Config.Settings.AltGuard config = plugin.getConfigFile().getSettings().getAltGuard();
        if (!config.isEnabled()) {
            processPlayerRecord(player, ip);
            onAllowed.run();
            return;
        }
        boolean exempt = player.hasPermission("leaderos.auth.alt.exempt");
        boolean notificationsEnabled = plugin.getConfigFile().getSettings().getAltTracker().isEnabled() && !exempt;
        String uuid = player.getUniqueId().toString();
        String name = player.getUsername();
        AltGuardPolicy policy = config.toPolicy();
        plugin.getServer().getScheduler().buildTask(plugin, () -> {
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
                plugin.getLogger().warn("Alt guard: admission could not be evaluated.");
                onAllowed.run();
                return;
            }
            if (admission.getView() != null && admission.getView().isTruncated()) {
                plugin.getLogger().warn("Alt guard: network evaluation reached its row limit.");
            }
            AltGuardPolicy.Action action = admission.getAction();
            if (!action.records() && policy.isMonitor()) {
                // A DENY was normally logged at login already; a merge can also appear here when the network
                    // changed between login and authentication.
                if (action != AltGuardPolicy.Action.DENY
                        || admission.getReason() == AltGuardPolicy.Reason.MERGE_OVER_LIMIT) {
                    plugin.getLogger().info("Alt guard (monitor): " + player.getUsername() + " would be " + action
                            + (admission.getView() == null ? "" : " (rank " + admission.getView().getRank() + ", "
                                + admission.getReason() + ")") + ".");
                }
                onAllowed.run();
                return;
            }
            if (action == AltGuardPolicy.Action.DENY || action == AltGuardPolicy.Action.KICK) {
                player.disconnect(ChatUtil.color(plugin.getLangFile().getMessages().getAltGuard().getDenied()));
                return;
            }
            if (action == AltGuardPolicy.Action.BAN) {
                new AltPunisher(plugin).punish(player);
                return;
            }
            if (notificationsEnabled) {
                notifyAlts(player, ip);
            }
            Language.Messages.AltGuard messages = plugin.getLangFile().getMessages().getAltGuard();
            if (action == AltGuardPolicy.Action.TITLE) {
                player.showTitle(Title.title(ChatUtil.color(messages.getTitleTop()), ChatUtil.color(messages.getTitleBottom()),
                        Title.Times.times(Duration.ZERO, Duration.ofSeconds(5), Duration.ZERO)));
            }
            if (action == AltGuardPolicy.Action.WARN || action == AltGuardPolicy.Action.TITLE) {
                player.sendMessage(ChatUtil.color(messages.getWarning()));
            }
            onAllowed.run();
        }).schedule();
    }

    public boolean checkPreLogin(String name, String ip, Consumer<Component> deny) {
        if (plugin.getDatabase() == null) {
            return true;
        }
        AuthBanStore.Ban ban = plugin.getDatabase().findActiveBan(name);
        if (ban != null) {
            deny.accept(banScreen(ban.getReason(), ban.getExpiresAt()));
            return false;
        }
        AltGuardPolicy policy = plugin.getConfigFile().getSettings().getAltGuard().toPolicy();
        if (!policy.isEnabled() || policy.isExempt(name)) {
            return true;
        }
        // Every DENY (new account at the limit, merge or rank over the limit) is refused here, before the player
        // can register. KICK and BAN wait for authentication, so nobody is punished by typing a name.
        AltGuardPolicy.View view = plugin.getDatabase().evaluateAltNetwork(ip, name, policy);
        if (view == null) {
            plugin.getLogger().warn("Alt guard: pre-login evaluation failed.");
            return true;
        }
        if (view.isTruncated()) {
            plugin.getLogger().warn("Alt guard: network evaluation reached its row limit.");
        }
        AltGuardPolicy.Verdict verdict = policy.judge(view);
        if (verdict.getAction() == AltGuardPolicy.Action.DENY) {
            if (policy.isMonitor()) {
                plugin.getLogger().info("Alt guard (monitor): " + name + " would be refused at login (rank "
                        + view.getRank() + ", " + verdict.getReason() + ").");
                return true;
            }
            deny.accept(ChatUtil.color(plugin.getLangFile().getMessages().getAltGuard().getDenied()));
            return false;
        }
        return true;
    }

    Component banScreen(String reason, long expiresAt) {
        String until = expiresAt == 0 ? "permanent" : Instant.ofEpochMilli(expiresAt).toString();
        String screen = plugin.getLangFile().getMessages().getAltGuard().getBanScreen();
        return ChatUtil.color(screen.replace("{reason}", reason).replace("{until}", until));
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
        if (token == null && !plugin.getConfigFile().getSettings().getAltTracker().isEnabled()) {
            return true;
        }
        if (plugin.getDatabase() == null) {
            return false;
        }
        if (token == null) {
            return plugin.getDatabase().recordRegisteredAccount(
                    player.getUniqueId().toString(), player.getUsername(), ip);
        }
        return plugin.getDatabase().commitRegistration(token,
                player.getUniqueId().toString(), player.getUsername(), ip);
    }

    public void cancelRegistration(String token) {
        if (plugin.getDatabase() != null) {
            plugin.getDatabase().releaseRegistration(token);
        }
    }

    private String stripColorCodes(String text) {
        if (text == null)
            return "";
        return text.replaceAll("&[0-9a-fk-or]", "").replaceAll("§[0-9a-fk-or]", "");
    }

    public DiscordWebhook getWebhook() {
        return webhook;
    }
}
