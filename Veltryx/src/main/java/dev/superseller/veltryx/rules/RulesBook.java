package dev.superseller.veltryx.rules;

import java.util.List;
import java.util.Locale;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;

/** Short virtual book pages: no book item is given, stored or taken. */
public final class RulesBook {
    public enum Language {
        DE, EN;

        public static Language forLocale(Locale locale) {
            return locale != null && "de".equalsIgnoreCase(locale.getLanguage()) ? DE : EN;
        }
        public String key() { return name().toLowerCase(Locale.ROOT); }
    }

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final String LANGUAGE_LINKS =
            "<click:run_command:'/veltryx:rules de'><dark_blue><underlined>[Deutsch]</underlined></dark_blue></click> "
            + "<click:run_command:'/veltryx:rules en'><dark_blue><underlined>[English]</underlined></dark_blue></click>";
    private static final String ACCEPT_DE =
            "<click:run_command:'/veltryx:rules agree'><dark_green><bold><underlined>[ZUSTIMMEN]</underlined></bold></dark_green></click>";
    private static final String ACCEPT_EN =
            "<click:run_command:'/veltryx:rules agree'><dark_green><bold><underlined>[I AGREE]</underlined></bold></dark_green></click>";

    private RulesBook() { }

    /** All links target the plugin's namespaced command even if /rules conflicts. */
    public static Book create(Language language) {
        List<String> pages = language == Language.DE ? List.of(
                "<bold>Serverregeln</bold>\n\n"
                        + "Bitte lies alle\nRegeln. Zustimmung\nist zum Spielen\nerforderlich.\n\n"
                        + "Sprache / Language:\n" + LANGUAGE_LINKS + "\n\nZustimmen auf\nSeite 4.",
                "<bold>1. Kein Hacking</bold>\n\nKeine Hacks oder\nCheats.\n\n"
                        + "<bold>2. Kein Spam</bold>\n\nKeine Spam-\nNachrichten.",
                "<bold>3. Keine</bold>\n<bold>Eigenwerbung</bold>\n\nKeine Werbung für\n"
                        + "eigene Server,\nKanäle oder Seiten.\n\n<bold>4. Sprachchat</bold>\n\n"
                        + "Nur ab 12 Jahren\nbenutzen.",
                "<bold>Bei Verstößen</bold>\n\nJe nach Verstoß\nkannst du gebannt\nwerden.\n\n"
                        + "Ich stimme allen\nRegeln zu:\n\n" + ACCEPT_DE + "\n\nOder im Chat:\n/rules agree"
        ) : List.of(
                "<bold>Server Rules</bold>\n\nPlease read all\nthe rules. You must\n"
                        + "agree before you\ncan play.\n\nLanguage / Sprache:\n" + LANGUAGE_LINKS
                        + "\n\nAgree on page 4.",
                "<bold>1. No hacking</bold>\n\nNo hacks or\ncheats.\n\n"
                        + "<bold>2. No spam</bold>\n\nDo not flood\nthe chat.",
                "<bold>3. No self-</bold>\n<bold>advertising</bold>\n\nDo not advertise\n"
                        + "your own servers,\nchannels or sites.\n\n<bold>4. Voice chat</bold>\n\n"
                        + "You must be 12 or\nolder to use it.",
                "<bold>Rule violations</bold>\n\nDepending on the\nviolation, you may\nbe banned.\n\n"
                        + "I agree to all\nserver rules:\n\n" + ACCEPT_EN + "\n\nOr type:\n/rules agree"
        );
        return Book.book(Component.text(language == Language.DE ? "Serverregeln" : "Server Rules"),
                Component.text("Veltryx"), pages.stream().map(MINI::deserialize).toList());
    }
}
