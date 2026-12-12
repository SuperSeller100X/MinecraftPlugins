package net.kyori.adventure.inventory;

import java.util.Collection;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;

/** Compile-only virtual-book double; never packaged in the plugin jar. */
public interface Book {
    Component title();
    Component author();
    List<Component> pages();

    static Book book(Component title, Component author, Collection<? extends ComponentLike> pages) {
        List<Component> copy = pages.stream().map(ComponentLike::asComponent).toList();
        return new Book() {
            public Component title() { return title; }
            public Component author() { return author; }
            public List<Component> pages() { return copy; }
        };
    }
}
