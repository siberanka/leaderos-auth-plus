package net.leaderos.auth.velocity.configuration;

import eu.okaeri.configs.OkaeriConfig;
import eu.okaeri.configs.annotation.Comment;
import eu.okaeri.configs.annotation.NameModifier;
import eu.okaeri.configs.annotation.NameStrategy;
import eu.okaeri.configs.annotation.Names;
import lombok.Getter;
import lombok.Setter;
import net.kyori.adventure.bossbar.BossBar;
import net.leaderos.auth.shared.enums.DebugMode;
import net.leaderos.auth.shared.enums.RegisterSecondArg;
import net.leaderos.auth.shared.security.AltGuardPolicy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Main config file
 */
@Getter
@Setter
@Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
public class Config extends OkaeriConfig {

        /**
         * Settings menu of config
         */
        @Comment("Main settings")
        private Settings settings = new Settings();

        /**
         * Settings configuration of config
         */
        @Getter
        @Setter
        public static class Settings extends OkaeriConfig {
                @Comment("Language of plugin")
                private String lang = "en";

                @Comment("Url of your website")
                private String url = "https://yourwebsite.com";

                @Comment({
                                "API Key for request",
                                "You can get your API key from Dashboard > API",
                })
                private String apiKey = "YOUR_API_KEY";

                @Comment({
                                "Debug mode for API requests.",
                                "Available modes:",
                                "DISABLED: No debug messages",
                                "ENABLED: All debug messages",
                                "ONLY_ERRORS: Only error messages"
                })
                private DebugMode debugMode = DebugMode.ONLY_ERRORS;

                @Comment({
                                "Should session system be enabled?",
                                "If enabled, players will be able to join the server without authentication if they succeeded an auth before (with the same IP)."
                })
                private boolean session = true;

                @Comment("Should unregistered players be kicked immediately?")
                private boolean kickNonRegistered = false;

                @Comment("Should players be kicked if they fail to log in with the wrong password?")
                private boolean kickOnWrongPassword = true;

                @Comment("How many seconds should players who fail to log in or register be given before they are kicked?")
                private int authTimeout = 60; // in seconds

                @Comment("How many seconds should players wait before sending another command?")
                private int commandCooldown = 3; // in seconds

                @Comment("Minimum password length for registration.")
                private int minPasswordLength = 5;

                @Comment({
                                "Second argument the /register command should take:",
                                "PASSWORD_CONFIRM: password confirmation (/register <password> <password>)",
                                "EMAIL: email address (/register <password> <email>)"
                })
                private RegisterSecondArg registerSecondArg = RegisterSecondArg.PASSWORD_CONFIRM;

                @Comment({
                                "Maximum number of players that can join from the same IP address.",
                                "Set to 0 to disable this feature."
                })
                private int maxJoinPerIP = 0;

                @Comment({
                                "Email verification settings",
                                "To use this feature, make sure the Email Verification module is enabled on your website."
                })
                private EmailVerification emailVerification = new EmailVerification();

                @Getter
                @Setter
                public static class EmailVerification extends OkaeriConfig {
                        @Comment("Should unverified players be kicked?")
                        private boolean kickNonVerified = false;

                        @Comment("Should players be kicked immediately after registration to verify their email?")
                        private boolean kickAfterRegister = false;
                }

                @Comment("Should the title messages be shown to players?")
                private boolean showTitle = true;

                @Comment({
                                "Messages from LeaderOS Auth on backend servers (login status, send-after-auth), if any",
                                "backend runs it, are signed (HMAC-SHA256, timestamp, single-use nonce)."
                })
                private Messaging messaging = new Messaging();

                @Getter
                @Setter
                public static class Messaging extends OkaeriConfig {
                        @Comment({
                                        "Shared secret (16+ characters); the same value as proxy-messaging.secret on the backends.",
                                        "Empty: use the Velocity forwarding secret (modern/bungeeguard forwarding). Never publish it."
                        })
                        private String secret = "";
                }

                @Comment("Bedrock (Floodgate) settings")
                private Bedrock bedrock = new Bedrock();

                @Getter
                @Setter
                public static class Bedrock extends OkaeriConfig {
                        @Comment({
                                        "Show login/register/TFA forms to Bedrock players in the auth limbo.",
                                        "Requires Floodgate on this proxy."
                        })
                        private boolean forms = true;

                        @Comment("Delay before the first form is shown (milliseconds)")
                        private long formDelayMillis = 2000L;

                        @Comment({
                                        "Log Bedrock players in without a password when the account is bound to their Xbox",
                                        "account (XUID). An account is bound when a Floodgate player registers or logs in with",
                                        "its password (and TFA); another Xbox account can never take over a binding.",
                                        "Checked through the Floodgate API, never by name prefix.",
                                        "A trusted login skips the password and the TFA prompt: Xbox Live sign-in is the factor."
                        })
                        private boolean trustXbox = false;

