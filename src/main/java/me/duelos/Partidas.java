package me.duelos;

import me.duelos.Duelos.Duel;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Duelos 1v1 y 2v2, y el modo FFA. */
final class Partidas {
    static final long COMBAT_MS = 10_000;
    private final Duelos plugin;

    Partidas(Duelos plugin) { this.plugin = plugin; }

    // ---------- Arenas ----------

    /** Arena lista, sin duelo y sin otros jugadores dentro. */
    Arena freeArena(String kit, Collection<Player> players) {
        return plugin.arenas.values().stream()
                .filter(a -> !a.ffa && !a.busy && usable(a, kit) && empty(a, players))
                .findFirst().orElse(null);
    }

    private boolean usable(Arena a, String kit) { return a.ready() && a.world() != null && a.kits.contains(kit); }

    private boolean empty(Arena a, Collection<Player> allowed) {
        return a.world().getPlayers().stream().noneMatch(o -> !allowed.contains(o)
                && o.getGameMode() != GameMode.SPECTATOR && a.contains(o.getLocation()));
    }

    String noArena(String kit) {
        boolean any = plugin.arenas.values().stream().anyMatch(a -> !a.ffa && a.ready() && a.kits.contains(kit));
        return any ? "Arena ocupada, intenta en un momento." : "No hay arenas disponibles para ese kit.";
    }

    // ---------- Duelo ----------

    boolean start(List<Player> teamA, List<Player> teamB, String kit, double bet) {
        List<Player> all = new ArrayList<>(teamA);
        all.addAll(teamB);
        Player a = teamA.get(0), b = teamB.get(0);
        for (Player p : all)
            if (!p.isOnline() || p.isDead() || plugin.duels.containsKey(p.getUniqueId())) {
                tell(all, "Ahora no se puede empezar.", NamedTextColor.RED);
                return false;
            }
        Arena arena = freeArena(kit, all);
        if (arena == null) { tell(all, noArena(kit), NamedTextColor.RED); return false; }
        String betId = null;
        if (bet > 0) {
            betId = plugin.economy.hold(a, b, bet);
            if (betId == null) {
                tell(all, "Alguno no tiene " + Duelos.money(bet) + " para la apuesta.", NamedTextColor.RED);
                return false;
            }
        }
        if (!saveInventories(all)) {
            plugin.economy.release(betId, null);
            tell(all, "Error al guardar un inventario; duelo cancelado.", NamedTextColor.RED);
            return false;
        }
        Duel d = new Duel(ids(teamA), ids(teamB), kit, arena, false);
        d.bet = bet;
        d.betId = betId;
        arena.busy = true;
        // Registrar antes de teletransportar, para que la proteccion de arena no los bloquee.
        for (Player p : all) {
            plugin.duels.put(p.getUniqueId(), d);
            plugin.outgoing.remove(p.getUniqueId());
            plugin.signs.leave(p.getUniqueId());
        }
        teamA.forEach(p -> prepare(p, kit, arena.spawn1));
        teamB.forEach(p -> prepare(p, kit, arena.spawn2));
        countdown(d);
        return true;
    }

    private static List<UUID> ids(List<Player> players) { return players.stream().map(Player::getUniqueId).toList(); }

    private boolean saveInventories(List<Player> players) {
        for (Player p : players) {
            p.closeInventory(); // devuelve lo que tenga en el cursor antes de guardar
            p.leaveVehicle();
        }
        try {
            for (Player p : players) PlayerState.save(plugin.states, p);
            return true;
        } catch (IOException e) {
            players.forEach(p -> PlayerState.file(plugin.states, p).delete());
            plugin.getLogger().severe("No pude guardar inventarios: " + e);
            return false;
        }
    }

    private void prepare(Player p, String kit, Location spawn) {
        p.teleport(spawn);
        p.setGameMode(GameMode.SURVIVAL);
        p.setFlying(false);
        p.setAllowFlight(false);
        PlayerState.clearEffects(p);
        refill(p, kit);
        p.setFallDistance(0);
    }

