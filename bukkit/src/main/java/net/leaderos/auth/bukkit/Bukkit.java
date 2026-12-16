package net.leaderos.auth.bukkit;

import com.google.common.collect.Lists;
import com.tcoded.folialib.FoliaLib;
import dev.triumphteam.cmd.bukkit.BukkitCommandManager;
import dev.triumphteam.cmd.bukkit.message.BukkitMessageKey;
import dev.triumphteam.cmd.core.message.MessageKey;
import eu.okaeri.configs.ConfigManager;
import eu.okaeri.configs.yaml.bukkit.YamlBukkitConfigurer;
import lombok.Getter;
import net.leaderos.auth.bukkit.command.LeaderOSCommand;
import net.leaderos.auth.bukkit.command.LoginCommand;
import net.leaderos.auth.bukkit.command.RegisterCommand;
import net.leaderos.auth.bukkit.command.TfaCommand;
import net.leaderos.auth.bukkit.database.Database;
import net.leaderos.auth.bukkit.database.Mysql;
import net.leaderos.auth.bukkit.database.Sqlite;
import net.leaderos.auth.bukkit.helpers.AltAccountManager;
import net.leaderos.auth.bukkit.configuration.Config;
import net.leaderos.auth.bukkit.configuration.Language;
import net.leaderos.auth.bukkit.helpers.ChatUtil;
import net.leaderos.auth.bukkit.helpers.ConsoleLogger;
import net.leaderos.auth.bukkit.helpers.DebugBukkit;
import net.leaderos.auth.bukkit.helpers.AuthMeCompatBridge;
import net.leaderos.auth.bukkit.helpers.BedrockTrust;
import net.leaderos.auth.bukkit.helpers.ProxyMessenger;
import net.leaderos.auth.bukkit.listener.*;
import net.leaderos.auth.shared.Shared;
import net.leaderos.auth.shared.enums.SessionState;
import net.leaderos.auth.shared.helpers.Placeholder;
import net.leaderos.auth.shared.helpers.PluginUpdater;
import net.leaderos.auth.shared.helpers.UrlUtil;
import net.leaderos.auth.shared.messaging.AuthChannel;
import net.leaderos.auth.shared.model.response.GameSessionResponse;
import org.bstats.bukkit.Metrics;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Logger;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

@Getter
public class Bukkit extends JavaPlugin {

    @Getter
    private static Bukkit instance;

    private FoliaLib foliaLib;

    private Language langFile;
    private Config configFile;

    private Database database;

    private AltAccountManager altAccountManager;

    private Shared shared;

    private BukkitCommandManager<CommandSender> commandManager;

    @Getter
    private List<String> allowedCommands;

