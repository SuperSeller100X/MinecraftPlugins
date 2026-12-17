package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.rules.RulesBook;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginDescriptionFile;

/** Real Paper/Adventure object and descriptor checks; no server or client is started. */
public final class PaperRulesApiTest {
    private static int passed;
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    public static void main(String[] args) throws Exception {
        String source = String.valueOf(Book.class.getProtectionDomain().getCodeSource().getLocation());
        check("uses real Adventure, not the stubs", !source.contains("offline-classes"));
        check("Paper exposes virtual Adventure book opening", Player.class.getMethod("openBook", Book.class) != null);
        inspectBook(RulesBook.Language.DE);
        inspectBook(RulesBook.Language.EN);
        try (InputStream in = Files.newInputStream(Path.of("src/main/resources/plugin.yml"))) {
            PluginDescriptionFile descriptor = new PluginDescriptionFile(in);
            Map<String, Object> command = descriptor.getCommands().get("rules");
            check("real descriptor registers /rules", command != null);
            check("any player may use the command", !command.containsKey("permission"));
            check("language and consent commands are described", command.get("usage").toString().contains("agree"));
        }
        System.out.println("Real Paper/Adventure rules integration: " + passed + " passed.");
    }

    private static void inspectBook(RulesBook.Language language) {
        Book book = RulesBook.create(language);
        check(language + " has four short pages", book.pages().size() == 4);
        List<String> text = book.pages().stream().map(PLAIN::serialize).toList();
        for (int page = 0; page < text.size(); page++) {
            String[] lines = text.get(page).split("\\n", -1);
            check(language + " page " + (page + 1) + " fits the 14-line book viewport", lines.length <= 14);
            // Conservative bound: even a 6px glyph (including spacing) for every
            // character fits the 114px viewport. Bold headings are checked separately.
            for (String line : lines) {
                check(language + " page " + (page + 1) + " line not overlong: " + line, line.length() <= 19);
            }
        }
        List<String> languageCommands = commands(book.pages().get(0));
        check(language + " offers both languages", languageCommands.containsAll(
                List.of("/veltryx:rules de", "/veltryx:rules en")));
        check(language + " shows explicit agreement on the last page",
                commands(book.pages().get(3)).contains("/veltryx:rules agree"));
        check(language + " does not accept from the cover", !languageCommands.contains("/veltryx:rules agree"));
        String rules = String.join(" ", text).replace('\n', ' ');
        if (language == RulesBook.Language.DE) {
            check("German prohibits hacking", rules.contains("Kein Hacking") && rules.contains("Cheats"));
            check("German prohibits spam and self-advertising", rules.contains("Kein Spam") && rules.contains("Eigenwerbung"));
            check("German limits voice-chat use, not server admission, to age 12", rules.contains("Sprachchat") && rules.contains("Nur ab 12 Jahren benutzen"));
            check("German warns of possible violation-dependent bans", rules.contains("Je nach Verstoß kannst du gebannt werden"));
            check("German explicitly states agreement", rules.contains("Ich stimme allen Regeln zu"));
        } else {
            check("English prohibits hacking", rules.contains("No hacking") && rules.contains("cheats"));
            check("English prohibits spam and self-advertising", rules.contains("No spam") && rules.contains("No self- advertising"));
            check("English limits voice-chat use, not server admission, to age 12", rules.contains("Voice chat") && rules.contains("12 or older to use it"));
            check("English warns of possible violation-dependent bans", rules.contains("Depending on the violation, you may be banned"));
            check("English explicitly states agreement", rules.contains("I agree to all server rules"));
        }
    }

    private static List<String> commands(Component component) {
        List<String> result = new ArrayList<>();
        visit(component, result);
        return result;
    }
    private static void visit(Component component, List<String> result) {
        ClickEvent click = component.clickEvent();
        if (click != null) {
            for (String command : List.of("/veltryx:rules de", "/veltryx:rules en", "/veltryx:rules agree")) {
                if (click.equals(ClickEvent.runCommand(command))) result.add(command);
            }
        }
        for (Component child : component.children()) visit(child, result);
    }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }
}
