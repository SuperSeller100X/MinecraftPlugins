package net.minecraft.core;
public class Registry implements IdMap, java.lang.Iterable<Object> {
    private final java.util.List<Object> values=java.util.List.of("minecraft:plains","minecraft:desert","minecraft:snowy_plains","minecraft:forest");
    public int size(){return values.size();}
    public int getId(Object value){return values.indexOf(value);}
    public Object getKey(Object value){return value;}
    public java.util.Iterator<Object> iterator(){return values.iterator();}
}