                        @Comment({
                                        "Bedrock session (AuthMe style, only for the Xbox login above): days without any",
                                        "login after which the password is required again. Every Xbox login and every",
                                        "logout extends it. Range 1-365. The panel session (session:) is not affected."
                        })
                        private int trustIdleDays = 7;

                        @Comment({
                                        "The password is required at least every this many days, even for players who",
                                        "keep logging in, so they keep their password and website account. Range 1-365."
                        })
                        private int trustMaxAgeDays = 30;
                }

                @Comment("Bossbar settings")
                private BossBar bossBar = new BossBar();

                @Getter
                @Setter
                public static class BossBar extends OkaeriConfig {
                        @Comment("Should bossbar be enabled?")
                        private boolean enabled = false;

                        @Comment({
                                        "Bossbar color",
                                        "AUTO: The color will change based on the remaining time.",
                                        "Available colors: PINK, BLUE, RED, GREEN, YELLOW, PURPLE, WHITE, BLACK, AUTO"
                        })
                        private String color = "AUTO";

                        @Comment({
                                        "Bossbar style",
                                        "Available styles: PROGRESS, NOTCHED_6, NOTCHED_10, NOTCHED_12, NOTCHED_20"
                        })
                        private net.kyori.adventure.bossbar.BossBar.Overlay style = net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS;
                }

                @Comment("Custom world settings")
                private CustomWorld customWorld = new CustomWorld();

                @Getter
                @Setter
                public static class CustomWorld extends OkaeriConfig {
                        @Comment("Should custom world be enabled?")
                        private boolean enabled = false;

                        @Comment({
                                        "Schematic file in the plugin folder",
                                        "Upload your schematic file into /plugins/leaderosauth folder",
                        })
                        private String file = "world.schem";

                        @Comment("World time in ticks (24000 ticks == 1 in-game day)")
                        private long worldTicks = 1000L;

                        @Comment("World light level (from 0 to 15)")
                        private int lightLevel = 15;

                        @Comment("Spawn location of the world")
                        private SpawnLocation spawnLocation = new SpawnLocation();

                        @Getter
                        @Setter
                        public static class SpawnLocation extends OkaeriConfig {
                                private double x = 0;
                                private double y = 0;
                                private double z = 0;
                                private double yaw = 0;
                                private double pitch = 0;
                        }
                }

                @Comment("List of commands that will be used to log in")
                private List<String> loginCommands = List.of("login", "log", "l", "giris", "giriş", "gir");

                @Comment("List of commands that will be used to register")
                private List<String> registerCommands = List.of("register", "reg", "kayit", "kayıt", "kaydol");

                @Comment("List of commands that will be used to tfa")
                private List<String> tfaCommands = List.of("tfa", "2fa");

                @Comment("Discord Webhook settings for Alt Account tracking")
                private Discord discord = new Discord();

                @Getter
                @Setter
                public static class Discord extends OkaeriConfig {
                        @Comment("Should Discord webhook notifications be enabled?")
                        private boolean enabled = true;

                        @Comment("Discord Webhook URL")
                        private String webhookUrl = "";

                        @Comment({ "Avatar URL of the webhook bot",
                                        "Placeholders: {creator}, {player}, {content}, {server}" })
                        private String avatarUrl = "https://minotar.net/helm/{player}/100.png";

                        @Comment({ "Thumbnail URL of the embed message (Optional)",
                                        "Placeholders: {creator}, {player}, {content}, {server}" })
                        private String embedThumbnailUrl = "";

                        @Comment("Color of the embed message (Decimal format)")
                        private int embedColor = 16711680;
                }

                @Comment("Registration Limit settings per IP")
                private RegisterLimit registerLimit = new RegisterLimit();

                @Getter
                @Setter
                public static class RegisterLimit extends OkaeriConfig {
                        @Comment("Should IP based registration limit be enabled?")
                        private boolean enabled = true;

                        @Comment("Maximum number of accounts per IP address")
                        private int maxAccountsPerIp = 3;

                        @Comment({
                                        "IPv6 addresses are grouped by this network prefix to stop privacy-address rotation.",
                                        "Security range: 48-64. Recommended: 64"
                        })
                        private int ipv6PrefixLength = 64;

                        @Comment({
                                        "How long an in-flight registration keeps its atomic slot (seconds).",
                                        "Security range: 120-3600. Recommended: 600"
                        })
                        private int reservationTimeoutSeconds = 600;
                }

                @Comment("Database connection settings")
                private Database database = new Database();

                @Getter
                @Setter
                public static class Database extends OkaeriConfig {

                        @Comment("Database type: SQLITE, MYSQL")
                        private String type = "SQLITE";

                        @Comment("Auto-purge old records after this many days (0 to disable)")
                        private int expirationTime = 60;

                        @Comment("MySQL Hostname (Required if type is MYSQL)")
                        private String mysqlHostname = "localhost";

