package net.kyori.adventure.text;
/** Minimal in-memory component used only by the offline smoke harness. */
public final class StubComponent implements Component {
    public final String content;
    public boolean italicDisabled;
    private String insertion;
    private net.kyori.adventure.text.event.ClickEvent click;
    public StubComponent(String content) { this.content = content; }
    @Override public Component clickEvent(net.kyori.adventure.text.event.ClickEvent event) { click = event; return this; }
    @Override public net.kyori.adventure.text.event.ClickEvent clickEvent() { return click; }
    @Override public boolean equals(Object other) { return other instanceof StubComponent c && content.equals(c.content)
            && italicDisabled == c.italicDisabled && java.util.Objects.equals(insertion, c.insertion); }
    @Override public int hashCode() { return java.util.Objects.hash(content, italicDisabled, insertion); }
    @Override public String insertion() { return insertion; }
    @Override public Component insertion(String value) { insertion = value; return this; }
    @Override public Component append(Component other) {
        // Adventure components are immutable: append returns a new component.
        StubComponent result = new StubComponent(content + ((StubComponent) other.asComponent()).content);
        result.italicDisabled = italicDisabled; result.insertion = insertion; result.click = click;
        return result;
    }
    @Override public Component decoration(net.kyori.adventure.text.format.TextDecoration decoration, boolean value) {
        if (decoration == net.kyori.adventure.text.format.TextDecoration.ITALIC && !value) italicDisabled = true;
        return this;
    }
}
