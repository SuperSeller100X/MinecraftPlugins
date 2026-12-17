package dev.superseller.veltryx.rules;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rules.RulesBook.Language;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Coordinates virtual book presentation, explicit consent and reminders. */
public final class RulesService {
    private static final long REMINDER_INTERVAL_NANOS = 2_000_000_000L;
    private final RuleAgreementStore agreements;
    private final Messages messages;
    private final Logger logger;
    // Queried only on the player's owner, where its persistent data is safe.
    private final Predicate<Player> startingTeleportPending;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    /** Each connection must actually have the book opened before it can agree. */
    private static final class Session {
        final Player player;
        volatile Language language;
        volatile boolean shown;
        boolean reminded;
        long lastReminder;
        Session(Player player) { this.player = player; }
    }

    public RulesService(RuleAgreementStore agreements, Messages messages, Logger logger) {
        this(agreements, messages, logger, player -> false);
    }

    public RulesService(RuleAgreementStore agreements, Messages messages, Logger logger,
                        Predicate<Player> startingTeleportPending) {
        this.agreements = agreements;
        this.messages = messages;
        this.logger = logger;
        this.startingTeleportPending = Objects.requireNonNull(startingTeleportPending);
    }

    public boolean hasAgreed(UUID player) { return agreements.hasAgreed(player); }
    public boolean needsAgreement(Player player) { return !hasAgreed(player.getUniqueId()); }

    /** Drain agreement writes before another plugin instance can load the file. */
    public void shutdown() { agreements.close(); }

    private Session session(Player player) {
        return sessions.compute(player.getUniqueId(), (id, current) ->
                current != null && current.player == player ? current : new Session(player));
    }

    // Called only on the player's region thread.
    private Language language(Session session) {
        if (session.language == null) session.language = Language.forLocale(session.player.locale());
        return session.language;
    }

    /** Must be called on the player's owning thread. */
    public void open(Player player, Language selected) {
        Session session = session(player);
        if (selected != null) session.language = selected;
        Language language = language(session);
        if (needsAgreement(player) && waitForStartingTeleport(player, language)) return;
        try {
            player.openBook(RulesBook.create(language));
            session.shown = true;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Could not open the virtual rules book for " + player.getUniqueId(), ex);
            messages.send(player, language == Language.DE ? "rules.open-failed-de" : "rules.open-failed-en");
        }
    }

    /** Explicit player action only; no automatic consent and no console targets. */
    public void agree(Player player) {
        Session session = session(player);
        Language language = language(session);
        if (hasAgreed(player.getUniqueId())) {
            messages.send(player, language == Language.DE ? "rules.already-de" : "rules.already-en");
            return;
        }
        // Even a previously opened book cannot unlock gameplay while the
        // first-login teleport is still searching or awaiting a retry.
        if (waitForStartingTeleport(player, language)) return;
        if (!session.shown) {
            messages.send(player, language == Language.DE ? "rules.open-first-de" : "rules.open-first-en");
            open(player, null);
            return;
        }
        switch (agreements.agree(player.getUniqueId())) {
            case SAVED -> messages.send(player, language == Language.DE ? "rules.accepted-de" : "rules.accepted-en");
            case ALREADY_AGREED -> messages.send(player, language == Language.DE ? "rules.already-de" : "rules.already-en");
            case FAILED -> messages.send(player, language == Language.DE ? "rules.save-failed-de" : "rules.save-failed-en");
        }
    }

    private boolean waitForStartingTeleport(Player player, Language language) {
        if (!startingTeleportPending.test(player)) return false;
        messages.send(player, language == Language.DE ? "rules.starting-teleport-de" : "rules.starting-teleport-en");
        return true;
    }

    /** Start gating immediately on join, before the client has loaded its world. */
    public void prepareJoin(Player player) {
        if (!player.isOnline()) return;
        Session session = session(player);
        if (!needsAgreement(player)) return;
        PlatformScheduler.runForPlayer(player, () -> {
            if (isPendingSession(player, session)) dismount(player);
        });
    }

    /** Schedule book presentation on the player's owning thread after the client is ready. */
    public void promptWhenReady(Player player) {
        if (!player.isOnline()) return;
        Session session = session(player);
        if (!needsAgreement(player)) return;
        PlatformScheduler.runForPlayer(player, () -> {
            if (!isPendingSession(player, session)) return;
            dismount(player);
            // Also close a menu left open when the plugin is enabled with players online.
            player.closeInventory();
            open(player, null);
        });
    }

    private boolean isPendingSession(Player player, Session session) {
        return sessions.get(player.getUniqueId()) == session && player.isOnline() && needsAgreement(player);
    }

    private void dismount(Player player) {
        // A returning player can already be riding a vehicle at login.
        if (player.isInsideVehicle() && !player.leaveVehicle()) {
            logger.warning("Could not dismount player " + player.getUniqueId() + " while rules agreement is pending");
        }
    }

    /** Handle plugin enable/re-enable with players already online, not only future joins. */
    public void promptOnlinePlayers() {
        for (Player player : Bukkit.getOnlinePlayers()) promptWhenReady(player);
    }

    /** May be called from async chat; actual message delivery is entity-scheduled. */
    public void remind(Player player) {
        UUID id = player.getUniqueId();
        Session session = sessions.get(id);
        // Ignore late async events from an old connection with the same UUID.
        if (session == null || session.player != player) return;
        long now = System.nanoTime();
        synchronized (session) {
            if (session.reminded && now - session.lastReminder < REMINDER_INTERVAL_NANOS) return;
            session.reminded = true;
            session.lastReminder = now;
        }
        PlatformScheduler.runForPlayer(player, () -> {
            if (sessions.get(id) == session && player.isOnline() && needsAgreement(player)) {
                messages.send(player, language(session) == Language.DE ? "rules.required-de" : "rules.required-en");
            }
        });
    }

    public void forget(Player player) {
        // Identity, not Player.equals(): a late quit must not erase a newer connection.
        sessions.computeIfPresent(player.getUniqueId(), (id, current) -> current.player == player ? null : current);
    }
}
