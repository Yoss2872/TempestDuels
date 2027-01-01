package me.duelos;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** Copia en disco de las cosas de survival, para devolverlas aunque se caiga el servidor. */
final class PlayerState {
    static File file(File folder, Player p) { return new File(folder, p.getUniqueId() + ".yml"); }

    static void save(File folder, Player p) throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        y.set("inventory", Arrays.asList(p.getInventory().getContents()));
        y.set("location", p.getLocation());
        y.set("gamemode", p.getGameMode().name());
        y.set("health", p.getHealth());
        y.set("food", p.getFoodLevel());
        y.set("saturation", (double) p.getSaturation());
        y.set("level", p.getLevel());
        y.set("exp", (double) p.getExp());
        y.set("fire", p.getFireTicks());
        y.set("effects", new ArrayList<>(p.getActivePotionEffects()));
        y.save(file(folder, p));
    }

    static void restore(File folder, Player p) {
        File f = file(folder, p);
        if (!f.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        List<?> list = y.getList("inventory");
        if (list == null) return; // archivo danado: no tocar nada
        p.closeInventory();
        ItemStack[] items = new ItemStack[p.getInventory().getContents().length];
        for (int i = 0; i < Math.min(items.length, list.size()); i++)
            if (list.get(i) instanceof ItemStack it) items[i] = it;
        p.getInventory().setContents(items);
        Location back = y.getLocation("location");
        if (back != null) p.teleport(back);
        p.setGameMode(GameMode.valueOf(y.getString("gamemode", "SURVIVAL")));
        clearEffects(p);
        for (Object o : y.getList("effects", List.of()))
            if (o instanceof PotionEffect e) p.addPotionEffect(e);
        p.setHealth(Math.max(1, Math.min(y.getDouble("health", 20), p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue())));
        p.setFoodLevel(y.getInt("food", 20));
        p.setSaturation((float) y.getDouble("saturation"));
        p.setLevel(y.getInt("level"));
        p.setExp((float) y.getDouble("exp"));
        p.setFireTicks(y.getInt("fire"));
        p.setFallDistance(0);
        p.saveData();
        f.delete();
    }

    static void clearEffects(Player p) {
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
    }
}
