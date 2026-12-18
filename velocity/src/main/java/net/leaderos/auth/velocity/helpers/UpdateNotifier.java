package net.leaderos.auth.velocity.helpers;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.proxy.Player;
import net.leaderos.auth.shared.helpers.Placeholder;
import net.leaderos.auth.shared.update.HttpsFetcher;
import net.leaderos.auth.shared.update.ReleaseVersion;
import net.leaderos.auth.shared.update.UpdateChecker;
import net.leaderos.auth.shared.update.UpdateNotices;
import net.leaderos.auth.velocity.Velocity;
import net.leaderos.auth.velocity.configuration.Config;
import net.leaderos.auth.velocity.configuration.Language;

import java.security.GeneralSecurityException;
import java.util.concurrent.TimeUnit;

/**
 * Checks this fork's releases at startup and every {@link #INTERVAL_HOURS} hours, then tells the console
 * and, after they have logged in, players with {@link #PERMISSION}.
 *
 * <p>Players are told only once the proxy marks them authenticated (see
 * {@link #onAuthenticated(Player)}), never while they are still in the login limbo: anyone can join with an
 * admin's name on an offline-mode network. Nothing is downloaded; the link is built locally.</p>
 */
public final class UpdateNotifier {

    public static final String PERMISSION = "leaderos.auth.update.notify";

    static final long FIRST_CHECK_SECONDS = 10;
    static final long INTERVAL_HOURS = 12;
    /** Gives the player time to leave the limbo and reach a server before the notice is sent. */
    static final long NOTICE_DELAY_SECONDS = 3;

    private final Velocity plugin;
    private final UpdateChecker checker;
    private final UpdateNotices notices = new UpdateNotices();

    private UpdateNotifier(Velocity plugin, UpdateChecker checker) {
        this.plugin = plugin;
        this.checker = checker;
    }

    /**
     * Registers the listener and schedules the checks.
     *
     * @return the notifier, or {@code null} if this build cannot be checked
     */
    public static UpdateNotifier start(Velocity plugin) {
        String version = plugin.getServer().getPluginManager().fromInstance(plugin)
                .map(PluginContainer::getDescription)
                .flatMap(PluginDescription::getVersion)
                .orElse(null);
        UpdateChecker checker;
        try {
            checker = new UpdateChecker(version, new HttpsFetcher());
        } catch (GeneralSecurityException e) {
            plugin.getLogger().warn("Update check disabled: TLS is not available ({}).", e.getClass().getSimpleName());
            return null;
        }
        if (checker.getCurrent() == null) {
            plugin.getLogger().info("Update check skipped: this is not a release build.");
            return null;
        }
        UpdateNotifier notifier = new UpdateNotifier(plugin, checker);
        plugin.getServer().getEventManager().register(plugin, notifier);
        plugin.getServer().getScheduler().buildTask(plugin, notifier::runCheck)
                .delay(FIRST_CHECK_SECONDS, TimeUnit.SECONDS)
                .repeat(INTERVAL_HOURS, TimeUnit.HOURS)
                .schedule();
        return notifier;
    }

    private Config.Settings.UpdateCheck settings() {
        return plugin.getConfigFile().getSettings().getUpdateCheck();
    }

    /** Runs on a scheduler thread. */
    void runCheck() {
        if (!settings().isEnabled()) {
            return;
        }
        UpdateChecker.Result result = checker.check();
        switch (result.getStatus()) {
            case UPDATE_AVAILABLE:
                if (result.isFirstNotice()) {
                    tell(plugin.getServer().getConsoleCommandSource(), result.getLatest());
                    for (Player player : plugin.getServer().getAllPlayers()) {
                        tellIfAllowed(player);
                    }
                }
                break;
            case FAILED:
                if (result.isFirstNotice()) {
                    plugin.getLogger().warn("Could not check for updates ({}). Retrying every {} hours.",
                            result.getDetail(), INTERVAL_HOURS);
                }
                break;
            default:
                break;
        }
    }

    /**
     * Called when the proxy marks a connection authenticated (password, session or Xbox login).
     */
    public void onAuthenticated(Player player) {
        if (checker.getAvailable() == null || !settings().isNotifyAdmins()) {
            return;
        }
        plugin.getServer().getScheduler().buildTask(plugin, () -> tellIfAllowed(player))
                .delay(NOTICE_DELAY_SECONDS, TimeUnit.SECONDS)
                .schedule();
    }

    @Subscribe(order = PostOrder.LAST)
    public void onDisconnect(DisconnectEvent event) {
        notices.forget(event.getPlayer().getUniqueId());
    }

    private void tellIfAllowed(Player player) {
        ReleaseVersion latest = checker.getAvailable();
        if (latest == null || !player.isActive() || !settings().isNotifyAdmins()
                || !plugin.isAuthenticated(player) || !player.hasPermission(PERMISSION)
                || !notices.claim(player.getUniqueId(), latest)) {
            return;
        }
        tell(player, latest);
    }

    private void tell(CommandSource target, ReleaseVersion latest) {
        Language.Messages messages = plugin.getLangFile().getMessages();
        Placeholder[] values = {
                new Placeholder("{current}", checker.getCurrent().toString()),
                new Placeholder("{latest}", latest.toString()),
                new Placeholder("{url}", UpdateChecker.releasePage(latest))
        };
        ChatUtil.sendMessage(target, replace(messages.getUpdateAvailable(), values));
        ChatUtil.sendMessage(target, replace(messages.getUpdateDownload(), values));
    }

    private static String replace(String message, Placeholder... values) {
        for (Placeholder value : values) {
            message = message.replace(value.getKey(), value.getValue());
        }
        return message;
    }
}
