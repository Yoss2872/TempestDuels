package me.duelos;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;

import java.io.File;
import java.io.IOException;
import java.util.*;

/** Puntos por kit (empiezan en 1500) y hologramas con el top 10. */
final class Ranking {
    static final int START = 1500;
    private final Duelos plugin;
    private final File pointsFile, boardsFile;
    private final YamlConfiguration points, boards;
    private final Map<String, TextDisplay> shown = new HashMap<>();

    Ranking(Duelos plugin) {
        this.plugin = plugin;
        pointsFile = new File(plugin.getDataFolder(), "ranking.yml");
        boardsFile = new File(plugin.getDataFolder(), "hologramas.yml");
        points = YamlConfiguration.loadConfiguration(pointsFile);
        boards = YamlConfiguration.loadConfiguration(boardsFile);
    }

    int get(String uuid, String kit) { return points.getInt(uuid + ".kits." + kit, START); }

    /** Promedio de todos los kits. */
    int general(String uuid) {
        double sum = 0;
        for (String kit : plugin.kits.names()) sum += get(uuid, kit);
        return (int) Math.round(sum / plugin.kits.names().size());
    }

    /** Elo con el promedio de cada equipo: entre iguales +-10, maximo 20. Devuelve los puntos movidos. */
    int record(List<UUID> winners, List<UUID> losers, String kit) {
        double rw = winners.stream().mapToInt(u -> get(u.toString(), kit)).average().orElse(START);
        double rl = losers.stream().mapToInt(u -> get(u.toString(), kit)).average().orElse(START);
        int delta = (int) Math.round(20 * (1 - 1 / (1 + Math.pow(10, (rl - rw) / 400.0))));
        winners.forEach(u -> add(u, kit, delta));
        losers.forEach(u -> add(u, kit, -delta));
        save(points, pointsFile);
        refresh();
        return delta;
    }

    private void add(UUID u, String kit, int delta) {
        String id = u.toString();
        String name = Bukkit.getOfflinePlayer(u).getName();
        if (name != null) points.set(id + ".name", name);
        points.set(id + ".kits." + kit, Math.max(0, get(id, kit) + delta));
    }

    private Component text(String type) {
        boolean general = type.equals("general");
        record Row(String name, int score) { }
        List<Row> rows = new ArrayList<>();
        for (String id : points.getKeys(false)) {
            if (!general && !points.contains(id + ".kits." + type)) continue;
            rows.add(new Row(points.getString(id + ".name", "?"), general ? general(id) : get(id, type)));
        }
        rows.sort(Comparator.comparingInt(Row::score).reversed());
        Component out = Component.text("⚔ Top 10 · " + (general ? "General" : Duelos.kitName(type)) + " ⚔", NamedTextColor.GOLD);
        for (int i = 0; i < 10; i++) {
            Component line = i < rows.size()
                    ? Component.text(rows.get(i).name() + " ", NamedTextColor.WHITE)
                            .append(Component.text(rows.get(i).score(), NamedTextColor.YELLOW))
                    : Component.text("---", NamedTextColor.DARK_GRAY);
            out = out.append(Component.newline()).append(Component.text((i + 1) + ". ", NamedTextColor.GRAY)).append(line);
        }
        return out;
    }

    void place(String type, Location l) {
        remove(type);
        boards.set(type, l.clone().add(0, 1.5, 0));
        save(boards, boardsFile);
        refresh();
    }

    boolean remove(String type) {
        TextDisplay old = shown.remove(type);
        if (old != null) old.remove();
        boolean existed = boards.contains(type);
        boards.set(type, null);
        save(boards, boardsFile);
        return existed;
    }

    /** Crea o actualiza los hologramas en los chunks cargados. No se guardan en el mundo, asi no se duplican. */
    void refresh() {
        for (String type : boards.getKeys(false)) {
            Location l = boards.getLocation(type);
            if (l == null || !l.isWorldLoaded() || !l.getWorld().isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) continue;
            TextDisplay d = shown.get(type);
            if (d == null || !d.isValid()) {
                d = l.getWorld().spawn(l, TextDisplay.class, e -> {
                    e.setPersistent(false);
                    e.setBillboard(Display.Billboard.CENTER);
                });
                shown.put(type, d);
            }
            d.text(text(type));
        }
    }

    void shutdown() {
        shown.values().forEach(TextDisplay::remove);
        shown.clear();
    }

    private void save(YamlConfiguration y, File f) {
        try { y.save(f); } catch (IOException e) { plugin.getLogger().severe(f.getName() + ": " + e); }
    }
}
