package net.leaderos.auth.bukkit.listener;

import net.leaderos.auth.bukkit.Bukkit;
import net.leaderos.auth.bukkit.helpers.ChatUtil;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

public class AltGuardListener implements Listener {

    private final Bukkit plugin;

    public AltGuardListener(Bukkit plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        try {
            String text = plugin.getAltAccountManager().checkPreLogin(event.getName(),
                    event.getAddress().getHostAddress());
            if (text != null) {
                String denied = ChatUtil.color(plugin.getLangFile().getMessages().getAltGuard().getDenied());
                AsyncPlayerPreLoginEvent.Result result = text.equals(denied)
                        ? AsyncPlayerPreLoginEvent.Result.KICK_OTHER : AsyncPlayerPreLoginEvent.Result.KICK_BANNED;
                event.disallow(result, text);
            }
        } catch (Exception exception) {
            plugin.getLogger().warning("Alt guard: pre-login check failed.");
        }
    }
}
