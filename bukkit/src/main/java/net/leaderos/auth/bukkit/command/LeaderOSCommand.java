package net.leaderos.auth.bukkit.command;

import dev.triumphteam.cmd.bukkit.annotation.Permission;
import dev.triumphteam.cmd.core.BaseCommand;
import dev.triumphteam.cmd.core.annotation.Command;
import dev.triumphteam.cmd.core.annotation.SubCommand;
import lombok.RequiredArgsConstructor;
import net.leaderos.auth.bukkit.Bukkit;
import net.leaderos.auth.bukkit.helpers.ChatUtil;
import net.leaderos.auth.bukkit.helpers.LocationUtil;
import net.leaderos.auth.shared.Shared;
import net.leaderos.auth.shared.helpers.Placeholder;
import net.leaderos.auth.shared.security.AltGuardPolicy;
import net.leaderos.auth.shared.security.AltGuardStaff;
import net.leaderos.auth.shared.security.BedrockLinkStore;
import net.leaderos.auth.shared.helpers.UrlUtil;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

@Command("leaderosauth")
@RequiredArgsConstructor
public class LeaderOSCommand extends BaseCommand {

    /**
     * reload command of plugin
     *
     * @param sender commandsender
     */
    @Permission("leaderos.reload")
    @SubCommand("reload")
    public void reloadCommand(CommandSender sender) {
        Bukkit.getInstance().getConfigFile().load(true);
        Bukkit.getInstance().getLangFile().load(true);

        Shared.setLink(UrlUtil.format(Bukkit.getInstance().getConfigFile().getSettings().getUrl()));
        Shared.setApiKey(Bukkit.getInstance().getConfigFile().getSettings().getApiKey());
        Bukkit.getInstance().getProxyMessenger().reload();

        ChatUtil.sendMessage(sender, Bukkit.getInstance().getLangFile().getMessages().getReload());
    }

    /**
     * Removes the Bedrock (Xbox) login trust of an account, e.g. after the owner changed Xbox accounts
     * or the password was reset.
     */
    @Permission("leaderos.bedrock.unlink")
    @SubCommand("unlinkbedrock")
    public void unlinkBedrockCommand(CommandSender sender, String playerName) {
        Bukkit plugin = Bukkit.getInstance();
        plugin.getFoliaLib().getScheduler().runAsync((task) -> {
            BedrockLinkStore store = plugin.getDatabase() == null ? null : plugin.getDatabase().getBedrockLinkStore();
            boolean removed = store != null && store.unbind(playerName);
            String message = removed ? plugin.getLangFile().getMessages().getBedrockUnlinked()
                    : plugin.getLangFile().getMessages().getBedrockNotLinked();
            ChatUtil.sendMessage(sender, ChatUtil.replacePlaceholders(message,
                    new Placeholder("{player}", playerName)));
        });
    }

    @Permission("leaderos.auth.unban")
    @SubCommand("unban")
    public void unbanCommand(CommandSender sender, String target) {
        Bukkit plugin = Bukkit.getInstance();
        if (target == null || !target.matches("[A-Za-z0-9_.*]{1,32}")) {
            ChatUtil.sendMessage(sender, plugin.getLangFile().getMessages().getAltGuard().getNotBanned());
            return;
        }
        plugin.getFoliaLib().getScheduler().runAsync((task) -> {
            boolean removed = plugin.getDatabase() != null && plugin.getDatabase().unban(target);
            String message = removed ? plugin.getLangFile().getMessages().getAltGuard().getUnbanned()
                    : plugin.getLangFile().getMessages().getAltGuard().getNotBanned();
            reply(plugin, sender, message);
        });
    }

    /**
     * Staff tools for the alt guard: check shows how an account is ranked, allow makes an account known (it can
     * be warned but never refused), forget removes an account's records so its next login counts as new.
     */
    @Permission("leaderos.auth.altguard.admin")
    @SubCommand("altguard")
    public void altGuardCommand(CommandSender sender, String action, String target) {
        Bukkit plugin = Bukkit.getInstance();
        net.leaderos.auth.bukkit.configuration.Language.Messages.AltGuard messages =
                plugin.getLangFile().getMessages().getAltGuard();
        String mode = action == null ? "" : action.toLowerCase(java.util.Locale.ROOT);
        if (!AltGuardStaff.isValidName(target)
                || !(mode.equals("check") || mode.equals("allow") || mode.equals("forget"))) {
            ChatUtil.sendMessage(sender, messages.getStaffUsage());
            return;
        }
        AltGuardPolicy policy = plugin.getConfigFile().getSettings().getAltGuard().toPolicy();
        plugin.getFoliaLib().getScheduler().runAsync((task) -> {
            String message;
            if (plugin.getDatabase() == null) {
                message = messages.getStaffError();
            } else if (mode.equals("check")) {
                AltGuardPolicy.View view = plugin.getDatabase().inspectAltAccount(target, policy);
                message = view == null ? messages.getStaffError()
                        : !view.isKnown() && view.getOrderedAccounts().isEmpty()
                        ? messages.getStaffUnknown().replace("{player}", target)
                        : AltGuardStaff.formatCheck(messages.getStaffCheck(), target, view, policy);
            } else if (mode.equals("allow")) {
                Boolean done = plugin.getDatabase().allowAltAccount(target);
                message = done == null ? messages.getStaffError() : messages.getStaffAllowed().replace("{player}", target);
            } else {
                Boolean removed = plugin.getDatabase().forgetAltAccount(target);
                message = removed == null ? messages.getStaffError()
                        : (removed ? messages.getStaffForgotten() : messages.getStaffUnknown()).replace("{player}", target);
            }
            if (!mode.equals("check")) {
                plugin.getLogger().info("Alt guard: " + sender.getName() + " used " + mode + " on " + target + ".");
            }
            reply(plugin, sender, message);
        });
    }

    /** Sends an async result on the thread that owns the sender (entity scheduler for players on Folia). */
    private static void reply(Bukkit plugin, CommandSender sender, String message) {
        if (sender instanceof Player) {
            plugin.getFoliaLib().getScheduler().runAtEntity((Player) sender, task -> ChatUtil.sendMessage(sender, message));
        } else {
            plugin.getFoliaLib().getScheduler().runNextTick(task -> ChatUtil.sendMessage(sender, message));
        }
    }

    /**
     * Set spawn command of plugin
     */
    @Permission("leaderos.setspawn")
    @SubCommand("setspawn")
    public void setSpawnCommand(CommandSender sender) {
        // Prevent console from using this command
        if (!(sender instanceof Player)) return;

        // Get Location
        Player player = (Player) sender;
        String location = LocationUtil.locationToString(player.getLocation());

        // Save to config
        Bukkit.getInstance().getConfigFile().getSettings().getSpawn().setLocation(location);
        Bukkit.getInstance().getConfigFile().save();

        ChatUtil.sendMessage(player, Bukkit.getInstance().getLangFile().getMessages().getSetSpawn());
    }

}
