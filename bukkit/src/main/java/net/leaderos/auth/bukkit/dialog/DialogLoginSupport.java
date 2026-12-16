package net.leaderos.auth.bukkit.dialog;

import net.leaderos.auth.bukkit.Bukkit;

public final class DialogLoginSupport {
    public static final DialogGuard GUARD = new DialogGuard();

    private DialogLoginSupport() {
    }

    public static boolean tryRegister(Bukkit plugin) {
        boolean registered = false;
        try {
            if (plugin.getConfigFile().getSettings().getDialogLogin().isEnabled()) {
                Class.forName("io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent");
                Class.forName("io.papermc.paper.dialog.Dialog");
                Registration.register(plugin);
                registered = true;
            }
        } catch (Throwable ignored) {
            registered = false;
        }
        plugin.getLogger().info(registered ? "Pre-join login dialog enabled." : "Pre-join login dialog unavailable or disabled.");
        return registered;
    }

    private static final class Registration {
        private static void register(Bukkit plugin) {
            plugin.getServer().getPluginManager().registerEvents(new PaperDialogLoginListener(plugin), plugin);
        }
    }
}
