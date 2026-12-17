package org.bukkit.permissions;
public class PermissionAttachmentInfo {
    private final String permission; private final boolean value;
    public PermissionAttachmentInfo(String permission, boolean value) { this.permission=permission; this.value=value; }
    public String getPermission() { return permission; }
    public boolean getValue() { return value; }
}