    @Getter
    private final Map<String, GameSessionResponse> sessions = new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * Sessions fetched during the async pre-login, keyed by UUID. They move to {@link #sessions} when the
     * player joins, so a reconnect that replaces an older connection of the same name can never have its
     * session removed by the older connection's quit.
     */
    @Getter
    private final Map<UUID, GameSessionResponse> pendingSessions = new java.util.concurrent.ConcurrentHashMap<>();
    private ProxyMessenger proxyMessenger;
    private BedrockTrust bedrockTrust;
    private AuthMeCompatBridge authMeCompatBridge;
    private AuthMePluginMessageListener authMePluginMessageListener;

    @Override
    public void onEnable() {
        instance = this;
        foliaLib = new FoliaLib(this);

        setupFiles();

        setupDatabase();

        altAccountManager = new AltAccountManager(this);

        // Cache allowed commands
        cacheAllowedCommands();

        this.shared = new Shared(
                UrlUtil.format(getConfigFile().getSettings().getUrl()),
                getConfigFile().getSettings().getApiKey(),
                new DebugBukkit());

        if (getConfigFile().getSettings().getUrl().equals("https://yourwebsite.com")) {
            getLogger().warning(
                    "You have not set the API URL in the config.yml file. Please set it to your LeaderOS URL.");
        } else if (getConfigFile().getSettings().getUrl().startsWith("http://")) {
            getLogger().warning(
                    "You are using an insecure URL (http://) for the API. Please use https:// for security reasons.");
        }

        new Metrics(this, 26804);

        getServer().getMessenger().registerOutgoingPluginChannel(this, "BungeeCord");
        getServer().getMessenger().registerOutgoingPluginChannel(this, AuthChannel.CHANNEL);
        proxyMessenger = new ProxyMessenger(this);
        proxyMessenger.reload();
        bedrockTrust = new BedrockTrust(this);
        authMePluginMessageListener = new AuthMePluginMessageListener(this);
        getServer().getMessenger().registerIncomingPluginChannel(this, "BungeeCord", authMePluginMessageListener);

        authMeCompatBridge = new AuthMeCompatBridge(this);
        authMeCompatBridge.init();

        setupCommands();

        registerLoggerFilters(new ConsoleLogger());

        getServer().getPluginManager().registerEvents(new ConnectionListener(this), this);
        getServer().getPluginManager().registerEvents(new JoinListener(this), this);
        getServer().getPluginManager().registerEvents(new PlayerListener(this), this);
        getServer().getPluginManager().registerEvents(new IpConnectionLimitListener(this), this);
        getServer().getPluginManager().registerEvents(new AltGuardListener(this), this);
        net.leaderos.auth.bukkit.dialog.DialogLoginSupport.tryRegister(this);

        // Try to register 1.9 player listeners
        if (isClassLoaded("org.bukkit.event.player.PlayerSwapHandItemsEvent")) {
            getServer().getPluginManager().registerEvents(new PlayerListener19(this), this);
        }
        // Register listener for 1.11 events if available
        if (isClassLoaded("org.bukkit.event.entity.EntityAirChangeEvent")) {
            getServer().getPluginManager().registerEvents(new PlayerListener111(this), this);
        }
        // Register tab-complete protection for 1.13+ servers
        if (isClassLoaded("org.bukkit.event.player.PlayerCommandSendEvent")) {
            getServer().getPluginManager().registerEvents(new TabCompleteListener(this), this);
        }

        // Register PlaceholderAPI expansion
        if (getServer().getPluginManager().getPlugin("PlaceholderAPI") != null) {
            new net.leaderos.auth.bukkit.helpers.AltPlaceholderExpansion(this).register();
        }
    }

    @Override
    public void onDisable() {
        if (database != null) {
            database.closeDataSource();
        }
        foliaLib.getScheduler().cancelAllTasks();
        if (authMeCompatBridge != null) {
            authMeCompatBridge.shutdown();
        }
        if (authMePluginMessageListener != null) {
            getServer().getMessenger().unregisterIncomingPluginChannel(this, "BungeeCord", authMePluginMessageListener);
        }
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, "BungeeCord");
        getServer().getMessenger().unregisterOutgoingPluginChannel(this, AuthChannel.CHANNEL);
    }

