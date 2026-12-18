package net.leaderos.auth.velocity.configuration.lang;

import com.google.common.collect.Lists;
import eu.okaeri.configs.annotation.Comment;
import eu.okaeri.configs.annotation.NameModifier;
import eu.okaeri.configs.annotation.NameStrategy;
import eu.okaeri.configs.annotation.Names;
import lombok.Getter;
import lombok.Setter;
import net.leaderos.auth.velocity.configuration.Language;

import java.util.List;

/**
 * Turkish language configuration
 */
@Getter
@Setter
@Names(strategy = NameStrategy.HYPHEN_CASE, modifier = NameModifier.TO_LOWER_CASE)
public class tr extends Language {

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
        public static class Messages extends Language.Messages {

                private String prefix = "&3LeaderOS-Auth &8»";

                private String updateAvailable = "{prefix} &eLeaderOS Auth Plus için yeni sürüm yayında: &a{latest} &7(kurulu: {current})";

                private String updateDownload = "{prefix} &7Sürüm notları ve indirme: &f{url}";

                private String wait = "{prefix} &cÇok hızlı komut gönderiyorsunuz. Lütfen bir saniye bekleyin.";

                private String anErrorOccurred = "{prefix} &cİsteğiniz işlenirken bir hata oluştu. Lütfen daha sonra tekrar deneyin.";

                private List<String> kickTimeout = List.of(
                                "&cSüre dolduğu için sunucudan atıldınız.",
                                "&cDevam etmek için lütfen sunucuya tekrar bağlanın.");

                private List<String> kickAnError = List.of(
                                "&cGiriş sistemlerine şu anda erişilemiyor.",
                                "&cLütfen daha sonra tekrar deneyin.");

                private List<String> kickNotRegistered = List.of(
                                "&cSunucuda kayıtlı değilsiniz!",
                                "&cLütfen devam etmek için sitemizden kayıt olun.");

                private List<String> kickWrongPassword = List.of(
                                "&cHatalı şifre!");

                private List<String> kickInvalidUsername = Lists.newArrayList(
                                "&cGeçersiz kullanıcı adı!");

                private List<String> kickUsernameCaseMismatch = Lists.newArrayList(
                                "&cLütfen &e{invalid} &cyerine doğru kullanıcı adınız olan &a{valid} &cile giriş yapın.");

                private List<String> kickEmailNotVerified = Lists.newArrayList(
                                "&cSunucumuzda oynayabilmek için lütfen email adresinizi websitemizden doğrulayınız.");

                private List<String> kickMaxConnectionsPerIP = Lists.newArrayList(
                                "&cBu IP adresinden sunucuya izin verilen maksimum bağlantı sayısına ulaşıldı.");

                private String unknownAuthCommand = "{prefix} &cBilinmeyen komut! Lütfen &a/register <şifre> <şifre> &aveya &a/login <şifre> &ckomutlarını kullanın.";

                private String reload = "{prefix} &aEklenti başarıyla yeniden yüklendi.";

                private String alreadyAuthenticated = "{prefix} &cZaten giriş yaptınız!";

                private String bedrockUnlinked = "{prefix} &e{player} &aiçin Bedrock (Xbox) giriş güveni kaldırıldı.";

                private String bedrockNotLinked = "{prefix} &e{player} &cadlı hesabın Bedrock (Xbox) giriş güveni yok.";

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
                public static class Register extends Language.Messages.Register {

                        private String title = "&6KAYIT";

                        private String subtitle = "&e/register <şifre> <şifre>";

                        private String bossBar = "&fKayıt olmak için {seconds} saniye kaldı!";

                        private String message = "{prefix} &eLütfen &a/register <şifre> <şifre> &ekomutu ile kayıt olun.";

                        private String passwordMismatch = "{prefix} &cŞifreler uyuşmuyor!";

                        private String passwordTooShort = "{prefix} &cŞifre en az {min} karakter uzunluğunda olmalıdır!";

                        private String passwordTooLong = "{prefix} &cŞifre {max} karakterden kısa olmalıdır!";

                        private String alreadyRegistered = "{prefix} &cZaten kayıtlısınız! Lütfen giriş yapınız.";

                        private String invalidPassword = "{prefix} &cŞifre geçersiz! Lütfen geçerli bir şifre giriniz.";

                        private String invalidName = "{prefix} &cKullanıcı adınız geçersiz! Lütfen geçerli bir kullanıcı ad kullanınız.";

                        private String invalidEmail = "{prefix} &cGeçerli bir email adresi giriniz.";

