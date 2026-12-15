package dev.superseller.gatequeue;

import com.velocitypowered.api.proxy.Player;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;

/** Adventure-only UI; the queue display uses no dialog packets or text box. */
final class GateUi {
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final Title.Times TIMES = Title.Times.times(Duration.ZERO, Duration.ofSeconds(4), Duration.ZERO);
    private final GateConfig config;
    private final Map<UUID, BossBar> bars = new ConcurrentHashMap<>();
    private final Map<String, Component> listed = new ConcurrentHashMap<>();

    GateUi(GateConfig config) { this.config = config; }

    Component message(String key) { return parse(config.message(key)); }

    Component message(String key, String placeholder, String value) {
        return message(key).replaceText(TextReplacementConfig.builder().matchLiteral(placeholder).replacement(Component.text(value)).build());
    }

    Component listedTitle(String raw) { return listed.computeIfAbsent(raw, GateUi::parse); }

    Component queue(int position, int total) {
        return parse(config.message("queued").replace("{position}", Integer.toString(position))
                .replace("{total}", Integer.toString(total)));
    }

    Component disconnectNotice(String raw) {
        return parse(config.message("disconnect-notice").replace("{message}", raw));
    }

    Component countdown(int seconds) {
        return parse(config.message("disconnect-countdown").replace("{seconds}", Integer.toString(seconds)));
    }

    void render(Player player, GateState.Session session, int position, int total, Availability availability,
                String feedback, boolean notify, boolean initial) {
        if (session.listed()) {
            Component notice = disconnectNotice(session.disconnectMessage);
            if (initial) title(player, listedTitle(session.disconnectMessage), message("title"));
            player.sendPlayerListHeaderAndFooter(message("title").append(Component.newline()).append(notice), commands());
            return;
        }
        Component reason = reason(session, availability);
        Component positionComponent = position > 0 ? queue(position, total) : Component.empty();
        Component header = message("title");
        if (position > 0) header = header.append(Component.newline()).append(positionComponent);
        if (!reason.equals(Component.empty())) header = header.append(Component.newline()).append(reason);
        player.sendPlayerListHeaderAndFooter(header, commands());

        Component action = feedback != null ? message(feedback) : reason;
        if (feedback == null && position > 0) {
            action = positionComponent;
            if (!reason.equals(Component.empty()) && !reason.equals(message("connecting"))) {
                action = action.append(Component.text(" • ", NamedTextColor.DARK_GRAY)).append(reason);
            }
        }
        if (action.equals(Component.empty())) action = message("parked");
        player.sendActionBar(action);
        boss(player, position > 0 ? positionComponent : action, position > 0 ? 1.0f : 0.0f);

        if (initial || notify) {
            Component subtitle = initial ? message("subtitle") : reason;
            if (initial && position > 0) subtitle = subtitle.append(Component.newline()).append(positionComponent);
            else if (initial && !reason.equals(Component.empty())) subtitle = subtitle.append(Component.newline()).append(reason);
            if (position > 0 && !initial) subtitle = positionComponent;
            if (feedback != null) subtitle = message(feedback);
            title(player, message("title"), subtitle);
        }
    }

    void renderCountdown(Player player, GateState.Session session, int seconds) {
        player.sendActionBar(countdown(seconds));
        float progress = config.delaySeconds == 0 ? 0.0f : Math.max(0.0f, Math.min(1.0f, (float) seconds / config.delaySeconds));
        boss(player, disconnectNotice(session.disconnectMessage), progress);
    }

    void clear(Player player) {
        BossBar bar = bars.remove(player.getUniqueId());
        if (bar != null) player.hideBossBar(bar);
        player.clearTitle();
        player.sendActionBar(Component.empty());
        player.sendPlayerListHeaderAndFooter(Component.empty(), Component.empty());
    }

    void forget(Player player) { bars.remove(player.getUniqueId()); }

    private void boss(Player player, Component name, float progress) {
        if (!config.bossBar) return;
        BossBar bar = bars.get(player.getUniqueId());
        if (bar == null) {
            bar = BossBar.bossBar(name, progress, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
            BossBar previous = bars.putIfAbsent(player.getUniqueId(), bar);
            if (previous != null) bar = previous;
            else player.showBossBar(bar);
        } else {
            bar.name(name);
            bar.progress(progress);
        }
    }

    private Component reason(GateState.Session session, Availability availability) {
        switch (session.state) {
            case QUEUED:
            case TRANSFERRING:
                return availability == null ? message("connecting") : message(availability.messageKey());
            case PARKED: return message("parked");
            case WAITING:
                if (!config.queueEnabled) return message("queue-disabled");
                if (config.servers.isEmpty()) return message("lobby-offline");
                return message("queue-full");
            default: return Component.empty();
        }
    }

    private Component commands() {
        return Component.text("/queue", NamedTextColor.WHITE)
                .append(Component.text("  •  ", NamedTextColor.DARK_GRAY))
                .append(Component.text("/leave", NamedTextColor.WHITE));
    }

    private void title(Player player, Component title, Component subtitle) {
        player.showTitle(Title.title(title, subtitle, TIMES));
    }

    private static Component parse(String text) { return MINI.deserialize(text == null ? "" : text); }
}
