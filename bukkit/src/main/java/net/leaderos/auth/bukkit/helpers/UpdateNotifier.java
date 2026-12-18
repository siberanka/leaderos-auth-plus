package net.leaderos.auth.bukkit.helpers;

import net.leaderos.auth.bukkit.Bukkit;
import net.leaderos.auth.bukkit.configuration.Config;
import net.leaderos.auth.bukkit.configuration.Language;
import net.leaderos.auth.shared.helpers.Placeholder;
import net.leaderos.auth.shared.update.HttpsFetcher;
import net.leaderos.auth.shared.update.ReleaseVersion;
import net.leaderos.auth.shared.update.UpdateChecker;
import net.leaderos.auth.shared.update.UpdateNotices;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.security.GeneralSecurityException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Checks this fork's releases at startup and every {@link #INTERVAL_HOURS} hours, then tells the console
 * and, after they have logged in, players with {@link #PERMISSION}.
 *
 * <p>Players are told only once their session is authenticated: on an offline-mode server anyone can join
 * with an operator's name, and the notice (which reveals the installed version) must not reach them before
 * the password is checked. Nothing is downloaded; the link is built locally.</p>
 */
public final class UpdateNotifier implements Listener {

    public static final String PERMISSION = "leaderos.auth.update.notify";

    static final long FIRST_CHECK_SECONDS = 10;
    static final long INTERVAL_HOURS = 12;
    /** How long a joining admin is waited for to log in (polled once a second). */
    static final int LOGIN_WAIT_SECONDS = 600;

    private final Bukkit plugin;
    private final UpdateChecker checker;
    private final UpdateNotices notices = new UpdateNotices();

    private UpdateNotifier(Bukkit plugin, UpdateChecker checker) {
        this.plugin = plugin;
        this.checker = checker;
    }

    /**
     * Registers the listener and schedules the checks.
     *
     * @return the notifier, or {@code null} if this build cannot be checked
     */
    public static UpdateNotifier start(Bukkit plugin) {
        UpdateChecker checker;
        try {
            checker = new UpdateChecker(plugin.getDescription().getVersion(), new HttpsFetcher());
        } catch (GeneralSecurityException e) {
            plugin.getLogger().warning("Update check disabled: TLS is not available (" + e.getClass().getSimpleName() + ").");
            return null;
        }
        if (checker.getCurrent() == null) {
            plugin.getLogger().info("Update check skipped: this is not a release build.");
            return null;
        }
        UpdateNotifier notifier = new UpdateNotifier(plugin, checker);
        plugin.getServer().getPluginManager().registerEvents(notifier, plugin);
        plugin.getFoliaLib().getScheduler().runTimerAsync(task -> notifier.runCheck(),
                FIRST_CHECK_SECONDS, TimeUnit.HOURS.toSeconds(INTERVAL_HOURS), TimeUnit.SECONDS);
        return notifier;
    }

    private Config.Settings.UpdateCheck settings() {
        return plugin.getConfigFile().getSettings().getUpdateCheck();
    }

    /** Runs on an async thread. */
    void runCheck() {
        if (!settings().isEnabled()) {
            return;
        }
        UpdateChecker.Result result = checker.check();
        switch (result.getStatus()) {
            case UPDATE_AVAILABLE:
                if (result.isFirstNotice()) {
                    ReleaseVersion latest = result.getLatest();
                    plugin.getFoliaLib().getScheduler().runNextTick(task -> {
                        tell(plugin.getServer().getConsoleSender(), latest);
                        if (settings().isNotifyAdmins()) {
                            for (Player player : plugin.getServer().getOnlinePlayers()) {
                                plugin.getFoliaLib().getScheduler().runAtEntity(player, t -> tellIfAllowed(player));
                            }
                        }
                    });
                }
                break;
            case FAILED:
                if (result.isFirstNotice()) {
                    plugin.getLogger().warning("Could not check for updates (" + result.getDetail()
                            + "). Retrying every " + INTERVAL_HOURS + " hours.");
                }
                break;
            default:
                break;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (checker.getAvailable() == null || !settings().isNotifyAdmins() || !player.hasPermission(PERMISSION)) {
            return;
        }
        AtomicInteger waited = new AtomicInteger();
        plugin.getFoliaLib().getScheduler().runAtEntityTimer(player, task -> {
            if (!player.isOnline() || waited.incrementAndGet() > LOGIN_WAIT_SECONDS) {
                task.cancel();
                return;
            }
            if (plugin.isAuthenticated(player)) {
                task.cancel();
                tellIfAllowed(player);
            }
        }, 20L, 20L);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        notices.forget(event.getPlayer().getUniqueId());
    }

    /** Runs on the player's thread. */
    private void tellIfAllowed(Player player) {
        ReleaseVersion latest = checker.getAvailable();
        if (latest == null || !player.isOnline() || !settings().isNotifyAdmins()
                || !plugin.isAuthenticated(player) || !player.hasPermission(PERMISSION)
                || !notices.claim(player.getUniqueId(), latest)) {
            return;
        }
        tell(player, latest);
    }

    private void tell(CommandSender target, ReleaseVersion latest) {
        Language.Messages messages = plugin.getLangFile().getMessages();
        Placeholder[] values = {
                new Placeholder("{current}", checker.getCurrent().toString()),
                new Placeholder("{latest}", latest.toString()),
                new Placeholder("{url}", UpdateChecker.releasePage(latest))
        };
        ChatUtil.sendMessage(target, ChatUtil.replacePlaceholders(messages.getUpdateAvailable(), values));
        ChatUtil.sendMessage(target, ChatUtil.replacePlaceholders(messages.getUpdateDownload(), values));
    }
}
