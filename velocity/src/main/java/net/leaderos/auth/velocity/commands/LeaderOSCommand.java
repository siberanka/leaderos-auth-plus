package net.leaderos.auth.velocity.commands;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import net.leaderos.auth.shared.security.AltGuardPolicy;
import net.leaderos.auth.shared.security.AltGuardStaff;
import net.leaderos.auth.shared.security.BedrockLinkStore;
import net.leaderos.auth.shared.security.ConsolePurge;
import net.leaderos.auth.velocity.Velocity;
import net.leaderos.auth.velocity.helpers.ChatUtil;

public class LeaderOSCommand implements SimpleCommand {

    private final ConsolePurge consolePurge = new ConsolePurge();

    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();
        if (args.length == 1 && args[0].equals("reload")) {
            if (source.hasPermission("leaderosauth.reload")) {
                Velocity.getInstance().reloadConfiguration();

                ChatUtil.sendMessage(source, Velocity.getInstance().getLangFile().getMessages().getReload());
            } else
                ChatUtil.sendMessage(source, Velocity.getInstance().getLangFile().getMessages().getCommand().getNoPerm());
        } else if (args.length == 2 && args[0].equals("unban")) {
            if (!source.hasPermission("leaderos.auth.unban")) {
                ChatUtil.sendMessage(source, Velocity.getInstance().getLangFile().getMessages().getCommand().getNoPerm());
                return;
            }
            String playerName = args[1];
            if (!playerName.matches("[A-Za-z0-9_.*]{1,32}")) {
                ChatUtil.sendMessage(source, Velocity.getInstance().getLangFile().getMessages().getCommand().getInvalidArgument());
                return;
            }
            Velocity plugin = Velocity.getInstance();
            plugin.getServer().getScheduler().buildTask(plugin, () -> {
                boolean removed = plugin.getDatabase() != null && plugin.getDatabase().unban(playerName);
                String message = removed ? plugin.getLangFile().getMessages().getAltGuard().getUnbanned()
                        : plugin.getLangFile().getMessages().getAltGuard().getNotBanned();
                ChatUtil.sendMessage(source, message);
            }).schedule();
        } else if (args.length >= 1 && args[0].equals("altguard")) {
            // Staff tools: check (ranking), allow (known account: warned, never refused), forget (records removed).
            Velocity plugin = Velocity.getInstance();
            if (!source.hasPermission("leaderos.auth.altguard.admin")) {
                ChatUtil.sendMessage(source, plugin.getLangFile().getMessages().getCommand().getNoPerm());
                return;
            }
            net.leaderos.auth.velocity.configuration.Language.Messages.AltGuard messages =
                    plugin.getLangFile().getMessages().getAltGuard();
            String mode = args.length == 3 ? args[1].toLowerCase(java.util.Locale.ROOT) : "";
            String target = args.length == 3 ? args[2] : null;
            if (!AltGuardStaff.isValidName(target)
                    || !(mode.equals("check") || mode.equals("allow") || mode.equals("forget"))) {
                ChatUtil.sendMessage(source, messages.getStaffUsage());
                return;
            }
            AltGuardPolicy policy = plugin.getConfigFile().getSettings().getAltGuard().toPolicy();
            plugin.getServer().getScheduler().buildTask(plugin, () -> {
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
                    String actor = source instanceof com.velocitypowered.api.proxy.Player
                            ? ((com.velocitypowered.api.proxy.Player) source).getUsername() : "console";
                    plugin.getLogger().info("Alt guard: " + actor + " used " + mode + " on " + target + ".");
                }
                ChatUtil.sendMessage(source, message);
            }).schedule();
        } else if (args.length >= 1 && args[0].equals("purge")) {
            purge(source, args);
        } else if (args.length == 2 && args[0].equals("unlinkbedrock")) {
            // Removes the Bedrock (Xbox) login trust of an account, e.g. after the owner changed Xbox accounts.
            if (!source.hasPermission("leaderos.bedrock.unlink")) {
                ChatUtil.sendMessage(source, Velocity.getInstance().getLangFile().getMessages().getCommand().getNoPerm());
                return;
            }
            Velocity plugin = Velocity.getInstance();
            String playerName = args[1];
            plugin.getServer().getScheduler().buildTask(plugin, () -> {
                BedrockLinkStore store = plugin.getDatabase() == null ? null : plugin.getDatabase().getBedrockLinkStore();
                boolean removed = store != null && store.unbind(playerName);
                String message = removed ? plugin.getLangFile().getMessages().getBedrockUnlinked()
                        : plugin.getLangFile().getMessages().getBedrockNotLinked();
                ChatUtil.sendMessage(source, message.replace("{player}", playerName));
            }).schedule();
        } else
            ChatUtil.sendMessage(source, Velocity.getInstance().getLangFile().getMessages().getCommand().getInvalidArgument());
    }

    /**
     * Console only: clears the alt guard history, the Xbox sessions or both for every player. Website accounts,
     * passwords and bans are not touched. Needs a confirmation within 30 seconds.
     */
    private void purge(CommandSource source, String[] args) {
        Velocity plugin = Velocity.getInstance();
        net.leaderos.auth.velocity.configuration.Language.Messages.AltGuard messages =
                plugin.getLangFile().getMessages().getAltGuard();
        if (!(source instanceof ConsoleCommandSource)) {
            ChatUtil.sendMessage(source, messages.getPurgeConsoleOnly());
            return;
        }
        ConsolePurge.Target scope = args.length >= 2 ? ConsolePurge.Target.parse(args[1]) : null;
        boolean confirmed = args.length == 3 && args[2].equalsIgnoreCase("confirm");
        if (scope == null || args.length > 3 || (args.length == 3 && !confirmed)) {
            ChatUtil.sendMessage(source, messages.getPurgeUsage());
            return;
        }
        ConsolePurge.Step step = consolePurge.request(scope, confirmed, System.currentTimeMillis());
        if (step == ConsolePurge.Step.BUSY) {
            ChatUtil.sendMessage(source, messages.getPurgeBusy());
            return;
        }
        if (step == ConsolePurge.Step.CONFIRMATION_NEEDED) {
            ChatUtil.sendMessage(source, messages.getPurgeConfirm().replace("{target}", scope.id()));
            return;
        }
        try {
            plugin.getServer().getScheduler().buildTask(plugin, () -> runPurge(plugin, source, scope, messages))
                    .schedule();
        } catch (RuntimeException exception) {
            consolePurge.finish();
            throw exception;
        }
    }

    private void runPurge(Velocity plugin, CommandSource source, ConsolePurge.Target scope,
            net.leaderos.auth.velocity.configuration.Language.Messages.AltGuard messages) {
        try {
            if (scope.includesAltGuard()) {
                long removed = plugin.getDatabase() == null ? -1 : plugin.getDatabase().purgeAltGuardHistory();
                ChatUtil.sendMessage(source, removed < 0 ? messages.getPurgeFailed().replace("{target}", "altguard")
                        : messages.getPurgeAltGuardDone().replace("{count}", Long.toString(removed)));
                plugin.getLogger().warn("Console cleared the alt guard history: "
                        + (removed < 0 ? "failed" : removed + " records removed") + ".");
            }
            if (scope.includesXbox()) {
                int removed = plugin.getBedrockTrust() == null ? -1 : plugin.getBedrockTrust().purgeAll();
                ChatUtil.sendMessage(source, removed < 0 ? messages.getPurgeFailed().replace("{target}", "xbox")
                        : messages.getPurgeXboxDone().replace("{count}", Integer.toString(removed)));
                plugin.getLogger().warn("Console cleared the Xbox sessions: "
                        + (removed < 0 ? "failed" : removed + " sessions removed") + ".");
            }
        } finally {
            consolePurge.finish();
        }
    }
}
