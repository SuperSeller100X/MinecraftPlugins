package org.bukkit.inventory.meta;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.StubPersistentDataContainer;
/** In-memory metadata for offline GUI tests. */
public class StubItemMeta implements Damageable {
    public Component name;
    private Component itemName;
    private List<Component> lore = List.of();
    private int damage;
    private boolean unbreakable, customAttributes;
    private Integer maxDamage;
    private org.bukkit.NamespacedKey itemModel;
    private Integer customModelData;
    private Integer maxStack;
    private org.bukkit.inventory.meta.components.StubEquippableComponent equippable;
    private final Map<Enchantment,Integer> enchants = new HashMap<>();
    private final StubPersistentDataContainer pdc = new StubPersistentDataContainer();
    public void displayName(Component name) { this.name = name; }
    public Component displayName() { return name; }
    public boolean hasItemName() { return itemName != null; }
    public Component itemName() { return itemName; }
    public void itemName(Component value) { itemName = value; }
    public void lore(List<Component> lines) { this.lore = lines; }
    public List<Component> lore() { return lore; }
    public boolean isUnbreakable() { return unbreakable; }
    public void setUnbreakable(boolean value) { unbreakable = value; }
    public boolean hasAttributeModifiers() { return customAttributes; }
    public void testSetCustomAttributes(boolean value) { customAttributes = value; }
    public boolean hasItemModel() { return itemModel != null; }
    public org.bukkit.NamespacedKey getItemModel() { return itemModel; }
    public void setItemModel(org.bukkit.NamespacedKey model) { itemModel = model; }
    public boolean hasEquippable() { return equippable != null; }
    public org.bukkit.inventory.meta.components.EquippableComponent getEquippable() { return equippable == null ? new org.bukkit.inventory.meta.components.StubEquippableComponent() : equippable.copy(); }
    public void setEquippable(org.bukkit.inventory.meta.components.EquippableComponent component) { equippable = component == null ? null : ((org.bukkit.inventory.meta.components.StubEquippableComponent) component).copy(); }
    public void setMaxStackSize(Integer max) { maxStack = max; }
    public boolean hasCustomModelDataComponent() { return customModelData != null; }
    public void setCustomModelData(Integer data) { customModelData = data; }
    public Integer testCustomModelData() { return customModelData; }
    public boolean addEnchant(Enchantment e, int level, boolean ignore) { enchants.put(e,level); return true; }
    public boolean removeEnchant(Enchantment e) { return enchants.remove(e) != null; }
    public Map<Enchantment,Integer> getEnchants() { return new HashMap<>(enchants); }
    public PersistentDataContainer getPersistentDataContainer() { return pdc; }
    public int getDamage() { return damage; }
    public void setDamage(int damage) { this.damage = damage; }
    public boolean hasMaxDamage() { return maxDamage != null; }
    public int getMaxDamage() { return maxDamage == null ? 0 : maxDamage; }
    public void setMaxDamage(Integer maxDamage) { this.maxDamage = maxDamage; }
    public StubItemMeta copy() {
        StubItemMeta result;
        try { result = getClass().getDeclaredConstructor().newInstance(); }
        catch (ReflectiveOperationException e) { result = new StubItemMeta(); }
        result.name=name; result.itemName=itemName; result.lore=new ArrayList<>(lore); result.damage=damage; result.maxDamage=maxDamage; result.itemModel=itemModel;
        result.customModelData=customModelData; result.unbreakable=unbreakable; result.customAttributes=customAttributes;
        result.maxStack=maxStack; result.equippable=equippable == null ? null : equippable.copy();
        result.enchants.putAll(enchants); result.pdc.values.putAll(pdc.values);
        if (this instanceof StubEnchantmentStorageMeta a && result instanceof StubEnchantmentStorageMeta b) b.stored.putAll(a.stored);
        if (this instanceof StubBundleMeta a && result instanceof StubBundleMeta b) b.setItems(a.getItems());
        if (this instanceof StubBlockStateMeta a && result instanceof StubBlockStateMeta b && a.hasBlockState()) {
            b.setBlockState(a.getBlockState()); b.testOpaqueData(a.testOpaqueData());
        }
        if (this instanceof StubPotionMeta a && result instanceof StubPotionMeta b) {
            b.setBasePotionType(a.getBasePotionType());
            for (var effect : a.getCustomEffects()) b.addCustomEffect(effect, false);
        }
        return result;
    }
    @Override public boolean equals(Object value) {
        return value instanceof StubItemMeta other && same(other) && lore.equals(other.lore);
    }
    @Override public int hashCode() { return java.util.Objects.hash(damage, maxDamage, itemModel, customModelData, enchants, pdc.values, lore); }
    private static boolean sameStacks(java.util.List<org.bukkit.inventory.ItemStack> first, java.util.List<org.bukkit.inventory.ItemStack> second) {
        if(first.size()!=second.size())return false;
        for(int i=0;i<first.size();i++) {
            var a=first.get(i);var b=second.get(i);
            if(a==null || b==null) { if(a!=b)return false; }
            else if(a.getAmount()!=b.getAmount() || !a.isSimilar(b)) return false;
        }
        return true;
    }
    private static boolean sameBlockState(StubBlockStateMeta a, StubBlockStateMeta b) {
        if(a.hasBlockState()!=b.hasBlockState() || !java.util.Objects.equals(a.testOpaqueData(),b.testOpaqueData()))return false;
        if(!a.hasBlockState())return true;
        var as=a.getBlockState();var bs=b.getBlockState();
        if(as instanceof io.papermc.paper.block.TileStateInventoryHolder ah && bs instanceof io.papermc.paper.block.TileStateInventoryHolder bh)
            return sameStacks(java.util.Arrays.asList(ah.getSnapshotInventory().getContents()), java.util.Arrays.asList(bh.getSnapshotInventory().getContents()));
        if(as instanceof org.bukkit.inventory.InventoryHolder ah && bs instanceof org.bukkit.inventory.InventoryHolder bh)
            return sameStacks(java.util.Arrays.asList(ah.getInventory().getContents()), java.util.Arrays.asList(bh.getInventory().getContents()));
        return as==bs;
    }
    public boolean same(StubItemMeta other) {
        String a=name instanceof StubComponent c ? c.content : String.valueOf(name);
        String b=other.name instanceof StubComponent c ? c.content : String.valueOf(other.name);
        return a.equals(b) && java.util.Objects.equals(itemName, other.itemName) && unbreakable==other.unbreakable && customAttributes==other.customAttributes && damage==other.damage && java.util.Objects.equals(maxDamage, other.maxDamage) && java.util.Objects.equals(itemModel, other.itemModel)
                && java.util.Objects.equals(customModelData, other.customModelData)
                && enchants.equals(other.enchants) && pdc.values.equals(other.pdc.values) && lore.equals(other.lore)
                && (!(this instanceof StubBundleMeta bundle) || (other instanceof StubBundleMeta otherBundle && sameStacks(bundle.getItems(),otherBundle.getItems())))
                && (!(this instanceof StubBlockStateMeta block) || (other instanceof StubBlockStateMeta otherBlock && sameBlockState(block,otherBlock)))
                && (!(this instanceof StubEnchantmentStorageMeta book) || (other instanceof StubEnchantmentStorageMeta otherBook && book.stored.equals(otherBook.stored)))
                && (!(this instanceof StubPotionMeta potion) || (other instanceof StubPotionMeta otherPotion
                    && potion.getBasePotionType()==otherPotion.getBasePotionType()
                    && potion.getCustomEffects().equals(otherPotion.getCustomEffects())));
    }
}
