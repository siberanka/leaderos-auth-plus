package net.leaderos.auth.bukkit.dialog;

import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.leaderos.auth.bukkit.Bukkit;
import net.leaderos.auth.bukkit.configuration.Config;
import net.leaderos.auth.bukkit.configuration.Language;
import net.leaderos.auth.bukkit.helpers.ChatUtil;
import net.leaderos.auth.shared.enums.ErrorCode;
import net.leaderos.auth.shared.enums.RegisterSecondArg;
import net.leaderos.auth.shared.enums.SessionState;
import net.leaderos.auth.shared.helpers.AuthUtil;
import net.leaderos.auth.shared.helpers.Placeholder;
import net.leaderos.auth.shared.helpers.UserAgentUtil;
import net.leaderos.auth.shared.helpers.ValidationUtil;
import net.leaderos.auth.shared.model.response.GameSessionResponse;
import net.leaderos.auth.shared.model.response.LoginResponse;
import net.leaderos.auth.shared.model.response.RegisterResponse;
import net.leaderos.auth.shared.model.response.VerifyTfaResponse;
import net.leaderos.auth.shared.security.RegistrationDecision;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.geysermc.floodgate.api.FloodgateApi;

import java.util.Collections;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

public final class PaperDialogLoginListener implements Listener {
    private static final String CANCEL = "\u0000";
    private final Bukkit plugin;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    private static final class Pending {
        private final UUID uuid;
        private final PlayerConfigurationConnection connection;
        private final List<Input> inputs;
        private final CompletableFuture<Map<String, String>> future = new CompletableFuture<>();

        private Pending(UUID uuid, PlayerConfigurationConnection connection, List<Input> inputs) {
            this.uuid = uuid;
            this.connection = connection;
            this.inputs = inputs;
        }
    }

    private static final class Input {
        private final String key;
        private final String label;
        private final int maxLength;

        private Input(String key, String label, int maxLength) {
            this.key = key;
            this.label = label;
            this.maxLength = maxLength;
        }
    }

