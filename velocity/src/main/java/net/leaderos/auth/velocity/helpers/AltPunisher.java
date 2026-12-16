package net.leaderos.auth.velocity.helpers;

import com.velocitypowered.api.proxy.Player;
import net.leaderos.auth.shared.security.AltGuardPolicy;
import net.leaderos.auth.velocity.Velocity;
import net.leaderos.auth.velocity.configuration.Config;

import java.util.Locale;

public class AltPunisher {
    private final Velocity plugin;

    public AltPunisher(Velocity plugin) {
        this.plugin = plugin;
    }

    public void punish(Player player) {
        plugin.getServer().getScheduler().buildTask(plugin, () -> {
            Config.Settings.AltGuard.Ban config = plugin.getConfigFile().getSettings().getAltGuard().getBan();
            String provider = config.getProvider() == null ? "AUTH" : config.getProvider().trim().toUpperCase(Locale.ROOT);
            if (provider.equals("AUTO")) {
                provider = plugin.getServer().getPluginManager().isLoaded("litebans") ? "LITEBANS" : "AUTH";
            }
            if (!provider.equals("LITEBANS") && !provider.equals("COMMAND")) {
                provider = "AUTH";
            }
            String name = player.getUsername();
            if (!provider.equals("AUTH") && !AltGuardPolicy.isSafeCommandName(name)) {
                provider = "AUTH";
            }
            String duration = config.getDuration();
            long millis = AltGuardPolicy.parseDurationMillis(duration);
            if (millis < 0) {
                plugin.getLogger().warn("Alt guard: invalid ban duration; using permanent.");
                millis = 0;
            }
            String token = millis == 0 ? "" : duration.trim();
            String reason = AltGuardPolicy.sanitizeReason(config.getReason());
            if (provider.equals("AUTH")) {
                boolean stored = plugin.getDatabase() != null && plugin.getDatabase().ban(name, reason, millis);
                if (!stored) {
                    plugin.getLogger().warn("Alt guard: could not store punishment.");
                    player.disconnect(ChatUtil.color(plugin.getLangFile().getMessages().getAltGuard().getDenied()));
                    return;
                }
                long now = System.currentTimeMillis();
                long until = millis == 0 ? 0 : now + millis;
                player.disconnect(new AltAccountManager(plugin).banScreen(reason, until));
            } else {
                String command;
                if (provider.equals("LITEBANS")) {
                    command = "ban " + name + " -s " + (token.isEmpty() ? "" : token + " ") + reason;
                } else {
                    command = config.getCommand().replace("{player}", name).replace("{reason}", reason)
                            .replace("{duration}", token);
                }
                plugin.getServer().getCommandManager().executeAsync(plugin.getServer().getConsoleCommandSource(), command);
                player.disconnect(ChatUtil.color(plugin.getLangFile().getMessages().getAltGuard().getDenied()));
            }
            String logName = name == null ? "" : name.replaceAll("[\\p{Cntrl}]", "?");
            plugin.getLogger().info("Alt guard: " + logName + " punished with " + provider + ".");
        }).schedule();
    }
}
