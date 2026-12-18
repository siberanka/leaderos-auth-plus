package net.leaderos.auth.velocity.configuration;

import com.google.common.collect.Lists;
import eu.okaeri.configs.OkaeriConfig;
import eu.okaeri.configs.annotation.Comment;
import eu.okaeri.configs.annotation.NameModifier;
import eu.okaeri.configs.annotation.NameStrategy;
import eu.okaeri.configs.annotation.Names;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * Language configuration class
 */
@Getter
@Setter
@Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
public class Language extends OkaeriConfig {

        /**
         * Settings menu of config
         */
        @Comment("Main settings")
        private Messages messages = new Messages();

        /**
         * Messages of plugin
         */
        @Getter
        @Setter
        public static class Messages extends OkaeriConfig {

                @Comment("Prefix of messages")
                private String prefix = "&3LeaderOS-Auth &8»";

                private String updateAvailable = "{prefix} &eA new LeaderOS Auth Plus release is available: &a{latest} &7(installed: {current})";

                private String updateDownload = "{prefix} &7Release notes and downloads: &f{url}";

                private String wait = "{prefix} &cYou are sending commands too quickly. Please wait a moment.";

                private String anErrorOccurred = "{prefix} &cAn error occurred while processing your request. Please try again later.";

                private List<String> kickTimeout = List.of(
                                "&cYou have been kicked due to inactivity.",
                                "&cPlease rejoin the server to continue.");

                private List<String> kickAnError = List.of(
                                "&cOur auth servers is down at this moment.",
                                "&cPlease try again later.");

                private List<String> kickNotRegistered = List.of(
                                "&cYou are not registered!",
                                "&cPlease register from our website to continue.");

                private List<String> kickWrongPassword = List.of(
                                "&cWrong password!");

                private List<String> kickInvalidUsername = Lists.newArrayList(
                                "&cInvalid username!");

                private List<String> kickUsernameCaseMismatch = Lists.newArrayList(
                                "&cYou should join using username &a{valid}&c, not &e{invalid}&c!");

                private List<String> kickEmailNotVerified = Lists.newArrayList(
                                "&cPlease verify your email on our website to continue.");

                private List<String> kickMaxConnectionsPerIP = Lists.newArrayList(
                                "&cToo many connections from your IP address!");

                private String unknownAuthCommand = "{prefix} &cUnknown authentication command! Please use &a/register <password> <password> &cor &a/login <password> &ccommands.";

                private String reload = "{prefix} &aPlugin reloaded successfully.";

                private String alreadyAuthenticated = "{prefix} &cYou are already authenticated!";

                private String bedrockUnlinked = "{prefix} &aBedrock (Xbox) login trust removed for &e{player}&a.";

                private String bedrockNotLinked = "{prefix} &e{player} &chas no Bedrock (Xbox) login trust.";

                private Register register = new Register();
                private Login login = new Login();
                private Tfa tfa = new Tfa();
                private Alt alt = new Alt();
                private AltGuard altGuard = new AltGuard();
                private Discord discord = new Discord();
                private BedrockForms bedrockForms = new BedrockForms();

                /**
                 * Command object
                 */
                private Command command = new Command();

                @Getter
                @Setter
                public static class Register extends OkaeriConfig {

                        private String title = "&6REGISTER";

                        private String subtitle = "&e/register <password> <password>";

                        private String bossBar = "&fPlease register within {seconds} seconds!";

                        private String message = "{prefix} &ePlease register using &a/register <password> <password> &ecommand.";

                        private String passwordMismatch = "{prefix} &cPasswords do not match!";

                        private String passwordTooShort = "{prefix} &cPassword must be at least {min} characters long!";

                        private String passwordTooLong = "{prefix} &cPassword must be shorter than {max} characters long!";

                        private String alreadyRegistered = "{prefix} &cYou are already registered!";

                        private String invalidPassword = "{prefix} &cPassword is invalid! Please enter a valid password.";

                        private String invalidName = "{prefix} &cYour name is invalid! Please use a valid name.";

                        private String invalidEmail = "{prefix} &cEnter a valid email address.";

                        private String emailInUse = "{prefix} &cThis email is already in use!";

                        private String registerLimit = "{prefix} &cYou have reached the maximum number of registrations allowed!";

