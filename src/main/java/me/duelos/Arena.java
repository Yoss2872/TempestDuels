package me.duelos;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

final class Arena {
    static final int MAX_BLOCKS = 500_000;
    final String name;
    final Set<String> kits = new HashSet<>();
    String world;
    int[] min, max;
    Location spawn1, spawn2;
    List<String> snapshot;
    boolean busy, ffa;

    Arena(String name) { this.name = name; }

    boolean ready() { return snapshot != null && spawn1 != null && spawn2 != null; }

    World world() { return Bukkit.getWorld(world); }

    boolean contains(Location l) {
        if (min == null || l.getWorld() == null || !l.getWorld().getName().equals(world)) return false;
        int x = l.getBlockX(), y = l.getBlockY(), z = l.getBlockZ();
        return x >= min[0] && x <= max[0] && y >= min[1] && y <= max[1] && z >= min[2] && z <= max[2];
    }

    private Block block(int index) {
        int dx = max[0] - min[0] + 1, dz = max[2] - min[2] + 1;
        return world().getBlockAt(min[0] + index % dx, min[1] + index / (dx * dz), min[2] + (index / dx) % dz);
    }

    private int volume() {
        return (max[0] - min[0] + 1) * (max[1] - min[1] + 1) * (max[2] - min[2] + 1);
    }

    boolean select(Location a, Location b) {
        world = a.getWorld().getName();
        min = new int[]{Math.min(a.getBlockX(), b.getBlockX()), Math.min(a.getBlockY(), b.getBlockY()), Math.min(a.getBlockZ(), b.getBlockZ())};
        max = new int[]{Math.max(a.getBlockX(), b.getBlockX()), Math.max(a.getBlockY(), b.getBlockY()), Math.max(a.getBlockZ(), b.getBlockZ())};
        long size = (long) (max[0] - min[0] + 1) * (max[1] - min[1] + 1) * (max[2] - min[2] + 1);
        if (size > MAX_BLOCKS) {
            min = max = null;
            snapshot = null;
            return false;
        }
        snapshot = new ArrayList<>((int) size);
        for (int i = 0; i < size; i++) snapshot.add(block(i).getBlockData().getAsString());
        return true;
    }

    /** Deja los bloques como estaban y borra lo que quedo tirado. */
    void reset() {
        if (snapshot == null || world() == null) return;
        Map<String, BlockData> cache = new HashMap<>();
        // Dos pasadas: la segunda repone antorchas y otros bloques que necesitan apoyo.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < volume(); i++) {
                Block b = block(i);
                BlockData want = cache.computeIfAbsent(snapshot.get(i), Bukkit::createBlockData);
                if (!b.getBlockData().equals(want)) b.setBlockData(want, false);
            }
        }
        BoundingBox box = new BoundingBox(min[0], min[1], min[2], max[0] + 1, max[1] + 1, max[2] + 1);
        for (Entity e : world().getNearbyEntities(box))
            if (!(e instanceof Player)) switch (e.getType().name()) {
                case "ITEM", "ARROW", "SPECTRAL_ARROW", "TRIDENT", "END_CRYSTAL", "EXPERIENCE_ORB",
                     "ENDER_PEARL", "AREA_EFFECT_CLOUD", "TNT", "FALLING_BLOCK" -> e.remove();
                default -> { }
            }
    }

    void save(File folder) throws IOException {
        YamlConfiguration y = new YamlConfiguration();
        y.set("kits", new ArrayList<>(kits));
        y.set("world", world);
        y.set("ffa", ffa);
        y.set("spawn1", spawn1);
        y.set("spawn2", spawn2);
        if (min != null) {
            y.set("min", List.of(min[0], min[1], min[2]));
            y.set("max", List.of(max[0], max[1], max[2]));
        }
        y.save(new File(folder, name + ".yml"));
        if (snapshot != null) {
            try (Writer w = new OutputStreamWriter(new GZIPOutputStream(new FileOutputStream(new File(folder, name + ".blocks"))), "UTF-8")) {
                for (String s : snapshot) w.write(s + "\n");
            }
        }
    }

    static Arena load(File yml) throws IOException {
        Arena a = new Arena(yml.getName().replace(".yml", ""));
        YamlConfiguration y = YamlConfiguration.loadConfiguration(yml);
        a.kits.addAll(y.getStringList("kits"));
        a.world = y.getString("world");
        a.ffa = y.getBoolean("ffa");
        a.spawn1 = y.getLocation("spawn1");
        a.spawn2 = y.getLocation("spawn2");
        if (y.contains("min")) {
            a.min = y.getIntegerList("min").stream().mapToInt(Integer::intValue).toArray();
            a.max = y.getIntegerList("max").stream().mapToInt(Integer::intValue).toArray();
        }
        File blocks = new File(yml.getParentFile(), a.name + ".blocks");
        if (blocks.exists()) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(new FileInputStream(blocks)), "UTF-8"))) {
                a.snapshot = new ArrayList<>(r.lines().toList());
            }
        }
        return a;
    }
}