                        private String emailInUse = "{prefix} &cBu email adresi başkası tarafından kullanılıyor!";

                        private String registerLimit = "{prefix} &cİzin verilen maksimum kayıt sayısına ulaştınız!";

                        private String success = "{prefix} &aBaşarıyla kayıt oldunuz!";

                        private String unsafePassword = "{prefix} &cŞifreniz çok zayıf! Lütfen daha güçlü bir şifre seçiniz.";

                }

                @Getter
                @Setter
                public static class Login extends Language.Messages.Login {

                        private String title = "&6GIRIŞ";

                        private String subtitle = "&e/login <şifre>";

                        private String bossBar = "&fGiriş yapmak için {seconds} saniye kaldı!";

                        private String message = "{prefix} &eLütfen &a/login <şifre> &ekomutu ile giriş yapın.";

                        private String incorrectPassword = "{prefix} &cYanlış şifre!";

                        private String accountNotFound = "{prefix} &cSunucumuza kayıtlı değilsiniz! Lütfen kayıt olunuz.";

                        private String success = "{prefix} &aBaşarıyla giriş yaptınız!";

                        private String bedrockTrusted = "{prefix} &aBu hesaba bağlı Xbox hesabınızla otomatik giriş yapıldı.";

                        private String bedrockTrustExpired = "{prefix} &eXbox ile otomatik giriş oturumunun süresi doldu. Lütfen şifrenle giriş yap; sonraki girişlerinde yeniden otomatik olacak.";

                }

                @Getter
                @Setter
                public static class Tfa extends Language.Messages.Tfa {

                        private String title = "&6TFA";

                        private String subtitle = "&e/tfa <kod>";

                        private String bossBar = "&fLütfen {seconds} saniye içinde kodu giriniz.";

                        private String required = "{prefix} &eİki faktörlü kimlik doğrulama gerekli! Lütfen TFA kodunuzu &a/tfa <kod> &ekomutu ile girin.";

                        private String usage = "{prefix} &eLütfen TFA kodunuzu &a/tfa <kod> &ekomutu ile girin.";

                        private String notRequired = "{prefix} &cŞu anda iki faktörlü kimlik doğrulama gerekli değil.";

                        private String invalidCode = "{prefix} &cGeçersiz TFA kodu! Lütfen tekrar deneyin.";

                        private String sessionNotFound = "{prefix} &cOturum bulunamadı! Lütfen tekrar giriş yapın.";

                        private String verificationFailed = "{prefix} &cTFA doğrulaması başarısız! Lütfen tekrar deneyin.";

                        private String success = "{prefix} &aİki faktörlü kimlik doğrulama başarılı!";

                }

                @Getter
                @Setter
                public static class AltGuard extends Language.Messages.AltGuard {
                        private String warning = "&eBirden fazla hesap kullanımı izlenmektedir. Lütfen ana hesabınızla oynayın.";
                        private String titleTop = "&cUyarı";
                        private String titleBottom = "&eLütfen ana hesabınızla oynayın.";
                        private String denied = "&cBu hesapla şu anda sunucuya giremezsiniz.";
                        private String banScreen = "&cYasaklandınız: {reason}\nBitiş: {until}";
                        private String unbanned = "&aYasak kaldırıldı.";
                        private String notBanned = "&cAktif bir yasak bulunamadı.";
                        private String staffUsage = "&eKullanım: /leaderosauth altguard <check|allow|forget> <oyuncu>";
                        private String staffCheck = "&e{player}&7: sıra &f{rank}&7 / &f{size}&7, bilinen: &f{known}&7, güvenilir: &f{trusted}&7, paylaşılan adres: &f{shared}&7, işlem: &f{action}&7 (&f{reason}&7). Ağ: &f{network}";
                        private String staffAllowed = "&a{player} artık güvenilir hesap: koruma uyarabilir ama asla engellemez.";
                        private String staffForgotten = "&a{player} koruma kayıtlarından silindi. Sonraki girişi yeni hesap sayılır.";
                        private String staffUnknown = "&c{player} için koruma kaydı yok.";
                        private String staffError = "&cKoruma veritabanına ulaşılamıyor.";
                        private String purgeUsage = "&eKullanım (yalnızca konsol): /leaderosauth purge <altguard|xbox|all> [confirm]";
                        private String purgeConsoleOnly = "&cBu komut yalnızca sunucu konsolundan kullanılabilir.";
                        private String purgeConfirm = "&eBu işlem seçilen kayıtları ({target}) tüm oyuncular için kalıcı olarak siler. Web sitesindeki hesaplara dokunulmaz. Devam etmek için 30 saniye içinde &f/leaderosauth purge {target} confirm&e yazın.";
                        private String purgeAltGuardDone = "&aYan hesap koruması geçmişi temizlendi ({count} kayıt). Her hesap bir sonraki girişinde sıfırdan değerlendirilir.";
                        private String purgeXboxDone = "&aXbox oturumları temizlendi ({count} oturum). Bedrock oyuncuları bir kez daha şifreleriyle giriş yapacak.";
                        private String purgeFailed = "&c{target} temizlenemedi; hiçbir şey değiştirilmedi. Veritabanı hatası için konsola bakın.";
                        private String purgeBusy = "&cBaşka bir temizleme hâlâ sürüyor; birazdan tekrar deneyin.";
                }