    public void setupDatabase() {
        boolean debug = getConfigFile().getSettings().getDatabase().isDebug();
        String prefix = getConfigFile().getSettings().getDatabase().getPrefix();
        if (getConfigFile().getSettings().getDatabase().getType().equalsIgnoreCase("MYSQL")) {
            database = new Mysql(this, debug, prefix);
        } else {
            database = new Sqlite(this, debug, prefix);
        }

        if (!database.initialize()) {
            getLogger().severe("Failed to initialize the database! Disabling plugin...");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        int expirationTime = getConfigFile().getSettings().getDatabase().getExpirationTime();
        if (expirationTime > 0) {
            foliaLib.getScheduler().runAsync((task) -> {
                int purged = database.purge(expirationTime);
                if (purged > 0) {
                    getLogger().info("Purged " + purged + " old IP/Alt records from the database.");
                }
            });
        }
        if (database.getBedrockLinkStore() != null) {
            foliaLib.getScheduler().runAsync((task) -> {
                int purged = database.getBedrockLinkStore().purge(System.currentTimeMillis());
                if (purged > 0) {
                    getLogger().info("Removed " + purged + " Bedrock (Xbox) bindings unused for a year.");
                }
            });
        }
    }

    public void setupFiles() {
        try {
            File configYml = new File(this.getDataFolder().getAbsolutePath(), "config.yml");
            this.configFile = loadConfigWithRecovery(Config.class, configYml);
            validateSecurityConfig();
            this.configFile.save();

            String langName = configFile.getSettings().getLang();
            Class langClass = Class.forName("net.leaderos.auth.bukkit.configuration.lang." + langName);
            @SuppressWarnings("unchecked")
            Class<Language> languageClass = langClass;
            File langYml = new File(this.getDataFolder().getAbsolutePath() + "/lang", langName + ".yml");
            this.langFile = loadConfigWithRecovery(languageClass, langYml);
            this.langFile.save();
        } catch (Exception exception) {
            getLogger().log(Level.SEVERE, "Failed to load config/language files!", exception);
        }
    }

    private void validateSecurityConfig() {
        Config.Settings settings = configFile.getSettings();
        Config.Settings.RegisterLimit limit = settings.getRegisterLimit();
        if (limit.isEnabled() && limit.getMaxAccountsPerIp() < 1) {
            getLogger().warning("register-limit is enabled but max-accounts-per-ip is below 1; forcing 1.");
            limit.setMaxAccountsPerIp(1);
        } else if (limit.getMaxAccountsPerIp() > 10000) {
            getLogger().warning("max-accounts-per-ip is too large; clamping it to 10000.");
            limit.setMaxAccountsPerIp(10000);
        }
        int ipv6Prefix = Math.max(48, Math.min(64, limit.getIpv6PrefixLength()));
        if (ipv6Prefix != limit.getIpv6PrefixLength()) {
            getLogger().warning("ipv6-prefix-length must be between 48 and 64; using " + ipv6Prefix + ".");
            limit.setIpv6PrefixLength(ipv6Prefix);
        }
        int reservationTimeout = Math.max(120, Math.min(3600, limit.getReservationTimeoutSeconds()));
        if (reservationTimeout != limit.getReservationTimeoutSeconds()) {
            getLogger().warning("reservation-timeout-seconds must be between 120 and 3600; using "
                    + reservationTimeout + ".");
            limit.setReservationTimeoutSeconds(reservationTimeout);
        }
        Config.Settings.Database databaseConfig = settings.getDatabase();
        if (databaseConfig.getPrefix() == null
                || !databaseConfig.getPrefix().matches("[A-Za-z0-9_]{1,32}")) {
            getLogger().warning("Unsafe database table prefix rejected; using leaderos_auth_.");
            databaseConfig.setPrefix("leaderos_auth_");
        }
        if (!"MYSQL".equalsIgnoreCase(databaseConfig.getType())
                && !"SQLITE".equalsIgnoreCase(databaseConfig.getType())) {
            getLogger().warning("Unknown database type; using SQLITE.");
            databaseConfig.setType("SQLITE");
        }
        if (databaseConfig.getExpirationTime() < 0) {
            databaseConfig.setExpirationTime(0);
        }
        Config.Settings.Bedrock bedrock = settings.getBedrock();
        int trustMaxAge = Math.max(1, Math.min(365, bedrock.getTrustMaxAgeDays()));
        if (trustMaxAge != bedrock.getTrustMaxAgeDays()) {
            getLogger().warning("bedrock.trust-max-age-days must be between 1 and 365; using " + trustMaxAge + ".");
            bedrock.setTrustMaxAgeDays(trustMaxAge);
        }
        int trustIdle = Math.max(1, Math.min(365, bedrock.getTrustIdleDays()));
        if (trustIdle != bedrock.getTrustIdleDays()) {
            getLogger().warning("bedrock.trust-idle-days must be between 1 and 365; using " + trustIdle + ".");
            bedrock.setTrustIdleDays(trustIdle);
        }
        String secret = settings.getProxyMessaging().getSecret();
        if (secret != null && !secret.trim().isEmpty() && !AuthChannel.isUsableSecret(secret)) {
            getLogger().warning("proxy-messaging.secret is shorter than " + AuthChannel.MIN_SECRET_LENGTH
                    + " characters and is ignored.");
        }
    }

    private <T extends eu.okaeri.configs.OkaeriConfig> T loadConfigWithRecovery(Class<T> configClass, File file) {
        try {
            return ConfigManager.create(configClass, (it) -> {
                it.withConfigurer(new YamlBukkitConfigurer());
                it.withBindFile(file);
                it.withRemoveOrphans(true);
                it.saveDefaults();
                it.load(true);
            });
        } catch (Exception e) {
            if (file.exists()) {
                // Backup the broken file and recreate from defaults
                File broken = new File(file.getParent(), file.getName().replace(".yml", ".broken.yml"));
                if (broken.exists())
                    broken.delete();
                file.renameTo(broken);
                getLogger().warning("Config file " + file.getName() + " was corrupted! Backed up to " + broken.getName()
                        + " and recreated with defaults.");
            }
            // Create fresh from defaults
            return ConfigManager.create(configClass, (it) -> {
                it.withConfigurer(new YamlBukkitConfigurer());
                it.withBindFile(file);
                it.withRemoveOrphans(true);
                it.saveDefaults();
                it.load(true);
            });
        }
    }

    private void setupCommands() {
        commandManager = BukkitCommandManager.create(this);

        commandManager.registerSuggestion(dev.triumphteam.cmd.core.suggestion.SuggestionKey.of("players"),
                (sender, context) -> {
                    return getServer().getOnlinePlayers().stream()
                            .map(org.bukkit.entity.Player::getName)
                            .collect(java.util.stream.Collectors.toList());
                });

        commandManager.registerCommand(
                new LeaderOSCommand(),
                new LoginCommand(this, "login", getConfigFile().getSettings().getLoginCommands()),
                new RegisterCommand(this, "register", getConfigFile().getSettings().getRegisterCommands()),
                new TfaCommand(this, "tfa", getConfigFile().getSettings().getTfaCommands()),
                new net.leaderos.auth.bukkit.command.AltCommand(this));

        commandManager.registerMessage(MessageKey.INVALID_ARGUMENT, (sender, invalidArgumentContext) -> ChatUtil
                .sendMessage(sender, getLangFile().getMessages().getCommand().getInvalidArgument()));

        commandManager.registerMessage(MessageKey.UNKNOWN_COMMAND, (sender, invalidArgumentContext) -> ChatUtil
                .sendMessage(sender, getLangFile().getMessages().getCommand().getUnknownCommand()));

        commandManager.registerMessage(MessageKey.NOT_ENOUGH_ARGUMENTS, (sender, invalidArgumentContext) -> ChatUtil
                .sendMessage(sender, getLangFile().getMessages().getCommand().getNotEnoughArguments()));

        commandManager.registerMessage(MessageKey.TOO_MANY_ARGUMENTS, (sender, invalidArgumentContext) -> ChatUtil
                .sendMessage(sender, getLangFile().getMessages().getCommand().getTooManyArguments()));

        commandManager.registerMessage(BukkitMessageKey.NO_PERMISSION, (sender, invalidArgumentContext) -> ChatUtil
                .sendMessage(sender, getLangFile().getMessages().getCommand().getNoPerm()));
    }

    /**
     * Asks the proxy to send an authenticated player to {@code server} (signed message).
     */
    public void sendPlayerToServer(Player player, String server) {
        proxyMessenger.sendConnect(player, server);
    }

    /**
     * Reports the current login state of a player to the proxy (signed message).
     */
    public void sendStatus(Player player) {
        proxyMessenger.sendStatus(player);
    }

    /**
     * Sends the player on after authentication when send-after-auth is enabled. With
     * return-to-requested-server on the proxy, the server the player asked for wins.
     */
    public void sendAfterAuth(Player player) {
        Config.Settings.SendAfterAuth sendAfterAuth = getConfigFile().getSettings().getSendAfterAuth();
        if (!sendAfterAuth.isEnabled()) {
            return;
        }
        String server = sendAfterAuth.getServer();
        foliaLib.getScheduler().runLater(() -> sendPlayerToServer(player, server), 20L);
    }

    public boolean isBehindProxy() {
        return proxyMessenger != null && proxyMessenger.isBehindProxy();
    }

    public boolean isAuthenticated(Player player) {
        GameSessionResponse response = sessions.get(player.getName());
        return response != null && response.getState() == SessionState.AUTHENTICATED;
    }

    public void forceAuthenticate(Player player) {
        GameSessionResponse session = sessions.get(player.getName());
        if (session == null || session.getState() == SessionState.AUTHENTICATED) {
            return;
        }

        session.setState(SessionState.AUTHENTICATED);

        if (getConfigFile().getSettings().isShowTitle()) {
            net.leaderos.auth.bukkit.helpers.TitleUtil.clearTitle(player);
        }

        if (getConfigFile().getSettings().getBossBar().isEnabled()) {
            net.leaderos.auth.bukkit.helpers.BossBarUtil.hideBossBar(player);
        }

        sendStatus(player);
        authMeCompatBridge.callLogin(player);
    }

    /**
     * A Bedrock player whose Xbox session was confirmed after the join: same result as a password login.
     */
    public void completeTrustedBedrockLogin(Player player) {
        GameSessionResponse session = sessions.get(player.getName());
        if (session == null || session.isAuthenticated()) {
            return;
        }
        ChatUtil.sendMessage(player, getLangFile().getMessages().getLogin().getBedrockTrusted());
        ChatUtil.sendConsoleInfo(player.getName() + " logged in with the Xbox account bound to it.");
        String ip = player.getAddress() != null ? player.getAddress().getAddress().getHostAddress() : "";
        Runnable finishAuthentication = () -> {
            forceAuthenticate(player);
            sendAfterAuth(player);
        };
        if (ip.isEmpty()) {
            finishAuthentication.run();
        } else {
            altAccountManager.admitThen(player, ip, finishAuthentication);
        }
    }

    public void forceUnauthenticate(Player player) {
        GameSessionResponse session = sessions.get(player.getName());
        if (session == null || session.getState() != SessionState.AUTHENTICATED) {
            return;
        }

        session.setState(session.getToken() == null ? SessionState.LOGIN_REQUIRED : SessionState.TFA_REQUIRED);

        sendStatus(player);
        authMeCompatBridge.callLogout(player);
    }

    public void cacheAllowedCommands() {
        allowedCommands = Lists.newArrayList();
        allowedCommands.addAll(getConfigFile().getSettings().getLoginCommands());
        allowedCommands.addAll(getConfigFile().getSettings().getRegisterCommands());
        allowedCommands.addAll(getConfigFile().getSettings().getTfaCommands());
    }

    private void registerLoggerFilters(Filter... filters) {
        org.apache.logging.log4j.Logger rootLogger = LogManager.getRootLogger();
        if (!(rootLogger instanceof Logger)) {
            // in case the root logger is not the expected instance of Logger, just return
            // because there is something wrong
            return;
        }

        Logger logger = (Logger) rootLogger;
        for (Filter filter : filters) {
            // register all filters onto the root logger
            logger.addFilter(filter);
        }
    }

    /**
     * Returns whether the class exists in the current class loader.
     *
     * @param className the class name to check
     *
     * @return true if the class is loaded, false otherwise
     */
    public static boolean isClassLoaded(String className) {
        try {
            Class.forName(className);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    public void checkUpdate() {
        foliaLib.getScheduler().runAsync((task) -> {
            PluginUpdater updater = new PluginUpdater(getDescription().getVersion());
            try {
                if (updater.checkForUpdates()) {
                    String msg = ChatUtil.replacePlaceholders(
                            Bukkit.getInstance().getLangFile().getMessages().getUpdate(),
                            new Placeholder("%version%", updater.getLatestVersion()));
                    ChatUtil.sendMessage(org.bukkit.Bukkit.getConsoleSender(), msg);
                }
            } catch (Exception ignored) {
            }
        });
    }

}
