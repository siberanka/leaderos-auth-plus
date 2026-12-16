package net.leaderos.auth.bukkit.helpers;

import net.leaderos.auth.bukkit.Bukkit;
import net.leaderos.auth.bukkit.configuration.Config;
import net.leaderos.auth.shared.security.AltGuardPolicy;
import org.bukkit.entity.Player;

import java.util.Locale;

public class AltPunisher {
    private final Bukkit plugin;

    public AltPunisher(Bukkit plugin) {
        this.plugin = plugin;
    }

    public void punish(Player player) {
        String name = player.getName();
        Config.Settings.AltGuard.Ban config = plugin.getConfigFile().getSettings().getAltGuard().getBan();
        String provider = config.getProvider() == null ? "AUTH" : config.getProvider().trim().toUpperCase(Locale.ROOT);
        if (provider.equals("AUTO")) {
            if (plugin.getServer().getPluginManager().isPluginEnabled("LiteBans")) {
                provider = "LITEBANS";
            } else if (plugin.getServer().getPluginManager().isPluginEnabled("AdvancedBan")) {
                provider = "ADVANCEDBAN";
            } else {
                provider = "AUTH";
            }
        }
        if (!provider.equals("LITEBANS") && !provider.equals("ADVANCEDBAN") && !provider.equals("COMMAND")) {
            provider = "AUTH";
        }
        if (!provider.equals("AUTH") && !AltGuardPolicy.isSafeCommandName(name)) {
            provider = "AUTH";
        }
        String duration = config.getDuration();
        long millis = AltGuardPolicy.parseDurationMillis(duration);
        if (millis < 0) {
            plugin.getLogger().warning("Alt guard: invalid ban duration; using permanent.");
            millis = 0;
        }
        String token = millis == 0 ? "" : duration.trim();
        String reason = AltGuardPolicy.sanitizeReason(config.getReason());
        String selectedProvider = provider;
        long banMillis = millis;
        plugin.getFoliaLib().getScheduler().runAsync(task -> {
            String screen = ChatUtil.color(plugin.getLangFile().getMessages().getAltGuard().getDenied());
            if (selectedProvider.equals("AUTH")) {
                boolean stored = plugin.getDatabase() != null && plugin.getDatabase().ban(name, reason, banMillis);
                if (!stored) {
                    plugin.getLogger().warning("Alt guard: could not store punishment.");
                } else {
                    long until = banMillis == 0 ? 0 : System.currentTimeMillis() + banMillis;
                    screen = new AltAccountManager(plugin).banScreen(reason, until);
                }
            } else {
                String command;
                if (selectedProvider.equals("LITEBANS")) {
                    command = "litebans:ban " + name + " -s " + (token.isEmpty() ? "" : token + " ") + reason;
                } else if (selectedProvider.equals("ADVANCEDBAN")) {
                    command = token.isEmpty() ? "advancedban:ban -s " + name + " " + reason
                            : "advancedban:tempban -s " + name + " " + token + " " + reason;
                } else {
                    command = config.getCommand().replace("{player}", name).replace("{reason}", reason)
                            .replace("{duration}", token);
                }
                plugin.getFoliaLib().getScheduler().runNextTick(commandTask -> org.bukkit.Bukkit.dispatchCommand(
                        org.bukkit.Bukkit.getConsoleSender(), command));
            }
            String kickScreen = screen;
            plugin.getFoliaLib().getScheduler().runAtEntity(player, entityTask -> {
                if (player.isOnline()) {
                    player.kickPlayer(kickScreen);
                }
            });
            String logName = name == null ? "" : name.replaceAll("[\\p{Cntrl}]", "?");
            plugin.getLogger().info("Alt guard: " + logName + " punished with " + selectedProvider + ".");
        });
    }
}
