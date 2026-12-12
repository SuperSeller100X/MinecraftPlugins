package org.bukkit.command;

import net.kyori.adventure.text.Component;

public interface CommandSender {
    void sendMessage(Component message);
    boolean hasPermission(String name);
    default boolean isOp() { return false; }
    default java.util.Set<org.bukkit.permissions.PermissionAttachmentInfo> getEffectivePermissions() { return java.util.Set.of(); }
    String getName();
}
