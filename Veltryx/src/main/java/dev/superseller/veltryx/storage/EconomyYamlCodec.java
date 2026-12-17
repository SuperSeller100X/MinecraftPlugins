package dev.superseller.veltryx.storage;

import dev.superseller.veltryx.model.Account;
import dev.superseller.veltryx.model.Bounty;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Strict reader for the block-mapping economy format written by Veltryx.
 * Paper's YAML loader can collapse duplicate keys and accepts other YAML
 * constructs which cannot be losslessly written back by this store. Reject
 * those constructs rather than silently dropping accounts or bounties.
 */
final class EconomyYamlCodec {
    private static final Pattern ENTRY = Pattern.compile(
            "^([ ]*)([A-Za-z0-9_-]+|'[A-Za-z0-9_-]+'|\"[A-Za-z0-9_-]+\"):(?:[ \\t]+(.*)|[ \\t]*)$");

    record Snapshot(Map<UUID, Account> accounts, Map<UUID, Bounty> bounties) { }
    private record Frame(int indent, String path, Kind kind) { }
    private enum Kind { ACCOUNT, BOUNTIES, BOUNTY }

    private EconomyYamlCodec() { }

    static Snapshot parse(byte[] bytes) {
        final String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            throw invalid("not valid UTF-8", ex);
        }
        String text = decoded.startsWith("\uFEFF") ? decoded.substring(1) : decoded;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c < 0x20 && c != '\n' && c != '\r' && c != '\t')
                    || c == 0x7f || c == 0x85 || c == '\u2028' || c == '\u2029') {
                throw invalid(c == 0 ? "contains a NUL byte" : "contains an invalid control character");
            }
        }
        // A genuinely empty prior economy is represented explicitly on new
        // writes. A zero-byte/comment-only file is indistinguishable from a
        // truncated file, so it requires an operator's review.
        if (text.strip().equals("{}")) return new Snapshot(Map.of(), Map.of());
        Map<String, Set<String>> children = checkStructure(text);
        if (children.getOrDefault("", Set.of()).isEmpty()) throw invalid("empty or truncated file");

        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.loadFromString(text); }
        catch (InvalidConfigurationException | RuntimeException ex) { throw invalid("invalid YAML", ex); }
        checkKeys(yaml, children.get(""), "root");
        Map<UUID, Account> accounts = new LinkedHashMap<>();
        Map<UUID, Bounty> bounties = new LinkedHashMap<>();
        for (String key : children.get("")) {
            if (key.equals("_bounties")) {
                ConfigurationSection root = section(yaml, key, children, key);
                for (String targetKey : children.get(key)) {
                    UUID target = uuid(targetKey);
                    String path = key + "." + targetKey;
                    ConfigurationSection entry = section(root, targetKey, children, path);
                    BigInteger amount = amount(entry, "amount", path);
                    if (amount.signum() <= 0) throw invalid("non-positive bounty " + targetKey);
                    bounties.put(target, new Bounty(target, name(entry, children.get(path), path), amount));
                }
            } else {
                UUID owner = uuid(key);
                ConfigurationSection entry = section(yaml, key, children, key);
                accounts.put(owner, new Account(owner, name(entry, children.get(key), key),
                        amount(entry, "balance", key)));
            }
        }
        return new Snapshot(Map.copyOf(accounts), Map.copyOf(bounties));
    }

    /** Only unambiguous block mappings and scalar leaves are writable by this store. */
    private static Map<String, Set<String>> checkStructure(String input) {
        Map<String, Set<String>> children = new LinkedHashMap<>();
        Map<String, Integer> childIndents = new HashMap<>();
        children.put("", new LinkedHashSet<>());
        Deque<Frame> parents = new ArrayDeque<>();
        String text = input.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            Matcher matcher = ENTRY.matcher(line);
            if (!matcher.matches()) throw invalid("unsupported or malformed mapping at line " + (i + 1));
            int indent = matcher.group(1).length();
            String key = matcher.group(2);
            if (key.startsWith("'") || key.startsWith("\"")) key = key.substring(1, key.length() - 1);
            String raw = matcher.group(3) == null ? "" : matcher.group(3).strip();
            boolean mapping = raw.isEmpty() || raw.startsWith("#");
            while (!parents.isEmpty() && parents.peek().indent() >= indent) parents.pop();
            Frame parent = parents.peek();
            if (parent == null && indent != 0) throw invalid("indented root key at line " + (i + 1));
            String parentPath = parent == null ? "" : parent.path();
            Integer previousIndent = childIndents.putIfAbsent(parentPath, indent);
            if (previousIndent != null && previousIndent != indent) throw invalid("inconsistent indentation at line " + (i + 1));
            Set<String> siblings = children.get(parentPath);
            if (siblings == null || !siblings.add(key)) throw invalid("duplicate key at line " + (i + 1));
            String path = parentPath.isEmpty() ? key : parentPath + "." + key;
            Kind kind = null;
            if (parent == null) {
                if (key.equals("_bounties")) kind = Kind.BOUNTIES;
                else { uuid(key); kind = Kind.ACCOUNT; }
            } else if (parent.kind() == Kind.BOUNTIES) {
                uuid(key); kind = Kind.BOUNTY;
            } else {
                boolean allowed = key.equals("name")
                        || (parent.kind() == Kind.ACCOUNT && key.equals("balance"))
                        || (parent.kind() == Kind.BOUNTY && key.equals("amount"));
                if (!allowed) throw invalid("unknown field " + path);
            }
            if (kind != null) {
                if (!mapping) throw invalid("expected a block mapping at " + path);
                children.put(path, new LinkedHashSet<>());
                parents.push(new Frame(indent, path, kind));
            } else {
                if (mapping || "[{|>&*!%@`".indexOf(raw.charAt(0)) >= 0)
                    throw invalid("unsupported or missing scalar at " + path);
            }
        }
        return children;
    }

    private static ConfigurationSection section(ConfigurationSection parent, String key,
                                                Map<String, Set<String>> children, String path) {
        ConfigurationSection result = parent.getConfigurationSection(key);
        if (result == null) throw invalid("missing or invalid section " + path);
        checkKeys(result, children.get(path), path);
        return result;
    }

    private static void checkKeys(ConfigurationSection section, Set<String> expected, String path) {
        if (expected == null || !section.getKeys(false).equals(expected))
            throw invalid("YAML keys do not match the unambiguous mapping at " + path);
    }

    private static String name(ConfigurationSection entry, Set<String> keys, String path) {
        if (!keys.contains("name")) return "?"; // old records may omit a name
        Object value = entry.get("name");
        if (!(value instanceof String || value instanceof Number || value instanceof Boolean))
            throw invalid("invalid name at " + path);
        return String.valueOf(value);
    }

    private static BigInteger amount(ConfigurationSection entry, String key, String path) {
        Object value = entry.get(key);
        if (!(value instanceof String || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long || value instanceof BigInteger))
            throw invalid("missing or invalid " + key + " at " + path);
        try {
            BigInteger result = new BigInteger(value.toString());
            if (result.signum() < 0) throw new NumberFormatException("negative");
            return result;
        } catch (NumberFormatException ex) {
            throw invalid("invalid " + key + " at " + path, ex);
        }
    }

    private static UUID uuid(String key) {
        try {
            UUID result = UUID.fromString(key);
            if (!result.toString().equals(key)) throw new IllegalArgumentException("non-canonical UUID");
            return result;
        } catch (IllegalArgumentException ex) { throw invalid("invalid UUID key " + key, ex); }
    }

    private static IllegalStateException invalid(String detail) {
        return new IllegalStateException("Invalid economy.yml: " + detail);
    }
    private static IllegalStateException invalid(String detail, Exception cause) {
        return new IllegalStateException("Invalid economy.yml: " + detail, cause);
    }
}
