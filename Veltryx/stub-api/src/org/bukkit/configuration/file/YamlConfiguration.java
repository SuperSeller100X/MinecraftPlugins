package org.bukkit.configuration.file;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.bukkit.configuration.ConfigurationSection;

/** Small test double for simple scalar YAML, not a replacement for Paper/SnakeYAML. */
public class YamlConfiguration extends FileConfiguration {
    private final Map<String, Object> values;
    private final String prefix;
    public YamlConfiguration() { this(new LinkedHashMap<>(), ""); }
    private YamlConfiguration(Map<String, Object> values, String prefix) { this.values=values; this.prefix=prefix; }
    private String path(String key) { return prefix + key; }
    public static YamlConfiguration loadConfiguration(File file) {
        try (Reader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            return loadConfiguration(reader);
        } catch (IOException e) { return new YamlConfiguration(); }
    }
    public static YamlConfiguration loadConfiguration(Reader reader) {
        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.parse(new BufferedReader(reader).lines().toList()); }
        catch (Exception ignored) { return new YamlConfiguration(); }
        return yaml;
    }
    public void loadFromString(String contents) throws org.bukkit.configuration.InvalidConfigurationException {
        values.clear();
        parse(Arrays.asList(contents.split("\\R", -1)));
    }
    private void parse(List<String> lines) throws org.bukkit.configuration.InvalidConfigurationException {
        record Section(int indent, String path) { }
        Deque<Section> parents = new ArrayDeque<>();
        for (int i=0; i<lines.size(); i++) {
            String line=lines.get(i); if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            int indent=line.length()-line.stripLeading().length();
            String trimmed=withoutComment(line.trim());
            if (trimmed.isBlank() || trimmed.startsWith("- ")) continue;
            int colon=colon(trimmed);
            if (colon <= 0) throw new org.bukkit.configuration.InvalidConfigurationException("Invalid mapping: " + trimmed);
            String key=unquote(trimmed.substring(0, colon).trim());
            if (key.isBlank()) throw new org.bukkit.configuration.InvalidConfigurationException("Empty key");
            while (!parents.isEmpty() && parents.peek().indent() >= indent) parents.pop();
            String path=parents.isEmpty() ? key : parents.peek().path()+"."+key;
            String value=trimmed.substring(colon+1).trim();
            if (value.isEmpty()) { parents.push(new Section(indent,path)); continue; }
            if (value.startsWith("|")) {
                StringBuilder block = new StringBuilder();
                while (i+1<lines.size()) {
                    String next=lines.get(i+1);
                    int nextIndent=next.length()-next.stripLeading().length();
                    if (!next.isBlank() && nextIndent<=indent) break;
                    i++; if (block.length()>0) block.append('\n'); block.append(next.stripLeading());
                }
                values.put(path, block.toString());
            } else putValue(path, value);
        }
    }
    private void putValue(String path, String value) throws org.bukkit.configuration.InvalidConfigurationException {
        if (value.startsWith("{")) {
            if (!value.endsWith("}")) throw new org.bukkit.configuration.InvalidConfigurationException("Unclosed flow map");
            String inner=value.substring(1,value.length()-1); int start=0, depth=0; char quote=0;
            for(int i=0;i<=inner.length();i++) {
                char c=i<inner.length()?inner.charAt(i):',';
                if (quote!=0) { if(c==quote && (i==0 || inner.charAt(i-1)!='\\')) quote=0; }
                else if (c=='\'' || c=='"') quote=c;
                else if(c=='{') depth++;
                else if(c=='}') depth--;
                else if(c==',' && depth==0) {
                    String pair=inner.substring(start,i).trim(); start=i+1;
                    if(pair.isEmpty()) continue;
                    int split=colon(pair);
                    if(split<=0) throw new org.bukkit.configuration.InvalidConfigurationException("Invalid flow mapping");
                    putValue(path+"."+unquote(pair.substring(0,split).trim()),pair.substring(split+1).trim());
                }
            }
            if (quote!=0 || depth!=0) throw new org.bukkit.configuration.InvalidConfigurationException("Invalid flow mapping");
        } else if (value.startsWith("\"") || value.startsWith("'")) {
            if(value.length()<2 || value.charAt(value.length()-1)!=value.charAt(0))
                throw new org.bukkit.configuration.InvalidConfigurationException("Unclosed string");
            values.put(path, unquote(value));
        } else if (value.equals("true") || value.equals("false")) values.put(path, Boolean.valueOf(value));
        else values.put(path, value);
    }
    private static int colon(String text) {
        char quote=0;
        for(int i=0;i<text.length();i++) { char c=text.charAt(i);
            if(quote!=0) { if(c==quote && (i==0 || text.charAt(i-1)!='\\')) quote=0; }
            else if(c=='\'' || c=='"') quote=c; else if(c==':') return i;
        }
        return -1;
    }
    private static String withoutComment(String text) {
        char quote=0;
        for(int i=0;i<text.length();i++) { char c=text.charAt(i);
            if(quote!=0) { if(c==quote && (i==0 || text.charAt(i-1)!='\\')) quote=0; }
            else if(c=='\'' || c=='"') quote=c;
            else if(c=='#' && (i==0 || Character.isWhitespace(text.charAt(i-1)))) return text.substring(0,i).trim();
        }
        return text;
    }
    private static String unquote(String value) {
        if(value.length()>=2 && value.charAt(0)==value.charAt(value.length()-1)) {
            if(value.charAt(0)=='\'') return value.substring(1,value.length()-1).replace("''", "'");
            if(value.charAt(0)=='"') return value.substring(1,value.length()-1).replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\");
        }
        return value;
    }
    public void load(File file) throws IOException, org.bukkit.configuration.InvalidConfigurationException {
        loadFromString(java.nio.file.Files.readString(file.toPath(), StandardCharsets.UTF_8));
    }
    public void save(File file) throws IOException {
        java.nio.file.Files.writeString(file.toPath(), saveToString(), StandardCharsets.UTF_8);
    }
    public String saveToString() {
        Map<String,Object> tree = new LinkedHashMap<>();
        for (var e : values.entrySet()) {
            String[] parts=e.getKey().split("\\."); Map<String,Object> node=tree;
            for(int i=0;i<parts.length-1;i++) node=(Map<String,Object>)node.computeIfAbsent(parts[i], k -> new LinkedHashMap<String,Object>());
            node.put(parts[parts.length-1],e.getValue());
        }
        StringWriter out = new StringWriter();
        try { emit(out,tree,0); } catch (IOException impossible) { throw new AssertionError(impossible); }
        return out.toString();
    }
    @SuppressWarnings("unchecked")
    private static void emit(Writer out, Map<String,Object> map, int indent) throws IOException {
        for(var e:map.entrySet()) {
            out.write(" ".repeat(indent)+e.getKey()+":"); Object v=e.getValue();
            if(v instanceof Map) { out.write("\n"); emit(out,(Map<String,Object>)v,indent+2); }
            else if(v instanceof String) out.write(" '"+((String)v).replace("'","''")+"'\n");
            else out.write(" "+String.valueOf(v)+"\n");
        }
    }
    @Override public Set<String> getKeys(boolean deep) {
        Set<String> result=new LinkedHashSet<>();
        for(String full:values.keySet()) if(full.startsWith(prefix)) {
            String rel=full.substring(prefix.length()); int dot=rel.indexOf('.');
            result.add(!deep && dot>=0 ? rel.substring(0,dot) : rel);
        }
        return result;
    }
    @Override public ConfigurationSection getConfigurationSection(String key) {
        String child=path(key)+".";
        for(String full:values.keySet()) if(full.startsWith(child)) return new YamlConfiguration(values,child);
        return null;
    }
    @Override public Object get(String key) {
        Object value=values.get(path(key));
        return value != null ? value : getConfigurationSection(key);
    }
    @Override public String getString(String key, String def) { Object v=values.get(path(key)); return v==null ? def : v.toString(); }
    @Override public String getString(String key) { return getString(key, null); }
    @Override public long getLong(String key, long def) { try { return Long.parseLong(String.valueOf(values.get(path(key)))); } catch(Exception e) { return def; } }
    @Override public int getInt(String key, int def) { try { return Integer.parseInt(String.valueOf(values.get(path(key)))); } catch(Exception e) { return def; } }
    @Override public double getDouble(String key, double def) { try { return Double.parseDouble(String.valueOf(values.get(path(key)))); } catch(Exception e) { return def; } }
    @Override public boolean getBoolean(String key, boolean def) { Object v=values.get(path(key)); return v instanceof Boolean ? (Boolean)v : def; }
    @Override public List<String> getStringList(String path) { return List.of(); }
    @Override public boolean isString(String key) { return values.get(path(key)) instanceof String; }
    @Override public void set(String key, Object value) { values.put(path(key), value); }
    @Override public Map<String, Object> getValues(boolean deep) { return values; }
}
