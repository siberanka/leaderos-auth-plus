package net.leaderos.auth.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import eu.okaeri.configs.ConfigManager;
import eu.okaeri.configs.yaml.snakeyaml.YamlSnakeYamlConfigurer;
import lombok.Getter;
import lombok.Setter;
import net.elytrium.limboapi.api.Limbo;
import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.chunk.VirtualWorld;
import net.elytrium.limboapi.api.command.LimboCommandMeta;
import net.elytrium.limboapi.api.file.BuiltInWorldFileType;
import net.elytrium.limboapi.api.file.WorldFile;
import net.elytrium.limboapi.api.player.GameMode;
import net.kyori.adventure.text.Component;
import net.leaderos.auth.shared.helpers.Placeholder;
import net.leaderos.auth.shared.helpers.PluginUpdater;
import net.leaderos.auth.velocity.commands.LeaderOSCommand;
import net.leaderos.auth.velocity.configuration.Config;
import net.leaderos.auth.velocity.configuration.Language;
import net.leaderos.auth.velocity.helpers.ChatUtil;
import net.leaderos.auth.velocity.helpers.DebugVelocity;
import net.leaderos.auth.velocity.listener.ConnectionListener;
import net.leaderos.auth.velocity.listener.AltGuardListener;
import net.leaderos.auth.shared.Shared;
import net.leaderos.auth.shared.helpers.UrlUtil;
import net.leaderos.auth.velocity.listener.IpConnectionLimitListener;
import net.leaderos.auth.velocity.database.Database;
import net.leaderos.auth.velocity.database.Mysql;
import net.leaderos.auth.velocity.database.Sqlite;
import net.leaderos.auth.velocity.helpers.AltAccountManager;
import net.leaderos.auth.velocity.helpers.BedrockTrust;
import net.leaderos.auth.shared.messaging.AuthChannel;
import net.leaderos.auth.shared.messaging.ReplayGuard;
import net.leaderos.auth.shared.messaging.SecretDiscovery;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import org.bstats.velocity.Metrics;
import org.slf4j.Logger;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Main class of velocity
 */
@Getter
@Setter
@Plugin(id = "leaderosauth", name = "LeaderOS-Auth", version = "1.2.0-siberanka", url = "https://leaderos.net", description = "LeaderOS Auth for Velocity", authors = {
        "leaderos", "efekurbann", "siberanka" }, dependencies = { @Dependency(id = "limboapi"),
        @Dependency(id = "floodgate", optional = true) })
public class Velocity {

    /**
     * Instance of plugin
     */
    @Getter
    private static Velocity instance;
    /**
     * Instance of server
     */
    private final ProxyServer server;
    /**
     * Logger of server
     */
    private final Logger logger;

    /**
     * Data directory of server
     */
    private final Path dataDirectory;
    /**
     * bStats metrics
     */
    private final Metrics.Factory metricsFactory;
    /**
     * Config file of plugin
     */
    private Config configFile;
    /**
     * Lang file of plugin
     */
    private Language langFile;
    @Getter
    private CommandManager commandManager;
    /**
     * Shared holder
     */
    private Shared shared;
    @Getter
    private LimboFactory factory;
    @Getter
    private Limbo limboServer;
    @Getter
    private Database database;
    @Getter
    private AltAccountManager altAccountManager;
    /**
     * Authenticated connections by lowercase name. The value is the connection itself, so an entry can
     * never carry over to a later connection that uses the same name.
     */
    private final java.util.Map<String, Player> authenticatedPlayers = new java.util.concurrent.ConcurrentHashMap<>();
    @Getter
    private final ReplayGuard replayGuard = new ReplayGuard();
    @Getter
    private volatile List<AuthChannel.Key> messagingKeys = Collections.emptyList();
    @Getter
    private BedrockTrust bedrockTrust;

    /**
     * Constructor of main class
     *
     * @param server         proxyserver
     * @param logger         logger class
     * @param dataDirectory  data path
     * @param metricsFactory bStats metrics
     */
    @Inject
    public Velocity(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory,
            Metrics.Factory metricsFactory) {
        instance = this;
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
        this.metricsFactory = metricsFactory;
    }

    /**
     * onEnable event of velocity
     *
     * @param event of startup
     */
    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        commandManager = getServer().getCommandManager();
        setupFiles();

        this.shared = new Shared(
                UrlUtil.format(getConfigFile().getSettings().getUrl()),
                getConfigFile().getSettings().getApiKey(),
                new DebugVelocity());

