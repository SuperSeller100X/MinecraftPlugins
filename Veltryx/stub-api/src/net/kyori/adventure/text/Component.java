package net.kyori.adventure.text;
public interface Component extends ComponentLike {
    default Component asComponent() { return this; }
    static Component empty() { return new StubComponent(""); }
    Component append(Component other);
    Component decoration(net.kyori.adventure.text.format.TextDecoration decoration, boolean value);
    default String insertion() { return null; }
    default Component insertion(String value) { return this; }
    static Component text(String content) { return new StubComponent(content); }
}
