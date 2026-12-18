package net.leaderos.auth.bukkit.command;

import dev.triumphteam.cmd.bukkit.annotation.Permission;
import dev.triumphteam.cmd.core.BaseCommand;
import dev.triumphteam.cmd.core.annotation.Command;
import dev.triumphteam.cmd.core.annotation.Optional;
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
import net.leaderos.auth.shared.security.ConsolePurge;
import net.leaderos.auth.shared.helpers.UrlUtil;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

@Command("leaderosauth")
@RequiredArgsConstructor
public class LeaderOSCommand extends BaseCommand {

    private final ConsolePurge consolePurge = new ConsolePurge();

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

    /**
     * Console only: clears the alt guard history, the Xbox sessions or both for every player. Website accounts,
     * passwords and bans are not touched. Needs a confirmation within 30 seconds.
     */
    @Permission("leaderos.auth.purge")
    @SubCommand("purge")
    public void purgeCommand(CommandSender sender, String target, @Optional String confirm) {
        Bukkit plugin = Bukkit.getInstance();
        net.leaderos.auth.bukkit.configuration.Language.Messages.AltGuard messages =
                plugin.getLangFile().getMessages().getAltGuard();
        // The real console only: not players, command blocks, RCON or senders proxied by /execute.
        if (!(sender instanceof ConsoleCommandSender)) {
            ChatUtil.sendMessage(sender, messages.getPurgeConsoleOnly());
            return;
        }
        ConsolePurge.Target scope = ConsolePurge.Target.parse(target);
        if (scope == null || (confirm != null && !confirm.equalsIgnoreCase("confirm"))) {
            ChatUtil.sendMessage(sender, messages.getPurgeUsage());
            return;
        }
        ConsolePurge.Step step = consolePurge.request(scope, confirm != null, System.currentTimeMillis());
        if (step == ConsolePurge.Step.BUSY) {
            ChatUtil.sendMessage(sender, messages.getPurgeBusy());
            return;
        }
        if (step == ConsolePurge.Step.CONFIRMATION_NEEDED) {
            ChatUtil.sendMessage(sender, messages.getPurgeConfirm().replace("{target}", scope.id()));
            return;
        }
        try {
            plugin.getFoliaLib().getScheduler().runAsync((task) -> runPurge(plugin, sender, scope, messages));
        } catch (RuntimeException exception) {
            consolePurge.finish();
            throw exception;
        }
    }

    private void runPurge(Bukkit plugin, CommandSender sender, ConsolePurge.Target scope,
            net.leaderos.auth.bukkit.configuration.Language.Messages.AltGuard messages) {
        java.util.List<String> replies = new java.util.ArrayList<>();
        try {
            if (scope.includesAltGuard()) {
                long removed = plugin.getDatabase() == null ? -1 : plugin.getDatabase().purgeAltGuardHistory();
                replies.add(removed < 0 ? messages.getPurgeFailed().replace("{target}", "altguard")
                        : messages.getPurgeAltGuardDone().replace("{count}", Long.toString(removed)));
                plugin.getLogger().warning("Console cleared the alt guard history: "
                        + (removed < 0 ? "failed" : removed + " records removed") + ".");
            }
            if (scope.includesXbox()) {
                int removed = plugin.getBedrockTrust() == null ? -1 : plugin.getBedrockTrust().purgeAll();
                replies.add(removed < 0 ? messages.getPurgeFailed().replace("{target}", "xbox")
                        : messages.getPurgeXboxDone().replace("{count}", Integer.toString(removed)));
                plugin.getLogger().warning("Console cleared the Xbox sessions: "
                        + (removed < 0 ? "failed" : removed + " sessions removed") + ".");
            }
        } finally {
            consolePurge.finish();
        }
        for (String reply : replies) {
            reply(plugin, sender, reply);
        }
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
