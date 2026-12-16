package net.leaderos.auth.velocity.listener;

import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PreLoginEvent;
import net.leaderos.auth.velocity.Velocity;

public class AltGuardListener {

    private final Velocity plugin;

    public AltGuardListener(Velocity plugin) {
        this.plugin = plugin;
    }

    @Subscribe(order = PostOrder.LATE)
    public EventTask onPreLogin(PreLoginEvent event) {
        if (!event.getResult().isAllowed()) {
            return null;
        }
        return EventTask.async(() -> {
            try {
                plugin.getAltAccountManager().checkPreLogin(event.getUsername(),
                        event.getConnection().getRemoteAddress().getAddress().getHostAddress(),
                        component -> event.setResult(PreLoginEvent.PreLoginComponentResult.denied(component)));
            } catch (Exception ex) {
                plugin.getLogger().warn("Alt guard: pre-login check failed.");
            }
        });
    }
}
