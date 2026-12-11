package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.countdown.CountdownService;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginDescriptionFile;

/** Optional integration using real Paper/Adventure libraries; no server is started. */
public final class PaperCountdownApiTest {
    private static int passed;

    public static void main(String[] args) throws Exception {
        String source = String.valueOf(BossBar.class.getProtectionDomain().getCodeSource().getLocation());
        if (source.contains("offline-classes")) throw new IllegalStateException("Real Paper/Adventure must precede the stubs");
        System.out.println("Adventure implementation: " + source);

        CountdownService.Snapshot snapshot = new CountdownService.Snapshot(7, "&aLaunch <red>soon</red>",
                BossBar.Color.RED, 90, 0.5f);
        Method barName = CountdownService.class.getDeclaredMethod("barName", CountdownService.Snapshot.class);
        barName.setAccessible(true);
        Component name = (Component) barName.invoke(null, snapshot);
        eq("formatted title and time", PlainTextComponentSerializer.plainText().serialize(name),
                "Launch <red>soon</red> | 01:30");
        String legacy = LegacyComponentSerializer.legacySection().serialize(name);
        check("legacy ampersand colors survive real serialization", legacy.contains("§aLaunch"));
        eq("invisible cleanup marker survives real Adventure", name.insertion(), "dev.superseller.veltryx:countdown:v1");
        BossBar bar = BossBar.bossBar(name, snapshot.progress(), snapshot.color(), BossBar.Overlay.PROGRESS);
        check("real bossbar keeps name, color, and progress", bar.name().equals(name) && bar.color() == BossBar.Color.RED && bar.progress() == 0.5f);
        bar.progress(0.25f);
        check("real bossbar progress is mutable", bar.progress() == 0.25f);
        Component replacement = (Component) barName.invoke(null,
                new CountdownService.Snapshot(7, "Next", BossBar.Color.RED, 9, 0.25f));
        bar.name(replacement);
        check("updating title retains cleanup marker", bar.name().insertion().equals(name.insertion()));
        check("updated time is rendered", PlainTextComponentSerializer.plainText().serialize(bar.name()).endsWith("00:09"));

        Path resources = Path.of("src/main/resources");
        try (InputStream in = Files.newInputStream(resources.resolve("plugin.yml"))) {
            PluginDescriptionFile description = new PluginDescriptionFile(in);
            Map<String, Object> command = description.getCommands().get("countdown");
            check("real plugin descriptor registers the command", command != null);
            eq("registered permission", command.get("permission"), "veltryx.admin.countdown");
            check("unambiguous alias is registered", ((List<?>) command.get("aliases")).contains("bossbartimer"));
            check("vanilla bossbar command is not replaced", !description.getCommands().containsKey("bossbar"));
            Permission permission = description.getPermissions().stream()
                    .filter(value -> value.getName().equals("veltryx.admin.countdown")).findFirst().orElseThrow();
            eq("real descriptor defaults permission to op", permission.getDefault(), PermissionDefault.OP);
            Permission umbrella = description.getPermissions().stream()
                    .filter(value -> value.getName().equals("veltryx.admin.*")).findFirst().orElseThrow();
            eq("admin wildcard includes countdown", umbrella.getChildren().get("veltryx.admin.countdown"), Boolean.TRUE);
        }

        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(resources.resolve("messages.yml").toFile());
        String started = yaml.getString("countdown.started");
        String usage = yaml.getString("countdown.usage");
        check("real YAML loads new message templates", started != null && usage != null && usage.contains("5m"));
        Messages messages = new Messages(null); // rendering does not access the plugin
        Field templates = Messages.class.getDeclaredField("templates");
        templates.setAccessible(true);
        templates.set(messages, Map.of("countdown.started", started, "countdown.usage", usage));
        Component confirmation = messages.render("countdown.started", Map.of("id", "7", "title", "<red>literal</red>",
                "time", "01:30", "color", "red"));
        String plain = PlainTextComponentSerializer.plainText().serialize(confirmation);
        check("real MiniMessage interpolates the countdown ID and time", plain.contains("[7]") && plain.contains("01:30"));
        check("custom title cannot inject MiniMessage tags", plain.contains("<red>literal</red>"));
        check("real MiniMessage renders usage", PlainTextComponentSerializer.plainText()
                .serialize(messages.render("countdown.usage", Map.of("command", "/countdown"))).contains("/countdown 5m"));
        System.out.println("Real Paper/Adventure countdown integration: " + passed + " passed.");
    }

    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }
    private static void eq(String name, Object actual, Object expected) {
        check(name + " expected=" + expected + " actual=" + actual, java.util.Objects.equals(actual, expected));
    }
}