                        private String success = "{prefix} &aYou have successfully registered!";

                        private String unsafePassword = "{prefix} &cYour password is too weak! Please choose a stronger password.";

                }

                @Getter
                @Setter
                public static class Login extends OkaeriConfig {

                        private String title = "&6LOGIN";

                        private String subtitle = "&e/login <password>";

                        private String bossBar = "&fPlease login within {seconds} seconds!";

                        private String message = "{prefix} &ePlease login using &a/login <password> &ecommand.";

                        private String incorrectPassword = "{prefix} &cIncorrect password!";

                        private String accountNotFound = "{prefix} &cYou are not registered!";

                        private String success = "{prefix} &aYou have successfully logged in!";

                        private String bedrockTrusted = "{prefix} &aLogged in automatically with the Xbox account bound to this account.";

                        private String bedrockTrustExpired = "{prefix} &eYour Xbox login session has expired. Please log in with your password; Xbox login will work again afterwards.";

                }

                @Getter
                @Setter
                public static class Tfa extends OkaeriConfig {

                        private String title = "&6TFA";

                        private String subtitle = "&e/tfa <code>";

                        private String bossBar = "&fEnter your TFA code within {seconds} seconds!";

                        private String required = "{prefix} &eTwo-factor authentication is required! Please enter your TFA code using &a/tfa <code> &ecommand.";

                        private String usage = "{prefix} &ePlease enter your TFA code using &a/tfa <code> &ecommand.";

                        private String notRequired = "{prefix} &cTwo-factor authentication is not required at this time.";

                        private String invalidCode = "{prefix} &cInvalid TFA code! Please try again.";

                        private String sessionNotFound = "{prefix} &cSession not found! Please login again.";

                        private String verificationFailed = "{prefix} &cTFA verification failed! Please try again.";

                        private String success = "{prefix} &aTwo-factor authentication successful!";

                }

                @Getter
                @Setter
                public static class AltGuard extends OkaeriConfig {
                        private String warning = "&eUsing several accounts is monitored. Please play with your main account.";
                        private String titleTop = "&cWarning";
                        private String titleBottom = "&ePlease play with your main account.";
                        private String denied = "&cYou cannot join with this account right now.";
                        private String banScreen = "&cBanned: {reason}\nUntil: {until}";
                        private String unbanned = "&aThe ban was removed.";
                        private String notBanned = "&cNo active ban was found.";
                        private String staffUsage = "&eUsage: /leaderosauth altguard <check|allow|forget> <player>";
                        private String staffCheck = "&e{player}&7: rank &f{rank}&7 of &f{size}&7, known: &f{known}&7, trusted: &f{trusted}&7, shared address: &f{shared}&7, action: &f{action}&7 (&f{reason}&7). Network: &f{network}";
                        private String staffAllowed = "&a{player} is now a trusted account: the alt guard can warn it but never refuse it.";
                        private String staffForgotten = "&a{player} was removed from the alt guard records. Its next login counts as a new account.";
                        private String staffUnknown = "&c{player} has no alt guard records.";
                        private String staffError = "&cThe alt guard database is unavailable.";
                        private String purgeUsage = "&eUsage (console only): /leaderosauth purge <altguard|xbox|all> [confirm]";
                        private String purgeConsoleOnly = "&cThis command can only be used from the server console.";
                        private String purgeConfirm = "&eThis permanently deletes the selected records ({target}) for every player. Website accounts are not touched. Repeat with &f/leaderosauth purge {target} confirm&e within 30 seconds to continue.";
                        private String purgeAltGuardDone = "&aAlt guard history cleared ({count} records). Every account starts over at its next login.";
                        private String purgeXboxDone = "&aXbox sessions cleared ({count} sessions). Bedrock players need their password once more.";
                        private String purgeFailed = "&cCould not clear {target}; nothing was changed. See the console for the database error.";
                        private String purgeBusy = "&cAnother purge is still running; try again in a moment.";
                }

                @Getter
                @Setter
                public static class Alt extends OkaeriConfig {

                        @Comment("Prefix added before join alt alert messages")
                        private String joinPlayerPrefix = "&b[AltDetector] ";

                        @Comment("Main join alert text. {player} = joining player name")
                        private String joinPlayer = "{player} may be an alt of: ";

