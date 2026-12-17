package net.kyori.adventure.text;
public interface Component extends ComponentLike {
    default Component asComponent() { return this; }
    static Component empty() { return new StubComponent(""); }
    Component append(Component other);
    Component decoration(net.kyori.adventure.text.format.TextDecoration decoration, boolean value);
    default Component clickEvent(net.kyori.adventure.text.event.ClickEvent event) { return this; }
    default net.kyori.adventure.text.event.ClickEvent clickEvent() { return null; }
    default String insertion() { return null; }
    default Component insertion(String value) { return this; }
    static Component text(String content) { return new StubComponent(content); }
    static Component text(String content, net.kyori.adventure.text.format.TextColor color) { return new StubComponent(content); }
}