    public PaperDialogLoginListener(Bukkit plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onConfigure(AsyncPlayerConnectionConfigureEvent event) {
        PlayerConfigurationConnection connection = event.getConnection();
        UUID uuid = connection.getProfile().getId();
        if (uuid == null) {
            return;
        }
        GameSessionResponse session;
        SessionState state;
        // Ownership check and state snapshot are atomic with success(): another connection of the same
        // name either sees the dialog-authenticated owner flag or a state that still needs a password.
        synchronized (DialogLoginSupport.GUARD) {
            if (DialogLoginSupport.GUARD.isAuthenticatedByOther(uuid, connection, System.currentTimeMillis())) {
                connection.disconnect(component(plugin.getLangFile().getMessages().getDialog().getAlreadyConnecting()));
                return;
            }
            session = plugin.getPendingSessions().get(uuid);
            state = session == null ? null : session.getState();
        }
        String name = connection.getProfile().getName();
        if (name == null || !name.matches("[A-Za-z0-9_]{1,16}")
                || !plugin.getConfigFile().getSettings().getDialogLogin().isEnabled()) {
            return;
        }
        if (session == null || (state != SessionState.LOGIN_REQUIRED
                && (state != SessionState.REGISTER_REQUIRED
                || !plugin.getConfigFile().getSettings().getDialogLogin().isRegister())) || skipBedrock(uuid)) {
            return;
        }
        Config.Settings.DialogLogin settings = plugin.getConfigFile().getSettings().getDialogLogin();
        long start = System.currentTimeMillis();
        long deadline = start + settings.getTimeoutSeconds() * 1000L;
        synchronized (DialogLoginSupport.GUARD) {
            if (plugin.getPendingSessions().get(uuid) != session) {
                connection.disconnect(component(plugin.getLangFile().getMessages().getDialog().getAlreadyConnecting()));
                return;
            }
            if (!DialogLoginSupport.GUARD.claim(uuid, connection, start, (settings.getTimeoutSeconds() + 30L) * 1000L)) {
                connection.disconnect(component(plugin.getLangFile().getMessages().getDialog().getAlreadyConnecting()));
                return;
            }
        }
        try {
            if (state == SessionState.REGISTER_REQUIRED) {
                register(connection, uuid, name, session, settings.getMaxAttempts(), deadline);
            } else {
                login(connection, uuid, name, session, settings.getMaxAttempts(), deadline);
            }
        } catch (Exception ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        } finally {
            DialogLoginSupport.GUARD.release(uuid, connection);
        }
    }

    private boolean skipBedrock(UUID uuid) {
        try {
            if (plugin.getServer().getPluginManager().getPlugin("floodgate") == null) {
                return false;
            }
            return FloodgateApi.getInstance().isFloodgatePlayer(uuid);
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void login(PlayerConfigurationConnection connection, UUID uuid, String name, GameSessionResponse session,
                       int attempts, long deadline) throws Exception {
        Language.Messages.Dialog messages = plugin.getLangFile().getMessages().getDialog();
        String notice = messages.getBody();
        String token = null;
        boolean tfa = false;
        while (attempts > 0 && remaining(deadline) > 0) {
            String input = tfa ? "code" : "password";
            String label = tfa ? messages.getTfaLabel() : messages.getPasswordLabel();
            String value = ask(connection, uuid, input, label, notice, deadline);
            if (CANCEL.equals(value)) {
                if ("KICK".equals(plugin.getConfigFile().getSettings().getDialogLogin().getOnCancel())) {
                    connection.disconnect(component(messages.getTimedOut()));
                }
                return;
            }
            boolean wrong = tfa ? !DialogGuard.isValidTfa(value) : !DialogGuard.isValidPassword(value);
            if (!wrong && !tfa) {
                if (connection.getClientAddress() == null) {
                    return;
                }
                String ip = connection.getClientAddress().getHostString();
                String agent = UserAgentUtil.generateUserAgent(!plugin.getConfigFile().getSettings().isSession());
                LoginResponse result = AuthUtil.login(name, value, ip, agent).get(remaining(deadline), TimeUnit.MILLISECONDS);
                if (result == null) {
                    return;
                }
                if (result.isStatus()) {
                    token = result.getToken();
                    if (result.isTfaRequired()) {
                        session.setToken(token);
                        session.setState(SessionState.TFA_REQUIRED);
                        tfa = true;
                        notice = messages.getBody();
                        continue;
                    }
                    success(connection, uuid, name, session, token);
                    return;
                }
                wrong = result.getError() == ErrorCode.WRONG_PASSWORD || result.getError() == ErrorCode.USER_NOT_FOUND;
                if (!wrong) {
                    return;
                }
            } else if (!wrong) {
                VerifyTfaResponse result = AuthUtil.verifyTfa(value, token).get(remaining(deadline), TimeUnit.MILLISECONDS);
                if (result == null) {
                    return;
                }
                if (result.isStatus()) {
                    success(connection, uuid, name, session, token);
                    return;
                }
                wrong = result.getError() == ErrorCode.WRONG_CODE;
                if (!wrong) {
                    return;
                }
            }
            attempts--;
            if (attempts <= 0) {
                connection.disconnect(component(messages.getTooManyAttempts()));
                return;
            }
            notice = messages.getBody() + "\n" + (tfa ? messages.getTfaWrong()
                    : plugin.getLangFile().getMessages().getLogin().getIncorrectPassword());
        }
    }

    private void register(PlayerConfigurationConnection connection, UUID uuid, String name, GameSessionResponse session,
                          int attempts, long deadline) throws Exception {
        Language.Messages.Dialog dialog = plugin.getLangFile().getMessages().getDialog();
        Language.Messages.Register messages = plugin.getLangFile().getMessages().getRegister();
        RegisterSecondArg secondType = plugin.getConfigFile().getSettings().getRegisterSecondArg();
        boolean emailRequired = secondType == RegisterSecondArg.EMAIL;
        String secondKey = emailRequired ? "email" : "confirm";
        List<Input> inputs = Arrays.asList(new Input("password", dialog.getPasswordLabel(), 32),
                new Input(secondKey, emailRequired ? dialog.getEmailLabel() : dialog.getConfirmLabel(), emailRequired ? 100 : 32));
        String notice = dialog.getBody();
        while (attempts > 0 && remaining(deadline) > 0) {
            Map<String, String> values = ask(connection, uuid, inputs, notice, deadline);
            if (values == null) {
                if ("KICK".equals(plugin.getConfigFile().getSettings().getDialogLogin().getOnCancel())) {
                    connection.disconnect(component(dialog.getTimedOut()));
                }
                return;
            }
            String password = values.get("password");
            String second = values.get(secondKey);
            String error = null;
            int min = Math.max(plugin.getConfigFile().getSettings().getMinPasswordLength(), 4);
            if (!emailRequired && (password == null || !password.equals(second))) {
                error = messages.getPasswordMismatch();
            } else if (emailRequired && (second == null || second.length() > 100 || !ValidationUtil.isValidEmail(second))) {
                error = messages.getInvalidEmail();
            } else if (password == null || password.length() < min) {
                error = messages.getPasswordTooShort().replace("{min}", String.valueOf(min));
            } else if (password.length() > 32) {
                error = messages.getPasswordTooLong().replace("{max}", "32");
            } else if (!DialogGuard.isValidPassword(password)) {
                error = messages.getInvalidPassword();
            } else if (plugin.getConfigFile().getSettings().getUnsafePasswords().contains(password)) {
                error = messages.getUnsafePassword();
            }
            if (error == null) {
                if (connection.getClientAddress() == null) {
                    return;
                }
                String ip = connection.getClientAddress().getHostString();
                String agent = UserAgentUtil.generateUserAgent(!plugin.getConfigFile().getSettings().isSession());
                RegistrationDecision decision = plugin.getAltAccountManager().reserveRegistration(ip, name);
                if (!decision.isAllowed()) {
                    // Same generic text as /register: no account names, no limit value.
                    connection.disconnect(component(registerLimitMessage()));
                    return;
                }
                String reservation = decision.getReservationToken();
                boolean completed = false;
                try {
                    RegisterResponse result = AuthUtil.register(name, password, emailRequired ? second : null, ip, agent)
                            .get(remaining(deadline), TimeUnit.MILLISECONDS);
                    if (result == null) {
                        return;
                    }
                    if (result.isStatus()) {
                        // The account now exists on the website: never fall back to chat registration here.
                        if (!plugin.getAltAccountManager().completeRegistration(reservation, uuid, name, ip)) {
                            plugin.getLogger().severe("Registration succeeded remotely but its security record "
                                    + "could not be committed for " + name + ".");
                        }
                        if (result.isEmailVerificationRequired()
                                && plugin.getConfigFile().getSettings().getEmailVerification().isKickAfterRegister()) {
                            connection.disconnect(component(String.join("\n", ChatUtil.replacePlaceholders(
                                    plugin.getLangFile().getMessages().getKickEmailNotVerified(),
                                    new Placeholder("{prefix}", plugin.getLangFile().getMessages().getPrefix())))));
                        } else {
                            success(connection, uuid, name, session, result.getToken());
                        }
                        completed = true;
                        return;
                    }
                    if (result.getError() == ErrorCode.REGISTER_LIMIT) {
                        connection.disconnect(component(registerLimitMessage()));
                        return;
                    }
                    if (result.getError() == ErrorCode.INVALID_USERNAME) {
                        return;
                    }
                    if (result.getError() == ErrorCode.USERNAME_ALREADY_EXIST) {
                        error = messages.getAlreadyRegistered();
                    } else if (result.getError() == ErrorCode.INVALID_EMAIL) {
                        error = messages.getInvalidEmail();
                    } else if (result.getError() == ErrorCode.EMAIL_ALREADY_EXIST) {
                        error = messages.getEmailInUse();
                    } else if (result.getError() == ErrorCode.INVALID_PASSWORD) {
                        error = messages.getInvalidPassword();
                    } else {
                        error = plugin.getLangFile().getMessages().getAnErrorOccurred();
                    }
                } finally {
                    if (!completed) {
                        plugin.getAltAccountManager().cancelRegistration(reservation);
                    }
                }
            }
            attempts--;
            if (attempts <= 0) {
                connection.disconnect(component(dialog.getTooManyAttempts()));
                return;
            }
            notice = dialog.getBody() + "\n" + error;
        }
    }

    private long remaining(long deadline) {
        return Math.max(0L, deadline - System.currentTimeMillis());
    }

    private String ask(PlayerConfigurationConnection connection, UUID uuid, String input, String label,
                       String notice, long deadline) throws Exception {
        Map<String, String> values = ask(connection, uuid,
                Collections.singletonList(new Input(input, label, input.equals("code") ? 8 : 64)), notice, deadline);
        return values == null ? CANCEL : values.get(input);
    }

    private Map<String, String> ask(PlayerConfigurationConnection connection, UUID uuid, List<Input> inputs,
                                    String notice, long deadline) throws Exception {
        String nonce = DialogLoginSupport.GUARD.newNonce(uuid, connection);
        if (nonce == null) {
            throw new IllegalStateException();
        }
        Pending item = new Pending(uuid, connection, inputs);
        pending.put(nonce, item);
        try {
            Language.Messages.Dialog messages = plugin.getLangFile().getMessages().getDialog();
            ActionButton yes = ActionButton.create(component(messages.getSubmit()), null, 150,
                    DialogAction.customClick(Key.key("leaderosauth", "dlg/" + nonce), null));
            ActionButton no = ActionButton.create(component(messages.getCancel()), null, 150,
                    DialogAction.customClick(Key.key("leaderosauth", "dlgc/" + nonce), null));
            List<DialogInput> dialogInputs = new ArrayList<>();
            for (Input input : inputs) {
                dialogInputs.add(DialogInput.text(input.key, 200, component(input.label), true, "", input.maxLength, null));
            }
            boolean registering = inputs.stream().anyMatch(input -> "confirm".equals(input.key));
            DialogBase base = DialogBase.create(component(registering ? messages.getRegisterTitle() : messages.getTitle()), null, true, false,
                    DialogBase.DialogAfterAction.CLOSE, Collections.singletonList(DialogBody.plainMessage(component(notice))),
                    dialogInputs);
            Dialog dialog = Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(yes, no)));
            connection.getAudience().showDialog(dialog);
            return item.future.get(remaining(deadline), TimeUnit.MILLISECONDS);
        } finally {
            pending.remove(nonce, item);
        }
    }

    @EventHandler
    public void onClick(PlayerCustomClickEvent event) {
        Key key = event.getIdentifier();
        if (!"leaderosauth".equals(key.namespace())) {
            return;
        }
        String value = key.value();
        boolean cancel = value.startsWith("dlgc/");
        if (!cancel && !value.startsWith("dlg/")) {
            return;
        }
        String nonce = value.substring(cancel ? 5 : 4);
        if (!nonce.matches("[0-9a-f]{32}")) {
            return;
        }
        Pending item = pending.get(nonce);
        if (item == null || item.connection != event.getCommonConnection()
                || !DialogLoginSupport.GUARD.consumeNonce(nonce, item.connection)) {
            return;
        }
        pending.remove(nonce, item);
        DialogResponseView view = event.getDialogResponseView();
        if (cancel) {
            item.future.complete(null);
            return;
        }
        Map<String, String> values = new HashMap<>();
        if (view != null) {
            for (Input input : item.inputs) {
                values.put(input.key, view.getText(input.key));
            }
        }
        item.future.complete(values);
    }

    @EventHandler
    public void onClose(PlayerConnectionCloseEvent event) {
        for (Map.Entry<String, Pending> entry : pending.entrySet()) {
            Pending item = entry.getValue();
            // Only the dialog's own connection may end it: a refused second connection with the same
            // name (same UUID) must not be able to cancel or clear another connection's dialog.
            if (item.uuid.equals(event.getPlayerUniqueId()) && !item.connection.isConnected()
                    && pending.remove(entry.getKey(), item)) {
                item.future.completeExceptionally(new IllegalStateException());
            }
        }
    }

    private void success(PlayerConfigurationConnection connection, UUID uuid, String name, GameSessionResponse session, String token) {
        if (!connection.isConnected()) {
            return;
        }
        synchronized (DialogLoginSupport.GUARD) {
            if (plugin.getPendingSessions().get(uuid) != session) {
                connection.disconnect(component(plugin.getLangFile().getMessages().getDialog().getAlreadyConnecting()));
                return;
            }
            session.setToken(token);
            session.setState(SessionState.AUTHENTICATED);
            DialogLoginSupport.GUARD.markAuthenticated(uuid, connection, System.currentTimeMillis());
        }
        ChatUtil.sendConsoleInfo(name + " logged in with the pre-join dialog.");
    }

    private String registerLimitMessage() {
        return ChatUtil.replacePlaceholders(plugin.getLangFile().getMessages().getRegister().getRegisterLimit(),
                new Placeholder("{alts}", ""), new Placeholder("{max}", ""),
                new Placeholder("{prefix}", plugin.getLangFile().getMessages().getPrefix()));
    }

    private Component component(String text) {
        return LegacyComponentSerializer.legacySection().deserialize(ChatUtil.getMessage(text));
    }
}
