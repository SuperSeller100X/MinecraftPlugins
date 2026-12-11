package io.papermc.paper.adventure;
public final class PaperAdventure {
    public static net.minecraft.network.chat.Component asVanilla(net.kyori.adventure.text.Component component) {
        return component == null ? null : new net.minecraft.network.chat.Component(component);
    }
}
