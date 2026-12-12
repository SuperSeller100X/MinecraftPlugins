package dev.superseller.veltryx.skins;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/** OP grants are durable, independent of economy storage and rank entitlements. */
public final class SkinOwnershipStore {
    public enum Result { SAVED, ALREADY_OWNED, NOT_OWNED, UNAVAILABLE }
    private final Path file;
    private final Logger logger;
    private final Map<UUID, Set<String>> owned = new HashMap<>();
    private boolean readable;

    public SkinOwnershipStore(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file).toAbsolutePath(); this.logger = Objects.requireNonNull(logger);
    }
    public synchronized void load() {
        readable = false; owned.clear();
        Properties data = new Properties() {
            @Override public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) throw new IllegalArgumentException("Duplicate skin owner: " + key);
                return super.put(key, value);
            }
        };
        try (InputStream in = Files.newInputStream(file)) {
            data.load(in);
            Map<UUID, Set<String>> loaded = new HashMap<>();
            for (String key : data.stringPropertyNames()) {
                UUID uuid = UUID.fromString(key);
                if (!uuid.toString().equals(key)) throw new IllegalArgumentException("Invalid player UUID");
                String[] ids = data.getProperty(key).split(",", -1);
                if (ids.length > 2048) throw new IllegalArgumentException("Too many skin grants");
                Set<String> skins = new HashSet<>();
                for (String id : ids) if (!SkinCatalog.validId(id) || !skins.add(id))
                    throw new IllegalArgumentException("Invalid or duplicate skin grant: " + id);
                loaded.put(uuid, Set.copyOf(skins));
            }
            owned.putAll(loaded); readable = true;
        } catch (NoSuchFileException ex) { readable = true; }
        catch (IOException | IllegalArgumentException | SecurityException ex) {
            logger.log(Level.SEVERE, "Could not load skin ownership; skin use and grants are locked until repaired and restarted", ex);
        }
    }
    public synchronized void close() { readable = false; }
    public synchronized boolean available() { return readable; }
    public synchronized boolean owns(UUID player, String id) {
        return readable && owned.getOrDefault(player, Set.of()).contains(id);
    }
    public synchronized Result grant(UUID player, String id) { return change(player, id, true); }
    public synchronized Result revoke(UUID player, String id) { return change(player, id, false); }

    private Result change(UUID player, String id, boolean grant) {
        Objects.requireNonNull(player);
        // Keep old shop-item IDs readable on disk, but never create a new
        // direct skin grant for the reserved Shard Trident item.
        if (!readable || !SkinCatalog.validId(id) || (grant && SkinCatalog.isShopTrident(id, null))) return Result.UNAVAILABLE;
        Set<String> current = owned.getOrDefault(player, Set.of());
        if (grant && current.contains(id)) return Result.ALREADY_OWNED;
        if (!grant && !current.contains(id)) return Result.NOT_OWNED;
        if (grant && current.size() >= 2048) return Result.UNAVAILABLE;
        Set<String> changed = new HashSet<>(current);
        if (grant) changed.add(id); else changed.remove(id);
        Map<UUID, Set<String>> next = new HashMap<>(owned);
        if (changed.isEmpty()) next.remove(player); else next.put(player, Set.copyOf(changed));
        Properties data = new Properties();
        next.forEach((uuid, ids) -> data.setProperty(uuid.toString(), String.join(",", ids.stream().sorted().toList())));
        Path temp = null;
        try {
            Files.createDirectories(file.getParent());
            temp = Files.createTempFile(file.getParent(), ".skin-ownership-", ".tmp");
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE);
                    OutputStream out = Channels.newOutputStream(channel)) {
                data.store(out, "Veltryx OP-granted skins; UUID=skin_id[,skin_id]");
                out.flush(); channel.force(true);
            }
            try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
            owned.clear(); owned.putAll(next);
            return Result.SAVED;
        } catch (IOException | SecurityException ex) {
            logger.log(Level.SEVERE, "Could not save skin ownership to " + file, ex);
            return Result.UNAVAILABLE;
        } finally {
            if (temp != null) try { Files.deleteIfExists(temp); } catch (IOException | SecurityException ignored) { }
        }
    }
}
