package me.duelos;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class Duelos extends JavaPlugin {
    record Request(UUID from, UUID to, String kit, double bet, boolean team, long expires) { }

    /** Un duelo (dos equipos) o la participacion de un jugador en un FFA. */
    static final class Duel {
        final List<UUID> teamA, teamB;
        final String kit;
        final Arena arena;
        final boolean ffa;
        final Set<UUID> out = new HashSet<>();
        final Map<UUID, Integer> hits = new HashMap<>();
        boolean fighting, over, closed;
        int seconds = 5;
        double bet;
        String betId;
        UUID lastAttacker;
        long lastHit, protectedUntil;

        Duel(List<UUID> teamA, List<UUID> teamB, String kit, Arena arena, boolean ffa) {
            this.teamA = teamA;
            this.teamB = teamB;
            this.kit = kit;
            this.arena = arena;
            this.ffa = ffa;
        }

        List<UUID> members() {
            List<UUID> all = new ArrayList<>(teamA);
            all.addAll(teamB);
            return all;
        }

        List<UUID> team(UUID u) { return teamA.contains(u) ? teamA : teamB; }

        UUID rivalLeader(UUID u) { return (teamA.contains(u) ? teamB : teamA).get(0); }

        boolean teamOut(UUID u) { return out.containsAll(team(u)); }

        UUID recentAttacker() {
            return System.currentTimeMillis() - lastHit < Partidas.COMBAT_MS ? lastAttacker : null;
        }
    }

    /** Menu de kits (para retar) o editor de un kit. */
    static final class Menu implements InventoryHolder {
        final UUID target;
        final String editing;
        String chosen;
        double bet;
        boolean team;
        Inventory inventory;

        Menu(UUID target, String editing) {
            this.target = target;
            this.editing = editing;
        }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    static final class Selection {
        final Arena arena;
        Location first;

        Selection(Arena arena) { this.arena = arena; }
    }

    Kits kits;
    Economia economy;
    Ranking ranking;
    Carteles signs;
    Partidas matches;
    final Equipos parties = new Equipos();
    File states, arenaFolder;
    NamespacedKey wandKey;
    final Map<String, Arena> arenas = new LinkedHashMap<>();
    final Map<UUID, Duel> duels = new HashMap<>();
    final Map<UUID, Request> outgoing = new HashMap<>();
    final Map<UUID, Selection> selections = new HashMap<>();

    @Override
    public void onEnable() {
        states = new File(getDataFolder(), "inventarios");
        arenaFolder = new File(getDataFolder(), "arenas");
        states.mkdirs();
        arenaFolder.mkdirs();
        wandKey = new NamespacedKey(this, "wand");
        kits = new Kits(getDataFolder());
        getConfig().addDefault("premio", 100.0);
        getConfig().addDefault("premio-ffa", 500.0);
        getConfig().addDefault("premios-por-dia-misma-persona", 3);
        getConfig().options().copyDefaults(true);
        saveConfig();
        File[] files = arenaFolder.listFiles((d, n) -> n.endsWith(".yml"));
        if (files != null) for (File f : files) {
            try {
                Arena a = Arena.load(f);
                arenas.put(a.name, a);
            } catch (IOException e) {
                getLogger().warning("No pude cargar la arena " + f.getName() + ": " + e);
            }
        }
        getServer().getPluginManager().registerEvents(new Listeners(this), this);
        economy = new Economia(this);
        ranking = new Ranking(this);
        signs = new Carteles(this);
        matches = new Partidas(this);
        getServer().getPluginManager().registerEvents(signs, this);
        getServer().getScheduler().runTask(this, economy::refundPending);
        getServer().getScheduler().runTaskTimer(this, ranking::refresh, 40, 100);
        // Por si el servidor se cayo a mitad de un duelo. Espera a que carguen los mundos.
        getServer().getScheduler().runTask(this, () -> arenas.values().forEach(Arena::reset));
    }

    @Override
    public void onDisable() {
        if (matches != null) matches.shutdown();
        if (ranking != null) ranking.shutdown();
    }

    static Component prefix() {
        return Component.text("⚔ Duelos » ", NamedTextColor.GOLD, TextDecoration.BOLD)
                .decoration(TextDecoration.BOLD, false);
    }

    static String kitName(String kit) {
        return switch (kit) {
            case "uhc" -> "UHC";
            case "op" -> "OP";
            case "macespears" -> "Mace + Spears";
            case "maceelytra" -> "Mace + Elytra";
            default -> Character.toUpperCase(kit.charAt(0)) + kit.substring(1);
        };
    }

    private void sendChallenge(Player from, Player to, String kit, double bet, boolean team) {
        String accept = "/duel accept " + from.getName(), deny = "/duel deny " + from.getName();
        to.sendMessage(prefix()
                .append(Component.text(from.getName(), NamedTextColor.AQUA))
                .append(Component.text(" te ha mandado un duelo " + (team ? "2 vs 2 " : "") + "con el kit ", NamedTextColor.WHITE))
                .append(Component.text(kitName(kit), NamedTextColor.YELLOW))
                .append(Component.text(bet > 0 ? " (apuesta de " + money(bet) + " cada uno)" : "", NamedTextColor.GREEN))
                .append(Component.text(". ¿Aceptas?", NamedTextColor.WHITE)));
        to.sendMessage(Component.text("   ")
                .append(Component.text("[SÍ]", NamedTextColor.GREEN, TextDecoration.BOLD).clickEvent(ClickEvent.runCommand(accept)))
                .append(Component.text("   "))
                .append(Component.text("[NO]", NamedTextColor.RED, TextDecoration.BOLD).clickEvent(ClickEvent.runCommand(deny))));
        to.sendMessage(Component.text("   Bedrock: " + accept + "  o  " + deny, NamedTextColor.GRAY));
    }

    static void msg(CommandSender s, String text, NamedTextColor color) {
        s.sendMessage(prefix().append(Component.text(text, color)));
    }

    // ---------- Comandos ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            msg(sender, "Solo jugadores.", NamedTextColor.RED);
            return true;
        }
        switch (command.getName()) {
            case "queue" -> cancelRequest(p);
            case "duelscoreboard" -> scoreboard(p, args);
            case "setduelarena" -> setArena(p, args);
            case "setduelspawn" -> setSpawn(p, args, true);
            case "setduelspawn2" -> setSpawn(p, args, false);
            default -> duelCommand(p, args);
        }
        return true;
    }

    private void duelCommand(Player p, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "send", "2v2" -> {
                if (args.length < 2) { help(p); return; }
                Player t = Bukkit.getPlayerExact(args[1]);
                if (t == null || t.equals(p)) { msg(p, "Jugador no válido.", NamedTextColor.RED); return; }
                String kit = null;
                double bet = 0;
                int next = 2;
                if (args.length > next && kits.exists(args[next].toLowerCase(Locale.ROOT)))
                    kit = args[next++].toLowerCase(Locale.ROOT);
                if (args.length > next) {
                    bet = amount(args[next++]);
                    if (bet <= 0) { msg(p, "Kit o apuesta no válidos.", NamedTextColor.RED); return; }
                }
                if (args.length > next) { help(p); return; }
                boolean team = sub.equals("2v2");
                if (kit != null) sendRequest(p, t, kit, bet, team);
                else openMenu(p, t, bet, team);
            }
            case "party" -> parties.command(p, args);
            case "ffa" -> {
                if (args.length < 2) msg(p, "/duel ffa <kit>", NamedTextColor.YELLOW);
                else matches.joinFfa(p, args[1].toLowerCase(Locale.ROOT));
            }
            case "leave" -> matches.leave(p);
            case "ffaarena" -> toggleFfa(p, args);
            case "accept" -> answer(p, args, true);
            case "deny" -> answer(p, args, false);
            case "cancel" -> {
                Duel d = duels.get(p.getUniqueId());
                if (d == null || d.fighting) msg(p, "No tienes un duelo por empezar.", NamedTextColor.RED);
                else matches.end(d, null, p.getName() + " canceló el duelo.");
            }
            case "kit" -> {
                if (!p.hasPermission("duelos.admin") || args.length < 3 || !args[1].equalsIgnoreCase("edit")
                        || !kits.exists(args[2].toLowerCase(Locale.ROOT))) {
                    msg(p, "Uso (OP): /duel kit edit <" + String.join("|", kits.names()) + ">", NamedTextColor.RED);
                    return;
                }
                editKit(p, args[2].toLowerCase(Locale.ROOT));
            }
            default -> help(p);
        }
    }

    /** Cantidad positiva con hasta dos decimales; 0 si no vale. */
    private static double amount(String text) {
        if (!text.matches("[0-9]{1,12}(\\.[0-9]{1,2})?")) return 0;
        return Double.parseDouble(text);
    }

    static String money(double amount) {
        return "$" + (amount == Math.floor(amount) ? String.valueOf((long) amount) : String.format(Locale.US, "%.2f", amount));
    }

    private void scoreboard(Player p, String[] args) {
        String type = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "general";
        String action = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        if (!type.equals("general") && !kits.exists(type)) { msg(p, "Ese kit no existe.", NamedTextColor.RED); return; }
        if (action.equals("set")) {
            ranking.place(type, p.getLocation());
            msg(p, "Holograma creado (" + type + ").", NamedTextColor.GREEN);
        } else if (action.equals("remove")) {
            msg(p, ranking.remove(type) ? "Holograma quitado." : "No había holograma de ese tipo.", NamedTextColor.YELLOW);
        } else msg(p, "Uso: /duelscoreboard set|remove [general|kit]", NamedTextColor.RED);
    }

    private void toggleFfa(Player p, String[] args) {
        Arena a = args.length < 2 ? null : arenas.get(args[1].toLowerCase(Locale.ROOT));
        if (!p.hasPermission("duelos.admin") || a == null || a.busy) {
            msg(p, "Uso (OP): /duel ffaarena <arena creada y libre>", NamedTextColor.RED);
            return;
        }
        a.ffa = !a.ffa;
        saveArena(p, a);
        msg(p, "La arena " + a.name + (a.ffa ? " ahora es de FFA." : " vuelve a ser de duelos."), NamedTextColor.AQUA);
    }

    private void help(Player p) {
        msg(p, "/duel send <jugador> [kit] [apuesta]", NamedTextColor.YELLOW);
        msg(p, "/duel accept <jugador>  |  /duel deny <jugador>", NamedTextColor.YELLOW);
        msg(p, "/duel party invite|accept <jugador>  |  /duel party leave", NamedTextColor.YELLOW);
        msg(p, "/duel 2v2 <líder rival> [kit] [apuesta]", NamedTextColor.YELLOW);
        msg(p, "/duel ffa <kit>  |  /duel leave", NamedTextColor.YELLOW);
        msg(p, "/duel cancel (durante la cuenta atrás)  |  /queue leave", NamedTextColor.YELLOW);
        msg(p, "Kits: " + String.join(", ", kits.names()), NamedTextColor.GRAY);
        if (p.hasPermission("duelos.admin")) {
            msg(p, "/setduelarena <nombre> <kit...|todos>", NamedTextColor.AQUA);
            msg(p, "/setduelspawn <nombre>  |  /setduelspawn2 <nombre>", NamedTextColor.AQUA);
            msg(p, "/duel kit edit <kit>", NamedTextColor.AQUA);
            msg(p, "/duelscoreboard set|remove [general|kit]", NamedTextColor.AQUA);
            msg(p, "/duel ffaarena <arena>", NamedTextColor.AQUA);
            msg(p, "Cartel: línea 1 [duelo] o [ffa], línea 2 el kit", NamedTextColor.AQUA);
        }
    }

    private void cancelRequest(Player p) {
        boolean queued = signs.leave(p.getUniqueId());
        Request r = outgoing.remove(p.getUniqueId());
        msg(p, r == null && !queued ? "No tienes retos pendientes." : "Reto cancelado.", NamedTextColor.YELLOW);
    }

    /** Los dos equipos de un reto, o null (avisando) si no son validos. */
    private List<List<Player>> teams(Player notify, Player from, Player to, boolean team) {
        List<Player> a = team ? parties.team(from.getUniqueId()) : List.of(from);
        List<Player> b = team ? parties.team(to.getUniqueId()) : List.of(to);
        if (a == null || b == null || !a.get(0).equals(from) || a.contains(to)) {
            msg(notify, "Para el 2v2 ambos necesitan party, y reta el líder.", NamedTextColor.RED);
            return null;
        }
        return List.of(a, b);
    }

    void sendRequest(Player p, Player t, String kit, double bet, boolean team) {
        if (!kits.exists(kit)) { msg(p, "Ese kit no existe.", NamedTextColor.RED); return; }
        List<List<Player>> teams = teams(p, p, t, team);
        if (teams == null) return;
        Player rival = teams.get(1).get(0);
        List<Player> all = new ArrayList<>(teams.get(0));
        all.addAll(teams.get(1));
        if (all.stream().anyMatch(x -> duels.containsKey(x.getUniqueId()))) {
            msg(p, "Alguno ya está en un duelo.", NamedTextColor.RED);
            return;
        }
        if (matches.freeArena(kit, all) == null) { msg(p, matches.noArena(kit), NamedTextColor.RED); return; }
        if (bet > 0 && !economy.has(p, bet)) {
            msg(p, "No tienes " + money(bet) + " para apostar.", NamedTextColor.RED);
            return;
        }
        Request old = outgoing.get(p.getUniqueId());
        if (old != null && old.expires() > System.currentTimeMillis()) {
            msg(p, "Ya tienes un reto pendiente. Usa /queue leave.", NamedTextColor.RED);
            return;
        }
        outgoing.put(p.getUniqueId(), new Request(p.getUniqueId(), rival.getUniqueId(), kit, bet, team, System.currentTimeMillis() + 60_000));
        msg(p, "Reto enviado a " + rival.getName() + " (" + kitName(kit) + ").", NamedTextColor.GREEN);
        sendChallenge(p, rival, kit, bet, team);
    }

    private void answer(Player p, String[] args, boolean accept) {
        Player from = args.length < 2 ? null : Bukkit.getPlayerExact(args[1]);
        Request r = from == null ? null : outgoing.get(from.getUniqueId());
        if (r == null || !r.to().equals(p.getUniqueId()) || r.expires() < System.currentTimeMillis()) {
            msg(p, "No hay un reto de ese jugador.", NamedTextColor.RED);
            return;
        }
        if (!accept) {
            outgoing.remove(from.getUniqueId());
            msg(from, p.getName() + " rechazó tu reto.", NamedTextColor.RED);
            msg(p, "Reto rechazado.", NamedTextColor.YELLOW);
            return;
        }
        List<List<Player>> teams = teams(p, from, p, r.team());
        if (teams == null || !teams.get(1).get(0).equals(p)) return;
        matches.start(teams.get(0), teams.get(1), r.kit(), r.bet());
    }

    // ---------- Menus ----------

    private void openMenu(Player p, Player target, double bet, boolean team) {
        Menu m = new Menu(target.getUniqueId(), null);
        m.bet = bet;
        m.team = team;
        m.inventory = Bukkit.createInventory(m, 27, Component.text("Reta a " + target.getName() + (bet > 0 ? " · " + money(bet) : "")));
        int slot = 0;
        for (String kit : kits.names()) m.inventory.setItem(slot++, button(Kits.icon(kit), kit));
        m.inventory.setItem(22, button(Material.LIME_CONCRETE, "Confirmar"));
        p.openInventory(m.inventory);
    }

    static ItemStack button(Material material, String name) {
        ItemStack it = new ItemStack(material);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Component.text(name, NamedTextColor.YELLOW));
        it.setItemMeta(meta);
        return it;
    }

    private void editKit(Player p, String kit) {
        if (duels.containsKey(p.getUniqueId())) return;
        Menu m = new Menu(null, kit);
        m.inventory = Bukkit.createInventory(m, 45, Component.text("Editar " + kit));
        ItemStack[] items = kits.get(kit);
        for (int i = 0; i < Kits.SIZE; i++) m.inventory.setItem(i, items[i]);
        p.openInventory(m.inventory);
        msg(p, "Casillas 37-40: botas, pantalon, peto, casco. 41: mano izquierda. Cierra para guardar.", NamedTextColor.AQUA);
    }

    // ---------- Arenas ----------

    private Arena arena(Player p, String name) {
        if (!name.matches("[a-zA-Z0-9_-]{1,32}")) {
            msg(p, "Nombre no valido (letras, numeros, _ y -).", NamedTextColor.RED);
            return null;
        }
        Arena a = arenas.computeIfAbsent(name.toLowerCase(Locale.ROOT), Arena::new);
        if (a.busy) { msg(p, "Esa arena esta en uso.", NamedTextColor.RED); return null; }
        return a;
    }

    private void setArena(Player p, String[] args) {
        if (args.length < 2) { msg(p, "Uso: /setduelarena <nombre> <kit...|todos>", NamedTextColor.RED); return; }
        Set<String> chosen = new HashSet<>();
        for (int i = 1; i < args.length; i++) {
            String k = args[i].toLowerCase(Locale.ROOT);
            if (k.equals("todos")) chosen.addAll(kits.names());
            else if (kits.exists(k)) chosen.add(k);
            else { msg(p, "Kit desconocido: " + k, NamedTextColor.RED); return; }
        }
        Arena a = arena(p, args[0]);
        if (a == null) return;
        a.kits.clear();
        a.kits.addAll(chosen);
        selections.put(p.getUniqueId(), new Selection(a));
        ItemStack wand = button(Material.STICK, "Varita de arena");
        ItemMeta meta = wand.getItemMeta();
        meta.getPersistentDataContainer().set(wandKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
        wand.setItemMeta(meta);
        p.getInventory().addItem(wand);
        msg(p, "Toca con el palo dos esquinas opuestas (incluye piso y aire).", NamedTextColor.AQUA);
    }

    private void setSpawn(Player p, String[] args, boolean first) {
        if (args.length < 1) { msg(p, "Uso: /setduelspawn <nombre>", NamedTextColor.RED); return; }
        Arena a = arena(p, args[0]);
        if (a == null) return;
        if (a.min != null && !a.contains(p.getLocation())) {
            msg(p, "El spawn debe estar dentro de la arena.", NamedTextColor.RED);
            return;
        }
        if (first) a.spawn1 = p.getLocation();
        else a.spawn2 = p.getLocation();
        saveArena(p, a);
    }

    void saveArena(Player p, Arena a) {
        try {
            a.save(arenaFolder);
            msg(p, "Arena " + a.name + " guardada" + (a.ready() ? " y lista." : ". Falta seleccion o algun spawn."), NamedTextColor.GREEN);
        } catch (IOException e) {
            msg(p, "No se pudo guardar: " + e.getMessage(), NamedTextColor.RED);
        }
    }
}
