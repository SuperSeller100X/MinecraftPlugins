package dev.superseller.veltryx.shop;

import java.util.ArrayList;
import java.util.List;

/** A browsable view over the one canonical catalogue; administrator prices stay in place. */
final class StorageItems {
    static final List<String> ORDER;
    static {
        List<String> names = new ArrayList<>(List.of("CHEST", "BARREL", "COPPER_CHEST", "ENDER_CHEST",
                "DECORATED_POT", "CHISELED_BOOKSHELF", "HOPPER", "BUNDLE"));
        List<String> colors = List.of("WHITE", "LIGHT_GRAY", "GRAY", "BLACK", "BROWN", "RED", "ORANGE",
                "YELLOW", "LIME", "GREEN", "CYAN", "LIGHT_BLUE", "BLUE", "PURPLE", "MAGENTA", "PINK");
        for (String color : colors) names.add(color + "_BUNDLE");
        names.add("SHULKER_BOX");
        for (String color : colors) names.add(color + "_SHULKER_BOX");
        ORDER = List.copyOf(names);
    }
    private StorageItems() { }
}