        if (getConfigFile().getSettings().getUrl().equals("https://yourwebsite.com")) {
            getLogger()
                    .warn("You have not set the API URL in the config.yml file. Please set it to your LeaderOS URL.");
        } else if (getConfigFile().getSettings().getUrl().startsWith("http://")) {
            getLogger().warn(
                    "You are using an insecure URL (http://) for the API. Please use https:// for security reasons.");
        }

        CommandMeta commandMeta = Velocity.getInstance().getCommandManager().metaBuilder("leaderosauth")
                .plugin(Velocity.getInstance())
                .build();
        Velocity.getInstance().getCommandManager().register(commandMeta, new LeaderOSCommand());

        // bStats
        metricsFactory.make(this, 26806);

        this.factory = (LimboFactory) this.server.getPluginManager().getPlugin("limboapi")
                .flatMap(PluginContainer::getInstance).orElseThrow();

        createServer();

        this.server.getEventManager().register(this, new ConnectionListener(this));
        this.server.getEventManager().register(this, new AltGuardListener(this));
        this.server.getEventManager().register(this, new IpConnectionLimitListener(this));

        // Signed messages from LeaderOS Auth on backend servers, if any backend runs it
        loadMessagingKeys();
        warnAboutForwarding();
        this.server.getChannelRegistrar().register(MinecraftChannelIdentifier.from(AuthChannel.CHANNEL));
        this.server.getEventManager().register(this, new net.leaderos.auth.velocity.listener.PluginMessageListener(this));