                @Getter
                @Setter
                public static class Alt extends Language.Messages.Alt {
                        private String joinPlayerPrefix = "&b[AltDetector] ";
                        private String joinPlayer = "{player} şu oyuncunun yan hesabı olabilir: ";
                        private String joinPlayerList = "{player}";
                        private String joinPlayerSeparator = ", ";
                        private String cmdPlayer = "&c{player}&6 şu oyuncunun yan hesabı olabilir: ";
                        private String cmdPlayerList = "&c{player}";
                        private String cmdPlayerSeparator = "&6, ";
                        private String cmdPlayerNoAlts = "&c{player}&6 bilinen bir yan hesabı yok";
                        private String cmdNoAlts = "&6Yan hesap bulunamadı";
                        private String cmdPlayerNotFound = "&4{player} bulunamadı";
                        private String cmdParamError = "&4En fazla bir oyuncu belirtmelisiniz";
                        private String cmdNoPerm = "&4Bu komutu kullanma izniniz yok";
                        private String cmdDeletedSingular = "&6{amount} kayıt silindi";
                        private String cmdDeletedPlural = "&6{amount} kayıt silindi";
                        private String cmdDeletedNotFound = "&c{player} için silinecek kayıt bulunamadı";
                }

                @Getter
                @Setter
                public static class BedrockForms extends Language.Messages.BedrockForms {

                        private LoginForm loginForm = new LoginForm();
                        private RegisterForm registerForm = new RegisterForm();
                        private TfaForm tfaForm = new TfaForm();

                        @Getter
                        @Setter
                        public static class LoginForm extends Language.Messages.BedrockForms.LoginForm {
                                private String title = "Giriş";
                                private String description = "Lütfen giriş yapmak için şifrenizi girin.";
                                private String passwordLabel = "Şifre";
                                private String submitButton = "Giriş Yap";
                        }

                        @Getter
                        @Setter
                        public static class RegisterForm extends Language.Messages.BedrockForms.RegisterForm {
                                private String title = "Kayıt";
                                private String description = "Lütfen kayıt olmak için bir şifre oluşturun.";
                                private String passwordLabel = "Şifre";
                                private String confirmPasswordLabel = "Şifre Tekrar";
                                private String emailLabel = "E-posta";
                                private String submitButton = "Kayıt Ol";
                        }

                        @Getter
                        @Setter
                        public static class TfaForm extends Language.Messages.BedrockForms.TfaForm {
                                private String title = "İki Faktörlü Doğrulama";
                                private String description = "Lütfen TFA kodunuzu girin.";
                                private String codeLabel = "TFA Kodu";
                                private String submitButton = "Doğrula";
                        }
                }

                @Getter
                @Setter
                public static class Discord extends Language.Messages.Discord {
                        private String username = "{player} - Yan Hesap Bulundu";
                        private String mcServerName = "Minecraft Server";
                        private String embedTitle = "Yan Hesaplar Bulundu - {player}";
                        private String embedDescription = "`{content}`";
                }

                /**
                 * Command arguments class
                 */
                @Getter
                @Setter
                public static class Command extends Language.Messages.Command {

                        /**
                         * Invalid argument message
                         */
                        private String invalidArgument = "{prefix} &cGeçersiz argüman girdiniz!";

                        /**
                         * Unknown command message
                         */
                        private String unknownCommand = "{prefix} &cBilinmeyen komut!";

                        /**
                         * Not enough arguments message
                         */
                        private String notEnoughArguments = "{prefix} &cGerekli argümanları girmediniz!";

                        /**
                         * too many arguments message
                         */
                        private String tooManyArguments = "{prefix} &cÇok fazla argüman girdiniz!";

                        /**
                         * no perm message
                         */
                        private String noPerm = "{prefix} &cBu işlemi yapabilmek için yeterli yetkiye sahip değilsin!";

                }
        }
}