                        @Comment("MySQL Port (Required if type is MYSQL)")
                        private String mysqlPort = "3306";

                        @Comment("MySQL Database Name (Required if type is MYSQL)")
                        private String mysqlDatabase = "minecraft";

                        @Comment("MySQL Username (Required if type is MYSQL)")
                        private String mysqlUsername = "root";

                        @Comment("MySQL Password (Required if type is MYSQL)")
                        private String mysqlPassword = "";

                        @Comment("MySQL JDBC URL Properties (Optional)")
                        private String jdbcurlProperties = "?useSSL=false&autoReconnect=true";

                        @Comment("Table prefix for Database")
                        private String prefix = "leaderos_auth_";

                        @Comment("Enable debug mode for database statements?")
                        private boolean debug = false;
                }

                @Comment("Alt Account Tracking settings")
                private AltTracker altTracker = new AltTracker();

                @Comment("Settings for authenticated account admission")
                private AltGuard altGuard = new AltGuard();

                @Getter
                @Setter
                public static class AltGuard extends OkaeriConfig {
                        @Comment("Enable account admission checks")
                        private boolean enabled = false;
                        @Comment("Number of days of network history to consider")
                        private int windowDays = 30;
                        @Comment({"Action for each account rank (NONE, WARN, TITLE, DENY, KICK or BAN). The first refusing rank sets the",
                                        "limit: with '4': DENY a player keeps at most 3 accounts. Accounts that existed before 1.3.2, or that",
                                        "logged in while the guard was disabled, are trusted and only warned. A new account, or a login that",
                                        "would merge account histories, is let in only while it is among the oldest accounts up to the limit"})
                        private Map<String, String> actions = defaultActions();
                        @Comment({"Addresses used by at least this many admitted accounts within the window are treated as shared",
                                        "(mobile carrier NAT, cafe, VPN) and ignored. 0 means the default (8); maximum 256; never below limit + 1"})
                        private int sharedIpThreshold = 8;
                        @Comment({"ENFORCE applies the actions. MONITOR never refuses, kicks or bans: accounts that would be",
                                        "are let in (not recorded) and logged to the console, to tune the limits first. Existing bans stay"})
                        private String mode = "ENFORCE";
                        @Comment("Account names exempt from admission checks")
                        private List<String> exemptAccounts = new ArrayList<>();
                        @Comment("Punishment provider settings")
                        private Ban ban = new Ban();

                        private static Map<String, String> defaultActions() {
                                Map<String, String> defaults = new LinkedHashMap<>();
                                defaults.put("2", "WARN");
                                defaults.put("3", "TITLE");
                                defaults.put("4", "DENY");
                                return defaults;
                        }

                        public AltGuardPolicy toPolicy() {
                                return new AltGuardPolicy(enabled, windowDays,
                                                AltGuardPolicy.parseActions(actions), exemptAccounts, sharedIpThreshold,
                                                "MONITOR".equalsIgnoreCase(mode == null ? "" : mode.trim()),
                                                ban != null && ban.isEnabled());
                        }

                        @Getter
                        @Setter
                        public static class Ban extends OkaeriConfig {
                                @Comment({"Allow BAN actions. When false (default) a BAN rank only refuses the account, like DENY.",
                                                "Bans are only ever given to never admitted accounts after they authenticate"})
                                private boolean enabled = false;
                                @Comment("Provider: AUTO, AUTH, LITEBANS or COMMAND")
                                private String provider = "AUTO";
                                @Comment("Duration: permanent or a number followed by m, h or d")
                                private String duration = "permanent";
                                @Comment("Reason shown on the ban screen")
                                private String reason = "Multiple accounts";
                                @Comment("Console command template for the COMMAND provider")
                                private String command = "ban {player} {reason}";
                        }
                }

                @Getter
                @Setter
                public static class AltTracker extends OkaeriConfig {
                        @Comment("Enable Alt Logger (alt account detection in database)")
                        private boolean enabled = true;
                }

                @Comment({
                        "Release check against this plugin's GitLab project (GitHub as a fallback), at startup and every 12 hours.",
                        "Only the version number is read; nothing is downloaded or installed automatically.",
                        "The console is always told. With notify-admins, players with leaderos.auth.update.notify",
                        "are told too, but only after they have logged in."
                })
                private UpdateCheck updateCheck = new UpdateCheck();

                @Getter
                @Setter
                public static class UpdateCheck extends OkaeriConfig {
                        @Comment("Check for new releases?")
                        private boolean enabled = true;
                        @Comment("Tell players with the permission after they log in?")
                        private boolean notifyAdmins = true;
                }

                @Comment("Blacklist of passwords that cannot be used")
                private List<String> unsafePasswords = List.of("123456", "password", "qwerty", "123456789", "help",
                                "sifre", "12345", "asd123", "qwe123");
        }
}