    /** Vida, comida y kit completos. */
    private void refill(Player p, String kit) {
        p.getInventory().setContents(plugin.kits.get(kit));
        p.setHealth(p.getAttribute(Attribute.MAX_HEALTH).getValue());
        p.setFoodLevel(20);
        p.setSaturation(10);
        p.setFireTicks(0);
    }

    private void countdown(Duel d) {
        if (d.over) return;
        List<Player> players = online(d.members());
        if (d.seconds == 0) {
            d.fighting = true;
            players.forEach(p -> title(p, "¡Pelea!", "", NamedTextColor.GREEN));
            return;
        }
        players.forEach(p -> title(p, String.valueOf(d.seconds), "/duel cancel para salir", NamedTextColor.YELLOW));
        d.seconds--;
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> countdown(d), 20);
    }

    private void title(Player p, String big, String small, NamedTextColor color) {
        p.showTitle(Title.title(Component.text(big, color, TextDecoration.BOLD), Component.text(small, NamedTextColor.GRAY),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(1100), Duration.ofMillis(200))));
    }

    /** Un jugador cayo. Los cambios se hacen un tick despues, para no teletransportar dentro de un evento. */
    void defeat(Player p, Duel d, String reason) {
        if (d.over || d.out.contains(p.getUniqueId())) return;
        if (d.ffa) {
            d.over = true;
            UUID killer = d.recentAttacker();
            plugin.getServer().getScheduler().runTask(plugin, () -> leaveFfa(p, d, killer));
            return;
        }
        d.out.add(p.getUniqueId());
        if (d.teamOut(p.getUniqueId())) {
            finish(d, d.rivalLeader(p.getUniqueId()), reason);
        } else {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (plugin.duels.get(p.getUniqueId()) != d) return;
                release(p);
                Duelos.msg(p, "Quedaste fuera, tu compañero sigue peleando.", NamedTextColor.YELLOW);
            });
        }
    }

    /** Saca al jugador de su partida y le devuelve sus cosas. */
    private void release(Player p) {
        plugin.duels.remove(p.getUniqueId());
        if (p.isDead()) return; // se le devuelve al reaparecer
        PlayerState.restore(plugin.states, p);
        Arena inside = plugin.arenas.values().stream().filter(a -> a.busy && a.contains(p.getLocation())).findFirst().orElse(null);
        if (inside != null) p.teleport(plugin.getServer().getWorlds().get(0).getSpawnLocation());
    }

    void finish(Duel d, UUID winner, String reason) {
        if (d.over) return;
        d.over = true;
        plugin.getServer().getScheduler().runTask(plugin, () -> close(d, winner, reason));
    }

    void end(Duel d, UUID winner, String reason) {
        if (d.over) return;
        d.over = true;
        close(d, winner, reason);
    }

    private void close(Duel d, UUID winner, String reason) {
        if (d.closed) return;
        d.closed = true;
        d.arena.busy = false;
        List<UUID> winners = winner == null ? List.of() : d.team(winner);
        List<UUID> losers = winner == null ? List.of() : d.team(d.rivalLeader(winner));
        // La vida se lee antes de devolverles sus cosas.
        double hearts = 0;
        for (UUID u : winners) {
            Player p = Bukkit.getPlayer(u);
            if (p != null && !d.out.contains(u)) hearts += (p.getHealth() + p.getAbsorptionAmount()) / 2;
        }
        for (UUID u : d.members()) {
            Player p = Bukkit.getPlayer(u);
            if (p == null) continue;
            if (plugin.duels.get(u) == d) release(p);
            if (winner == null) Duelos.msg(p, reason, NamedTextColor.YELLOW);
        }
        if (winner != null) {
            Bukkit.broadcast(Duelos.prefix()
                    .append(Component.text(names(winners), NamedTextColor.GREEN))
                    .append(Component.text(winners.size() > 1 ? " derrotaron a " : " derrotó a ", NamedTextColor.WHITE))
                    .append(Component.text(names(losers), NamedTextColor.RED))
                    .append(Component.text(" en ", NamedTextColor.WHITE))
                    .append(Component.text(Duelos.kitName(d.kit), NamedTextColor.YELLOW))
                    .append(Component.text(" con " + String.format(Locale.US, "%.1f", hearts) + " ❤", NamedTextColor.RED)));
            int delta = plugin.ranking.record(winners, losers, d.kit);
            online(winners).forEach(p -> {
                Duelos.msg(p, "+" + delta + " puntos en " + Duelos.kitName(d.kit) + ".", NamedTextColor.AQUA);
                reward(p, losers, plugin.getConfig().getDouble("premio", 100));
            });
            online(losers).forEach(p -> Duelos.msg(p, "-" + delta + " puntos en " + Duelos.kitName(d.kit) + ".", NamedTextColor.GRAY));
        }
        plugin.economy.release(d.betId, winner);
        Player leader = winner == null ? null : Bukkit.getPlayer(winner);
        if (d.bet > 0 && leader != null) Duelos.msg(leader, "Te llevas el bote de " + Duelos.money(d.bet * 2) + ".", NamedTextColor.GREEN);
        d.arena.reset();
    }

    /** El jugador se desconecta: tiene que recuperar sus cosas ahora mismo. */
    void quit(Player p) {
        Duel d = plugin.duels.get(p.getUniqueId());
        if (d == null) return;
        if (d.ffa) {
            d.over = true;
            leaveFfa(p, d, d.recentAttacker());
        } else if (d.over) {
            release(p);
        } else if (!d.fighting) {
            end(d, null, p.getName() + " salió.");
        } else {
            d.out.add(p.getUniqueId());
            release(p);
            if (d.teamOut(p.getUniqueId())) end(d, d.rivalLeader(p.getUniqueId()), p.getName() + " salió.");
        }
    }

    /** Al apagar el plugin: todos recuperan sus cosas y se devuelven las apuestas. */
    void shutdown() {
        Set<Duel> matches = new HashSet<>(plugin.duels.values());
        matches.forEach(d -> d.over = d.closed = true);
        for (UUID u : plugin.duels.keySet()) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) PlayerState.restore(plugin.states, p);
        }
        plugin.duels.clear();
        for (Duel d : matches) {
            plugin.economy.release(d.betId, null);
            d.arena.busy = false;
            d.arena.reset();
        }
    }

    // ---------- FFA ----------

    void joinFfa(Player p, String kit) {
        if (!plugin.kits.exists(kit) || kit.equals("box")) {
            Duelos.msg(p, "Ese kit no se puede usar en FFA.", NamedTextColor.RED);
            return;
        }
        if (plugin.duels.containsKey(p.getUniqueId()) || p.isDead()) {
            Duelos.msg(p, "Ahora no puedes entrar.", NamedTextColor.RED);
            return;
        }
        // Primero una arena donde ya haya gente peleando.
        Arena arena = plugin.arenas.values().stream()
                .filter(a -> a.ffa && usable(a, kit) && (a.busy || empty(a, List.of(p))))
                .max(Comparator.comparingInt(a -> a.busy ? 1 : 0)).orElse(null);
        if (arena == null) { Duelos.msg(p, "No hay arenas FFA disponibles para ese kit.", NamedTextColor.RED); return; }
        if (!saveInventories(List.of(p))) { Duelos.msg(p, "Error al guardar tu inventario.", NamedTextColor.RED); return; }
        Duel d = new Duel(List.of(p.getUniqueId()), List.of(), kit, arena, true);
        d.fighting = true;
        d.protectedUntil = System.currentTimeMillis() + 3000;
        arena.busy = true;
        plugin.duels.put(p.getUniqueId(), d);
        plugin.outgoing.remove(p.getUniqueId());
        plugin.signs.leave(p.getUniqueId());
        prepare(p, kit, ThreadLocalRandom.current().nextBoolean() ? arena.spawn1 : arena.spawn2);
        Duelos.msg(p, "Entraste al FFA. /duel leave para salir. Tienes 3 s de protección.", NamedTextColor.GREEN);
    }

    void leave(Player p) {
        Duel d = plugin.duels.get(p.getUniqueId());
        if (d == null || !d.ffa) { Duelos.msg(p, "No estás en un FFA.", NamedTextColor.RED); return; }
        if (d.recentAttacker() != null) {
            Duelos.msg(p, "Estás en combate, espera 10 segundos sin recibir daño.", NamedTextColor.RED);
            return;
        }
        d.over = true;
        leaveFfa(p, d, null);
    }

    private void leaveFfa(Player p, Duel d, UUID killerId) {
        if (plugin.duels.get(p.getUniqueId()) != d) return;
        release(p);
        Duel other = killerId == null ? null : plugin.duels.get(killerId);
        Player killer = killerId == null ? null : Bukkit.getPlayer(killerId);
        if (killer != null && other != null && other.ffa && other.arena == d.arena && !other.over) {
            refill(killer, other.kit);
            Duelos.msg(killer, "Eliminaste a " + p.getName() + ".", NamedTextColor.GREEN);
            Duelos.msg(p, killer.getName() + " te eliminó.", NamedTextColor.RED);
            reward(killer, List.of(p.getUniqueId()), plugin.getConfig().getDouble("premio-ffa", 500));
        } else Duelos.msg(p, "Saliste del FFA.", NamedTextColor.YELLOW);
        boolean someone = plugin.duels.values().stream().anyMatch(x -> x.arena == d.arena);
        if (!someone) {
            d.arena.busy = false;
            d.arena.reset();
        }
    }

    // ---------- Premios ----------

    /** Paga el premio, con un maximo diario contra la misma persona. */
    private void reward(Player p, List<UUID> losers, double amount) {
        if (amount <= 0 || plugin.economy.get() == null) return;
        File file = new File(plugin.getDataFolder(), "premios.yml");
        YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
        String today = LocalDate.now().toString();
        if (!today.equals(data.getString("fecha"))) {
            data = new YamlConfiguration();
            data.set("fecha", today);
        }
        int max = plugin.getConfig().getInt("premios-por-dia-misma-persona", 3);
        String a = p.getUniqueId().toString();
        List<String> pairs = new ArrayList<>();
        for (UUID loser : losers) {
            String b = loser.toString();
            String pair = "parejas." + (a.compareTo(b) < 0 ? a + "_" + b : b + "_" + a);
            if (data.getInt(pair) >= max) {
                Duelos.msg(p, "Sin premio: llegaron al límite de " + max + " por hoy.", NamedTextColor.GRAY);
                return;
            }
            pairs.add(pair);
        }
        for (String pair : pairs) data.set(pair, data.getInt(pair) + 1);
        try {
            data.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("No pude guardar premios.yml, no se paga el premio: " + e);
            return;
        }
        if (plugin.economy.pay(p, amount)) Duelos.msg(p, "Ganaste " + Duelos.money(amount) + ".", NamedTextColor.GREEN);
    }

    // ---------- Utilidades ----------

    private static List<Player> online(Collection<UUID> ids) {
        return ids.stream().map(Bukkit::getPlayer).filter(Objects::nonNull).toList();
    }

    private static String names(List<UUID> ids) {
        return String.join(" y ", ids.stream().map(u -> String.valueOf(Bukkit.getOfflinePlayer(u).getName())).toList());
    }

    private static void tell(List<Player> players, String text, NamedTextColor color) {
        players.forEach(p -> Duelos.msg(p, text, color));
    }
}
