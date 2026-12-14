package dev.superseller.gatequeue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Minimal, strict TOML reader for GateQueue's tables, strings, arrays, booleans and integers. */
final class TomlReader {
    private final String input;
    private int index;
    private int line = 1;

    private TomlReader(String input) {
        this.input = input.replace("\r\n", "\n").replace('\r', '\n');
    }

    static Map<String, Object> parse(String text) {
        return new TomlReader(text).document();
    }

    private Map<String, Object> document() {
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> table = root;
        java.util.Set<String> declared = new java.util.LinkedHashSet<>();
        while (!end()) {
            whitespace(false);
            if (end()) break;
            if (peek() == '#') { comment(); continue; }
            if (peek() == '\n') { newline(); continue; }
            if (peek() == '[') {
                index++;
                List<String> path = keyPath(']');
                String declaration = String.join("\u0000", path);
                if (!declared.add(declaration)) fail("duplicate table");
                expect(']');
                whitespace(false);
                if (!end() && peek() != '\n' && peek() != '#') fail("unexpected text after table");
                table = root;
                for (String key : path) {
                    Object existing = table.get(key);
                    if (existing == null) {
                        Map<String, Object> child = new LinkedHashMap<>();
                        table.put(key, child);
                        table = child;
                    } else if (existing instanceof Map) {
                        @SuppressWarnings("unchecked") Map<String, Object> child = (Map<String, Object>) existing;
                        table = child;
                    } else fail("table conflicts with a value");
                }
                continue;
            }
            List<String> key = keyPath('=');
            expect('=');
            whitespace(false);
            Object value = value();
            whitespace(false);
            if (!end() && peek() != '\n' && peek() != '#') fail("unexpected text after value");
            Map<String, Object> target = table;
            for (int i = 0; i < key.size() - 1; i++) {
                String part = key.get(i);
                Object existing = target.get(part);
                if (existing == null) {
                    Map<String, Object> child = new LinkedHashMap<>();
                    target.put(part, child);
                    target = child;
                } else if (existing instanceof Map) {
                    @SuppressWarnings("unchecked") Map<String, Object> child = (Map<String, Object>) existing;
                    target = child;
                } else fail("key conflicts with a value");
            }
            String leaf = key.get(key.size() - 1);
            if (target.containsKey(leaf)) fail("duplicate key");
            target.put(leaf, value);
        }
        return root;
    }

    private List<String> keyPath(char terminator) {
        List<String> keys = new ArrayList<>();
        while (true) {
            whitespace(false);
            if (end() || peek() == '\n') fail("expected key");
            String key;
            if (peek() == '"' || peek() == '\'') key = string();
            else {
                int start = index;
                while (!end() && (asciiLetter(peek()) || digit(peek()) || peek() == '_' || peek() == '-')) index++;
                if (start == index) fail("invalid key");
                key = input.substring(start, index);
            }
            if (key.isEmpty()) fail("empty key");
            keys.add(key);
            whitespace(false);
            if (end() || peek() == terminator) return keys;
            if (peek() != '.') fail("expected key separator");
            index++;
        }
    }

    private Object value() {
        if (end()) fail("expected value");
        char c = peek();
        if (c == '"' || c == '\'') return string();
        if (c == '[') return array();
        if (input.startsWith("true", index)) { index += 4; return Boolean.TRUE; }
        if (input.startsWith("false", index)) { index += 5; return Boolean.FALSE; }
        int start = index;
        if (c == '+' || c == '-') index++;
        while (!end() && (digit(peek()) || peek() == '_')) index++;
        if (start == index || (index == start + 1 && (c == '+' || c == '-'))) fail("unsupported value");
        String number = input.substring(start, index).replace("_", "");
        try { return Long.parseLong(number); }
        catch (NumberFormatException ex) { fail("invalid integer"); return null; }
    }

    private List<Object> array() {
        expect('[');
        List<Object> values = new ArrayList<>();
        while (true) {
            whitespace(true);
            if (end()) fail("unterminated array");
            if (peek() == ']') { index++; return values; }
            values.add(value());
            whitespace(true);
            if (peek() == ']') { index++; return values; }
            expect(',');
        }
    }

    private String string() {
        char quote = peek();
        boolean multiline = input.startsWith(String.valueOf(quote).repeat(3), index);
        index += multiline ? 3 : 1;
        if (multiline && !end() && peek() == '\n') newline();
        StringBuilder result = new StringBuilder();
        while (!end()) {
            if (multiline && input.startsWith(String.valueOf(quote).repeat(3), index)) {
                index += 3;
                return result.toString();
            }
            if (!multiline && peek() == quote) { index++; return result.toString(); }
            char c = peek();
            if (c == '\n') {
                if (!multiline) fail("newline in string");
                newline(); result.append('\n'); continue;
            }
            if (quote == '"' && c == '\\') {
                index++;
                if (end()) fail("unterminated escape");
                char escaped = peek(); index++;
                switch (escaped) {
                    case 'b': result.append('\b'); break;
                    case 't': result.append('\t'); break;
                    case 'n': result.append('\n'); break;
                    case 'f': result.append('\f'); break;
                    case 'r': result.append('\r'); break;
                    case '"': result.append('"'); break;
                    case '\\': result.append('\\'); break;
                    case 'u': unicode(result, 4); break;
                    case 'U': unicode(result, 8); break;
                    case '\n':
                        if (!multiline) fail("invalid escape");
                        line++;
                        while (!end() && (peek() == ' ' || peek() == '\t' || peek() == '\n')) {
                            if (peek() == '\n') line++;
                            index++;
                        }
                        break;
                    default: fail("invalid escape");
                }
            } else {
                if (c < 0x20 && c != '\t') fail("control character in string");
                result.append(c); index++;
            }
        }
        fail("unterminated string");
        return result.toString();
    }

    private void unicode(StringBuilder result, int length) {
        if (index + length > input.length()) fail("invalid unicode escape");
        long code = 0;
        for (int i = 0; i < length; i++) {
            char c = input.charAt(index++);
            int value = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
            if (value < 0) fail("invalid unicode escape");
            code = (code << 4) | value;
        }
        if (code > Character.MAX_CODE_POINT || (code >= 0xD800 && code <= 0xDFFF)) fail("invalid unicode escape");
        result.appendCodePoint((int) code);
    }

    private void whitespace(boolean comments) {
        while (!end()) {
            char c = peek();
            if (c == ' ' || c == '\t') index++;
            else if (comments && c == '\n') newline();
            else if (comments && c == '#') comment();
            else break;
        }
    }

    private void comment() {
        while (!end() && peek() != '\n') index++;
    }

    private void newline() { if (peek() == '\n') { index++; line++; } }
    private char peek() { return input.charAt(index); }
    private boolean end() { return index >= input.length(); }
    private boolean digit(char c) { return c >= '0' && c <= '9'; }
    private boolean asciiLetter(char c) { return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'; }

    private void expect(char expected) {
        if (end() || peek() != expected) fail("expected delimiter");
        index++;
    }

    private void fail(String reason) { throw new IllegalArgumentException("TOML line " + line + ": " + reason); }

    static String key(String value) { return value.toLowerCase(Locale.ROOT); }
}
