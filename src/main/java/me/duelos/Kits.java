package me.duelos;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** Kits: 41 casillas (0-35 inventario, 36 botas, 37 pantalon, 38 peto, 39 casco, 40 mano izquierda). */
final class Kits {
    static final int SIZE = 41;
    private final File file;
    private final Map<String, ItemStack[]> kits = new LinkedHashMap<>();

    Kits(File folder) {
        file = new File(folder, "kits.yml");
        defaults();
        if (file.exists()) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
            for (String name : kits.keySet()) {
                List<?> list = y.getList(name);
                if (list == null) continue;
                ItemStack[] items = new ItemStack[SIZE];
                for (int i = 0; i < Math.min(SIZE, list.size()); i++)
                    if (list.get(i) instanceof ItemStack it) items[i] = it;
                kits.put(name, items);
            }
        } else save();
    }

    Set<String> names() { return kits.keySet(); }

    boolean exists(String n) { return kits.containsKey(n); }

    ItemStack[] get(String n) {
        ItemStack[] src = kits.get(n), out = new ItemStack[SIZE];
        for (int i = 0; i < SIZE; i++) out[i] = src[i] == null ? null : src[i].clone();
        return out;
    }

    void set(String n, ItemStack[] items) {
        kits.put(n, items);
        save();
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        kits.forEach((n, i) -> y.set(n, Arrays.asList(i)));
        try { y.save(file); } catch (IOException e) { throw new IllegalStateException(e); }
    }

    static Material icon(String kit) {
        return mat(switch (kit) {
            case "uhc" -> "GOLDEN_APPLE";
            case "espada" -> "DIAMOND_SWORD";
            case "diamante" -> "DIAMOND_CHESTPLATE";
            case "op" -> "NETHERITE_CHESTPLATE";
            case "sumo" -> "SLIME_BALL";
            case "box" -> "RED_DYE";
            case "crystal" -> "END_CRYSTAL";
            case "mace" -> "MACE";
            case "arco" -> "BOW";
            case "soup" -> "MUSHROOM_STEW";
            case "pociones" -> "SPLASH_POTION";
            case "spears" -> "NETHERITE_SPEAR";
            case "macespears" -> "IRON_SPEAR";
            case "maceelytra" -> "ELYTRA";
            case "hacha" -> "DIAMOND_AXE";
            default -> "IRON_SWORD";
        });
    }

    private static Material mat(String name) {
        Material m = Material.matchMaterial(name);
        return m != null ? m : Material.STONE;
    }

    private static ItemStack item(String name, int amount) { return new ItemStack(mat(name), amount); }

    private static ItemStack ench(String name, Object... enchants) {
        ItemStack it = item(name, 1);
        var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
        for (int i = 0; i < enchants.length; i += 2) {
            Enchantment e = registry.get(NamespacedKey.minecraft((String) enchants[i]));
            if (e != null) it.addUnsafeEnchantment(e, (Integer) enchants[i + 1]);
        }
        return it;
    }

    private static ItemStack potion(String material, PotionType type) {
        ItemStack it = item(material, 1);
        PotionMeta meta = (PotionMeta) it.getItemMeta();
        meta.setBasePotionType(type);
        it.setItemMeta(meta);
        return it;
    }

    private static void armor(ItemStack[] k, String tier, int protection) {
        String[] parts = {"BOOTS", "LEGGINGS", "CHESTPLATE", "HELMET"};
        for (int i = 0; i < 4; i++)
            k[36 + i] = protection > 0 ? ench(tier + "_" + parts[i], "protection", protection) : item(tier + "_" + parts[i], 1);
    }

    private void kit(String name, String armorTier, int protection, ItemStack... items) {
        ItemStack[] k = new ItemStack[SIZE];
        if (armorTier != null) armor(k, armorTier, protection);
        System.arraycopy(items, 0, k, 0, items.length);
        kits.put(name, k);
    }

    private void defaults() {
        kit("uhc", "DIAMOND", 2, ench("DIAMOND_SWORD", "sharpness", 3), item("DIAMOND_AXE", 1), item("BOW", 1),
                item("GOLDEN_APPLE", 8), item("WATER_BUCKET", 1), item("LAVA_BUCKET", 1), item("COBBLESTONE", 64),
                item("COOKED_BEEF", 32), item("ARROW", 24), item("DIAMOND_PICKAXE", 1));
        kits.get("uhc")[40] = item("SHIELD", 1);
        kit("espada", "DIAMOND", 0, item("DIAMOND_SWORD", 1), item("COOKED_BEEF", 32));
        kit("diamante", "DIAMOND", 0, item("DIAMOND_SWORD", 1), item("DIAMOND_AXE", 1), item("COBBLESTONE", 64),
                item("COOKED_BEEF", 32), item("DIAMOND_PICKAXE", 1));
        kits.get("diamante")[40] = item("SHIELD", 1);
        kit("op", "NETHERITE", 4, ench("NETHERITE_SWORD", "sharpness", 5), ench("NETHERITE_AXE", "sharpness", 5),
                item("ENCHANTED_GOLDEN_APPLE", 8), potion("SPLASH_POTION", PotionType.STRONG_STRENGTH),
                potion("SPLASH_POTION", PotionType.STRONG_SWIFTNESS), potion("SPLASH_POTION", PotionType.STRONG_HEALING),
                potion("SPLASH_POTION", PotionType.STRONG_HEALING), item("TOTEM_OF_UNDYING", 1), item("TOTEM_OF_UNDYING", 1));
        kits.get("op")[40] = item("TOTEM_OF_UNDYING", 1);
        kit("sumo", null, 0);
        kit("box", null, 0);
        kit("crystal", "NETHERITE", 4, ench("NETHERITE_SWORD", "sharpness", 5), item("END_CRYSTAL", 64),
                item("OBSIDIAN", 64), item("ENDER_PEARL", 16), item("GOLDEN_APPLE", 32), item("TOTEM_OF_UNDYING", 1),
                item("TOTEM_OF_UNDYING", 1), item("TOTEM_OF_UNDYING", 1), ench("NETHERITE_PICKAXE", "efficiency", 5));
        kits.get("crystal")[40] = item("TOTEM_OF_UNDYING", 1);
        kit("mace", "DIAMOND", 2, ench("MACE", "density", 3), item("DIAMOND_AXE", 1), item("WIND_CHARGE", 64),
                item("GOLDEN_APPLE", 8), item("ENDER_PEARL", 8));
        kits.get("mace")[40] = item("SHIELD", 1);
        kit("arco", "LEATHER", 0, ench("BOW", "infinity", 1), item("ARROW", 1), item("COOKED_BEEF", 32));
        ItemStack[] soup = new ItemStack[36];
        soup[0] = ench("DIAMOND_SWORD", "sharpness", 1);
        for (int i = 1; i < 36; i++) soup[i] = item("MUSHROOM_STEW", 1);
        kit("soup", "IRON", 0, soup);
        ItemStack[] pots = new ItemStack[36];
        pots[0] = ench("DIAMOND_SWORD", "sharpness", 2);
        pots[1] = item("COOKED_BEEF", 32);
        pots[2] = potion("SPLASH_POTION", PotionType.STRONG_SWIFTNESS);
        pots[3] = potion("SPLASH_POTION", PotionType.STRONG_STRENGTH);
        for (int i = 4; i < 36; i++) pots[i] = potion("SPLASH_POTION", PotionType.STRONG_HEALING);
        kit("pociones", "DIAMOND", 2, pots);
        kit("spears", "DIAMOND", 2, item("NETHERITE_SPEAR", 1), item("COOKED_BEEF", 32), item("GOLDEN_APPLE", 4));
        kit("macespears", "DIAMOND", 2, item("MACE", 1), item("NETHERITE_SPEAR", 1), item("WIND_CHARGE", 64),
                item("GOLDEN_APPLE", 8), item("COOKED_BEEF", 32));
        kit("maceelytra", "DIAMOND", 2, item("MACE", 1), item("FIREWORK_ROCKET", 64), item("GOLDEN_APPLE", 8),
                item("COOKED_BEEF", 32));
        kits.get("maceelytra")[38] = item("ELYTRA", 1);
        kit("hacha", "DIAMOND", 0, item("DIAMOND_AXE", 1), item("CROSSBOW", 1), item("ARROW", 16), item("COOKED_BEEF", 32));
        kits.get("hacha")[40] = item("SHIELD", 1);
        kit("hierro", "IRON", 0, item("IRON_SWORD", 1), item("COOKED_BEEF", 32));
    }
}
