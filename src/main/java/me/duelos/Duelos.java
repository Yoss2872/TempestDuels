package me.duelos;

import net.kyori.adventure.text.Component;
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
    record Request(UUID from, UUID to, String kit, long expires) { }

    static final class Duel {
        final UUID a, b;
        final String kit;
        final Arena arena;
        final Map<UUID, Integer> hits = new HashMap<>();
        boolean fighting, over;
        int seconds = 5;

        Duel(UUID a, UUID b, String kit, Arena arena) {
            this.a = a;
            this.b = b;
            this.kit = kit;
            this.arena = arena;
        }

        UUID other(UUID u) { return u.equals(a) ? b : a; }
    }

    /** Menu de kits (para retar) o editor de un kit. */
    static final class Menu implements InventoryHolder {
        final UUID target;
        final String editing;
        String chosen;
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
        // Por si el servidor se cayo a mitad de un duelo. Espera a que carguen los mundos.
        getServer().getScheduler().runTask(this, () -> arenas.values().forEach(Arena::reset));
    }

    @Override
    public void onDisable() {
        for (Duel d : new HashSet<>(duels.values())) {
            d.over = true;
            restore(d.a);
            restore(d.b);
            d.arena.reset();
        }
        duels.clear();
    }

    private void restore(UUID u) {
        Player p = Bukkit.getPlayer(u);
        if (p != null) PlayerState.restore(states, p);
    }

    static void msg(CommandSender s, String text, NamedTextColor color) {
        s.sendMessage(Component.text("[Duelos] " + text, color));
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
            case "send" -> {
                if (args.length < 2) { help(p); return; }
                Player t = Bukkit.getPlayerExact(args[1]);
                if (t == null || t.equals(p)) { msg(p, "Jugador no valido.", NamedTextColor.RED); return; }
                if (args.length >= 3) sendRequest(p, t, args[2].toLowerCase(Locale.ROOT));
                else openMenu(p, t);
            }
            case "accept" -> answer(p, args, true);
            case "deny" -> answer(p, args, false);
            case "cancel" -> {
                Duel d = duels.get(p.getUniqueId());
                if (d == null || d.fighting) msg(p, "No tienes un duelo por empezar.", NamedTextColor.RED);
                else end(d, null, p.getName() + " cancelo el duelo.");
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

    private void help(Player p) {
        msg(p, "/duel send <jugador> [kit]", NamedTextColor.YELLOW);
        msg(p, "/duel accept <jugador>  |  /duel deny <jugador>", NamedTextColor.YELLOW);
        msg(p, "/duel cancel (durante la cuenta atras)  |  /queue leave", NamedTextColor.YELLOW);
        msg(p, "Kits: " + String.join(", ", kits.names()), NamedTextColor.GRAY);
        if (p.hasPermission("duelos.admin")) {
            msg(p, "/setduelarena <nombre> <kit...|todos>", NamedTextColor.AQUA);
            msg(p, "/setduelspawn <nombre>  |  /setduelspawn2 <nombre>", NamedTextColor.AQUA);
            msg(p, "/duel kit edit <kit>", NamedTextColor.AQUA);
        }
    }

    private void cancelRequest(Player p) {
        Request r = outgoing.remove(p.getUniqueId());
        msg(p, r == null ? "No tienes retos pendientes." : "Reto cancelado.", NamedTextColor.YELLOW);
    }

    void sendRequest(Player p, Player t, String kit) {
        if (!kits.exists(kit)) { msg(p, "Ese kit no existe.", NamedTextColor.RED); return; }
        if (duels.containsKey(p.getUniqueId()) || duels.containsKey(t.getUniqueId())) {
            msg(p, "Uno de los dos ya esta en un duelo.", NamedTextColor.RED);
            return;
        }
        Request old = outgoing.get(p.getUniqueId());
        if (old != null && old.expires() > System.currentTimeMillis()) {
            msg(p, "Ya tienes un reto pendiente. Usa /queue leave.", NamedTextColor.RED);
            return;
        }
        outgoing.put(p.getUniqueId(), new Request(p.getUniqueId(), t.getUniqueId(), kit, System.currentTimeMillis() + 60_000));
        msg(p, "Reto enviado a " + t.getName() + " (" + kit + ").", NamedTextColor.GREEN);
        msg(t, p.getName() + " te reta con el kit " + kit + ". /duel accept " + p.getName()
                + " o /duel deny " + p.getName() + " (60 s)", NamedTextColor.GOLD);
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
            msg(from, p.getName() + " rechazo tu reto.", NamedTextColor.RED);
            msg(p, "Reto rechazado.", NamedTextColor.YELLOW);
            return;
        }
        if (duels.containsKey(p.getUniqueId()) || duels.containsKey(from.getUniqueId()) || p.isDead() || from.isDead()) {
            msg(p, "Ahora no se puede empezar.", NamedTextColor.RED);
            return;
        }
        Arena arena = arenas.values().stream()
                .filter(a -> a.ready() && !a.busy && a.world() != null && a.kits.contains(r.kit()))
                .findFirst().orElse(null);
        if (arena == null) { msg(p, "No hay arena libre para ese kit.", NamedTextColor.RED); return; }
        outgoing.remove(from.getUniqueId());
        outgoing.remove(p.getUniqueId());
        start(from, p, r.kit(), arena);
    }

    // ---------- Duelo ----------

    private void start(Player a, Player b, String kit, Arena arena) {
        for (Player p : List.of(a, b)) {
            p.closeInventory(); // devuelve lo que tenga en el cursor antes de guardar
            p.leaveVehicle();
        }
        try {
            PlayerState.save(states, a);
            PlayerState.save(states, b);
        } catch (IOException e) {
            PlayerState.file(states, a).delete();
            PlayerState.file(states, b).delete();
            getLogger().severe("No pude guardar inventarios: " + e);
            msg(a, "Error al guardar tu inventario; duelo cancelado.", NamedTextColor.RED);
            msg(b, "Error al guardar tu inventario; duelo cancelado.", NamedTextColor.RED);
            return;
        }
        Duel d = new Duel(a.getUniqueId(), b.getUniqueId(), kit, arena);
        arena.busy = true;
        prepare(a, kit, arena.spawn1);
        prepare(b, kit, arena.spawn2);
        duels.put(d.a, d);
        duels.put(d.b, d);
        countdown(d);
    }

    private void prepare(Player p, String kit, Location spawn) {
        p.teleport(spawn);
        p.setGameMode(GameMode.SURVIVAL);
        p.setFlying(false);
        p.setAllowFlight(false);
        PlayerState.clearEffects(p);
        p.getInventory().setContents(kits.get(kit));
        p.setHealth(p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue());
        p.setFoodLevel(20);
        p.setSaturation(10);
        p.setFireTicks(0);
        p.setFallDistance(0);
    }

    private void countdown(Duel d) {
        if (d.over) return;
        Player a = Bukkit.getPlayer(d.a), b = Bukkit.getPlayer(d.b);
        if (a == null || b == null) return;
        if (d.seconds == 0) {
            d.fighting = true;
            msg(a, "Pelea!", NamedTextColor.GREEN);
            msg(b, "Pelea!", NamedTextColor.GREEN);
            return;
        }
        msg(a, "Empieza en " + d.seconds + "... (/duel cancel)", NamedTextColor.YELLOW);
        msg(b, "Empieza en " + d.seconds + "... (/duel cancel)", NamedTextColor.YELLOW);
        d.seconds--;
        getServer().getScheduler().runTaskLater(this, () -> countdown(d), 20);
    }

    /** Termina el duelo un tick despues, para no teletransportar en medio de un evento. */
    void finish(Duel d, UUID winner, String reason) {
        if (d.over) return;
        d.over = true;
        getServer().getScheduler().runTask(this, () -> close(d, winner, reason));
    }

    void end(Duel d, UUID winner, String reason) {
        if (d.over) return;
        d.over = true;
        close(d, winner, reason);
    }

    private void close(Duel d, UUID winner, String reason) {
        if (duels.get(d.a) != d) return;
        duels.remove(d.a);
        duels.remove(d.b);
        for (UUID u : List.of(d.a, d.b)) {
            Player p = Bukkit.getPlayer(u);
            if (p == null) continue;
            if (!p.isDead()) PlayerState.restore(states, p);
            String result = winner == null ? "" : winner.equals(u) ? " Ganaste!" : " Perdiste.";
            msg(p, reason + result, NamedTextColor.GOLD);
        }
        d.arena.reset();
        d.arena.busy = false;
    }

    // ---------- Menus ----------

    private void openMenu(Player p, Player target) {
        Menu m = new Menu(target.getUniqueId(), null);
        m.inventory = Bukkit.createInventory(m, 27, Component.text("Reta a " + target.getName()));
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