                        @Comment("Format for each listed player in join alert. {player} = alt player name")
                        private String joinPlayerList = "{player}";

                        @Comment("Separator between players in join alert list")
                        private String joinPlayerSeparator = ", ";

                        @Comment("Main message for /alt command. {player} = queried player")
                        private String cmdPlayer = "&c{player}&6 may be an alt of: ";

                        @Comment("Format for each player in /alt output. {player} = alt player name")
                        private String cmdPlayerList = "&c{player}";

                        @Comment("Separator for /alt player list")
                        private String cmdPlayerSeparator = "&6, ";

                        @Comment("Message shown when no alts are found for a player. {player} = player name")
                        private String cmdPlayerNoAlts = "&c{player}&6 has no known alt accounts.";

                        @Comment("Generic message when no alts are found")
                        private String cmdNoAlts = "&6No alt accounts found.";

                        @Comment("Message when player cannot be found. {player} = input name")
                        private String cmdPlayerNotFound = "&4{player} not found.";

                        @Comment("Message for invalid command arguments")
                        private String cmdParamError = "&4You may only specify one player.";

                        @Comment("Message shown when sender has no permission")
                        private String cmdNoPerm = "&4You do not have permission to use this command.";

                        @Comment("Message for /alt delete when 1 record is removed. {amount} = count")
                        private String cmdDeletedSingular = "&6{amount} record deleted.";

                        @Comment("Message for /alt delete when multiple records are removed. {amount} = count")
                        private String cmdDeletedPlural = "&6{amount} records deleted.";

                        @Comment("Message for /alt delete when no records found. {player} = player name")
                        private String cmdDeletedNotFound = "&c{player} has no records to delete.";
                }

                @Getter
                @Setter
                public static class BedrockForms extends OkaeriConfig {

                        private LoginForm loginForm = new LoginForm();
                        private RegisterForm registerForm = new RegisterForm();
                        private TfaForm tfaForm = new TfaForm();

                        @Getter
                        @Setter
                        public static class LoginForm extends OkaeriConfig {
                                private String title = "Login";
                                private String description = "Please enter your password to log in.";
                                private String passwordLabel = "Password";
                                private String submitButton = "Login";
                        }

                        @Getter
                        @Setter
                        public static class RegisterForm extends OkaeriConfig {
                                private String title = "Register";
                                private String description = "Please create a password to register.";
                                private String passwordLabel = "Password";
                                private String confirmPasswordLabel = "Confirm Password";
                                private String emailLabel = "Email";
                                private String submitButton = "Register";
                        }

                        @Getter
                        @Setter
                        public static class TfaForm extends OkaeriConfig {
                                private String title = "Two-Factor Authentication";
                                private String description = "Please enter your TFA code.";
                                private String codeLabel = "TFA Code";
                                private String submitButton = "Verify";
                        }
                }

                @Getter
                @Setter
                public static class Discord extends OkaeriConfig {

                        @Comment({ "Username of the webhook bot",
                                        "Placeholders: {creator}, {player}, {content}, {server}" })
                        private String username = "{player} - Alt Account Detected";

                        @Comment("Server name to display as author")
                        private String mcServerName = "Minecraft Server";

                        @Comment({ "Title of the embed message",
                                        "Placeholders: {creator}, {player}, {content}, {server}" })
                        private String embedTitle = "Alt Accounts Detected - {player}";

                        @Comment({ "Description of the embed message",
                                        "Placeholders: {creator}, {player}, {content}, {server}" })
                        private String embedDescription = "`{content}`";
                }

                /**
                 * Command arguments class
                 */
                @Getter
                @Setter
                public static class Command extends OkaeriConfig {

                        /**
                         * Invalid argument message
                         */
                        private String invalidArgument = "{prefix} &cInvalid argument!";

                        /**
                         * Unknown command message
                         */
                        private String unknownCommand = "{prefix} &cUnknown command!";

                        /**
                         * Not enough arguments message
                         */
                        private String notEnoughArguments = "{prefix} &cNot enough arguments!";

                        /**
                         * too many arguments message
                         */
                        private String tooManyArguments = "{prefix} &cToo many arguments!";

                        /**
                         * no perm message
                         */
                        private String noPerm = "{prefix} &cYou do not have permission to do this action!";

                }
        }
}