        // Initialize database for alt account tracking
        setupDatabase();
        this.bedrockTrust = new BedrockTrust(this);
        if (configFile.getSettings().getBedrock().isTrustXbox() && !BedrockTrust.isFloodgateAvailable()) {
            logger.warn("bedrock.trust-xbox needs Floodgate on this proxy; Bedrock players log in with passwords.");
        }
    }

    public boolean isAuthenticated(Player player) {
        return player != null && authenticatedPlayers.get(player.getUsername().toLowerCase(Locale.ROOT)) == player;
    }

    public void setAuthenticated(Player player, boolean authenticated) {
        if (player == null) {
            return;
        }
        String key = player.getUsername().toLowerCase(Locale.ROOT);
        if (authenticated) {
            authenticatedPlayers.put(key, player);
        } else {
            authenticatedPlayers.remove(key, player);
        }
    }

    /**
     * Legacy or no forwarding lets anyone who reaches a backend port claim any name and skip the limbo;
     * modern (or BungeeGuard) forwarding signs what the proxy tells the backends.
     */
    private void warnAboutForwarding() {
        String mode = SecretDiscovery.velocityForwardingMode(Paths.get("").toAbsolutePath());
        if ("legacy".equals(mode) || "none".equals(mode)) {
            logger.error("player-info-forwarding-mode is \"" + mode + "\". Anyone who can reach a backend port "
                    + "directly can join it as any player and skip the auth limbo. Use \"modern\" forwarding "
                    + "(or BungeeGuard) and let only the proxy reach the backend ports.");
        }
    }

    private void loadMessagingKeys() {
        String configured = configFile.getSettings().getMessaging().getSecret();
        if (configured != null && !configured.trim().isEmpty() && !AuthChannel.isUsableSecret(configured)) {
            logger.warn("messaging.secret is shorter than " + AuthChannel.MIN_SECRET_LENGTH
                    + " characters and is ignored.");
        }
        messagingKeys = SecretDiscovery.keys(SecretDiscovery.velocity(Paths.get("").toAbsolutePath(), configured));
    }

    private void setupDatabase() {
        Config.Settings.Database dbConfig = configFile.getSettings().getDatabase();
        boolean securityRequired = configFile.getSettings().getRegisterLimit().isEnabled();
        this.altAccountManager = new AltAccountManager(this);

        String type = dbConfig.getType().toUpperCase();
        if (type.equals("MYSQL")) {
            this.database = new Mysql(logger, dbConfig.isDebug(), dbConfig.getPrefix(),
                    dbConfig.getMysqlHostname(), Integer.parseInt(dbConfig.getMysqlPort()),
                    dbConfig.getMysqlDatabase(), dbConfig.getMysqlUsername(),
                    dbConfig.getMysqlPassword(), dbConfig.getJdbcurlProperties());
        } else {
            this.database = new Sqlite(logger, dbConfig.isDebug(), dbConfig.getPrefix(),
                    dataDirectory.toFile());
        }
        this.database.setIpv6PrefixLength(
                configFile.getSettings().getRegisterLimit().getIpv6PrefixLength());

        if (!this.database.initialize()) {
            logger.error("Failed to initialize database for account security!");
            this.database = null;
            if (securityRequired) {
                throw new IllegalStateException(
                        "Registration limit is enabled but its security database could not be initialized");
            }
            return;
        }

        logger.info("Alt account tracking initialized with " + type + " database.");

        if (this.database.getBedrockLinkStore() != null) {
            int purgedLinks = this.database.getBedrockLinkStore().purge(System.currentTimeMillis());
            if (purgedLinks > 0) {
                logger.info("Removed " + purgedLinks + " Bedrock (Xbox) bindings unused for a year.");
            }
        }

        // Auto-purge old records
        int expiration = dbConfig.getExpirationTime();
        if (expiration > 0) {
            int purged = this.database.purge(expiration);
            if (purged > 0) {
                logger.info("Purged " + purged + " old alt records (older than " + expiration + " days).");
            }
        }
    }

    /**
     * onDisable event of velocity
     *
     * @param event of disable
     */
    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (database != null) {
            database.closeDataSource();
        }
    }

    /**
     * Setups config, lang and modules file file
     */
    public void setupFiles() {
        try {
            File configYml = new File(getDataDirectory().toFile().getAbsolutePath(), "config.yml");
            this.configFile = loadConfigWithRecovery(Config.class, configYml);
            validateSecurityConfig();
            this.configFile.save();

            String langName = configFile.getSettings().getLang();
            Class langClass = Class.forName("net.leaderos.auth.velocity.configuration.lang." + langName);
            @SuppressWarnings("unchecked")
            Class<Language> languageClass = langClass;
            File langYml = new File(getDataDirectory().toFile().getAbsolutePath() + "/lang", langName + ".yml");
            this.langFile = loadConfigWithRecovery(languageClass, langYml);
            this.langFile.save();
        } catch (Exception exception) {
            getLogger().error("Failed to load config/language files!", exception);
        }
    }

    private void validateSecurityConfig() {
        Config.Settings settings = configFile.getSettings();
        Config.Settings.RegisterLimit limit = settings.getRegisterLimit();
        if (limit.isEnabled() && limit.getMaxAccountsPerIp() < 1) {
            logger.warn("register-limit is enabled but max-accounts-per-ip is below 1; forcing 1.");
            limit.setMaxAccountsPerIp(1);
        } else if (limit.getMaxAccountsPerIp() > 10000) {
            logger.warn("max-accounts-per-ip is too large; clamping it to 10000.");
            limit.setMaxAccountsPerIp(10000);
        }
        int ipv6Prefix = Math.max(48, Math.min(64, limit.getIpv6PrefixLength()));
        if (ipv6Prefix != limit.getIpv6PrefixLength()) {
            logger.warn("ipv6-prefix-length must be between 48 and 64; using " + ipv6Prefix + ".");
            limit.setIpv6PrefixLength(ipv6Prefix);
        }
        int reservationTimeout = Math.max(120, Math.min(3600, limit.getReservationTimeoutSeconds()));
        if (reservationTimeout != limit.getReservationTimeoutSeconds()) {
            logger.warn("reservation-timeout-seconds must be between 120 and 3600; using "
                    + reservationTimeout + ".");
            limit.setReservationTimeoutSeconds(reservationTimeout);
        }
        Config.Settings.Database databaseConfig = settings.getDatabase();
        if (databaseConfig.getPrefix() == null
                || !databaseConfig.getPrefix().matches("[A-Za-z0-9_]{1,32}")) {
            logger.warn("Unsafe database table prefix rejected; using leaderos_auth_.");
            databaseConfig.setPrefix("leaderos_auth_");
        }
        if (!"MYSQL".equalsIgnoreCase(databaseConfig.getType())
                && !"SQLITE".equalsIgnoreCase(databaseConfig.getType())) {
            logger.warn("Unknown database type; using SQLITE.");
            databaseConfig.setType("SQLITE");
        }
        if (databaseConfig.getExpirationTime() < 0) {
            databaseConfig.setExpirationTime(0);
        }
        Config.Settings.Bedrock bedrock = settings.getBedrock();
        int trustMaxAge = Math.max(1, Math.min(365, bedrock.getTrustMaxAgeDays()));
        if (trustMaxAge != bedrock.getTrustMaxAgeDays()) {
            logger.warn("bedrock.trust-max-age-days must be between 1 and 365; using " + trustMaxAge + ".");
            bedrock.setTrustMaxAgeDays(trustMaxAge);
        }
        int trustIdle = Math.max(1, Math.min(365, bedrock.getTrustIdleDays()));
        if (trustIdle != bedrock.getTrustIdleDays()) {
            logger.warn("bedrock.trust-idle-days must be between 1 and 365; using " + trustIdle + ".");
            bedrock.setTrustIdleDays(trustIdle);
        }
        bedrock.setFormDelayMillis(Math.max(0L, Math.min(30_000L, bedrock.getFormDelayMillis())));
        try {
            int port = Integer.parseInt(databaseConfig.getMysqlPort());
            if (port < 1 || port > 65535) {
                throw new NumberFormatException("out of range");
            }
        } catch (NumberFormatException exception) {
            logger.warn("Invalid MySQL port; using 3306.");
            databaseConfig.setMysqlPort("3306");
        }
    }

    public synchronized void reloadConfiguration() {
        setupFiles();
        if (database != null) {
            database.closeDataSource();
        }
        database = null;
        altAccountManager = null;
        setupDatabase();
        Shared.setLink(UrlUtil.format(configFile.getSettings().getUrl()));
        Shared.setApiKey(configFile.getSettings().getApiKey());
        loadMessagingKeys();
    }

    private <T extends eu.okaeri.configs.OkaeriConfig> T loadConfigWithRecovery(Class<T> configClass, File file) {
        try {
            return ConfigManager.create(configClass, (it) -> {
                it.withConfigurer(new YamlSnakeYamlConfigurer());
                it.withBindFile(file);
                it.withRemoveOrphans(true);
                it.saveDefaults();
                it.load(true);
            });
        } catch (Exception e) {
            if (file.exists()) {
                File broken = new File(file.getParent(), file.getName().replace(".yml", ".broken.yml"));
                if (broken.exists())
                    broken.delete();
                file.renameTo(broken);
                getLogger().warn("Config file " + file.getName() + " was corrupted! Backed up to " + broken.getName()
                        + " and recreated with defaults.");
            }
            return ConfigManager.create(configClass, (it) -> {
                it.withConfigurer(new YamlSnakeYamlConfigurer());
                it.withBindFile(file);
                it.withRemoveOrphans(true);
                it.saveDefaults();
                it.load(true);
            });
        }
    }

    private void createServer() {
        VirtualWorld world;
        long worldTime = 0;

        // Custom world
        if (configFile.getSettings().getCustomWorld().isEnabled()) {
            worldTime = configFile.getSettings().getCustomWorld().getWorldTicks();

            try {
                world = this.factory.createVirtualWorld(
                        Dimension.OVERWORLD,
                        configFile.getSettings().getCustomWorld().getSpawnLocation().getX(),
                        configFile.getSettings().getCustomWorld().getSpawnLocation().getY(),
                        configFile.getSettings().getCustomWorld().getSpawnLocation().getZ(),
                        (float) configFile.getSettings().getCustomWorld().getSpawnLocation().getYaw(),
                        (float) configFile.getSettings().getCustomWorld().getSpawnLocation().getPitch());
                Path path = this.dataDirectory.resolve(configFile.getSettings().getCustomWorld().getFile());
                WorldFile file = this.factory.openWorldFile(BuiltInWorldFileType.WORLDEDIT_SCHEM, path);
                file.toWorld(this.factory, world, 0, 0, 0, configFile.getSettings().getCustomWorld().getLightLevel());
            } catch (Exception e) {
                throw new IllegalArgumentException(e);
            }
        } else {
            // Empty World
            world = this.factory.createVirtualWorld(Dimension.THE_END, 0, 256, 0, 0, 0);
        }

        limboServer = factory.createLimbo(world)
                .setName("LeaderOS-Auth")
                .setWorldTime(worldTime)
                .setGameMode(GameMode.ADVENTURE);

        for (String command : this.configFile.getSettings().getLoginCommands()) {
            limboServer.registerCommand(new LimboCommandMeta(Collections.singleton(command)));
        }

        for (String command : this.configFile.getSettings().getRegisterCommands()) {
            limboServer.registerCommand(new LimboCommandMeta(Collections.singleton(command)));
        }

        for (String command : this.configFile.getSettings().getTfaCommands()) {
            limboServer.registerCommand(new LimboCommandMeta(Collections.singleton(command)));
        }
    }

    public void checkUpdate() {
        Velocity.getInstance().getServer().getScheduler().buildTask(Velocity.getInstance(), () -> {
            PluginUpdater updater = new PluginUpdater("1.2.0-siberanka");
            try {
                if (updater.checkForUpdates()) {
                    Component msg = ChatUtil.replacePlaceholders(
                            Velocity.getInstance().getLangFile().getMessages().getUpdate(),
                            new Placeholder("%version%", updater.getLatestVersion()));
                    ChatUtil.sendMessage(getServer().getConsoleCommandSource(), msg);
                }
            } catch (Exception ignored) {
            }
        }).schedule();
    }
}
