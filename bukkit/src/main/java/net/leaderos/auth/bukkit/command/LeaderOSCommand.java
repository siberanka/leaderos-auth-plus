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
            plugin.getFoliaLib().getScheduler().runNextTick((nextTask) -> {
                ChatUtil.sendMessage(sender, message);
            });
        });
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
