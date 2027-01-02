package me.duelos;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;

public final class Duelos extends JavaPlugin {
    record Request(UUID from, UUID to, String kit, double bet, long expires) { }

    static final class Duel {
        final UUID a, b;
        final String kit;
        final Arena arena;
        final Map<UUID, Integer> hits = new HashMap<>();
        boolean fighting, over;
        int seconds = 5;
        double bet;
        String betId;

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
        double bet;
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
        getServer().getPluginManager().registerEvents(signs, this);
        getServer().getScheduler().runTask(this, economy::refundPending);
        getServer().getScheduler().runTaskTimer(this, ranking::refresh, 40, 100);
        // Por si el servidor se cayo a mitad de un duelo. Espera a que carguen los mundos.
        getServer().getScheduler().runTask(this, () -> arenas.values().forEach(Arena::reset));
    }

    @Override
    public void onDisable() {
        for (Duel d : new HashSet<>(duels.values())) {
            d.over = true;
            restore(d.a);
            restore(d.b);
            economy.release(d.betId, null);
            d.arena.reset();
        }
        duels.clear();
        if (ranking != null) ranking.shutdown();
    }

    private void restore(UUID u) {
        Player p = Bukkit.getPlayer(u);
        if (p != null) PlayerState.restore(states, p);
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

    private void sendChallenge(Player from, Player to, String kit, double bet) {
        String accept = "/duel accept " + from.getName(), deny = "/duel deny " + from.getName();
        to.sendMessage(prefix()
                .append(Component.text(from.getName(), NamedTextColor.AQUA))
                .append(Component.text(" te ha mandado un duelo con el kit ", NamedTextColor.WHITE))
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
            case "send" -> {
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
                if (kit != null) sendRequest(p, t, kit, bet);
                else openMenu(p, t, bet);
            }
            case "accept" -> answer(p, args, true);
            case "deny" -> answer(p, args, false);
            case "cancel" -> {
                Duel d = duels.get(p.getUniqueId());
                if (d == null || d.fighting) msg(p, "No tienes un duelo por empezar.", NamedTextColor.RED);
                else end(d, null, p.getName() + " canceló el duelo.");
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

    private void help(Player p) {
        msg(p, "/duel send <jugador> [kit] [apuesta]", NamedTextColor.YELLOW);
        msg(p, "/duel accept <jugador>  |  /duel deny <jugador>", NamedTextColor.YELLOW);
        msg(p, "/duel cancel (durante la cuenta atrás)  |  /queue leave", NamedTextColor.YELLOW);
        msg(p, "Kits: " + String.join(", ", kits.names()), NamedTextColor.GRAY);
        if (p.hasPermission("duelos.admin")) {
            msg(p, "/setduelarena <nombre> <kit...|todos>", NamedTextColor.AQUA);
            msg(p, "/setduelspawn <nombre>  |  /setduelspawn2 <nombre>", NamedTextColor.AQUA);
            msg(p, "/duel kit edit <kit>", NamedTextColor.AQUA);
            msg(p, "/duelscoreboard set|remove [general|kit]", NamedTextColor.AQUA);
            msg(p, "Cartel: línea 1 [duelo], línea 2 el kit", NamedTextColor.AQUA);
        }
    }

    private void cancelRequest(Player p) {
        boolean queued = signs.leave(p.getUniqueId());
        Request r = outgoing.remove(p.getUniqueId());
        msg(p, r == null && !queued ? "No tienes retos pendientes." : "Reto cancelado.", NamedTextColor.YELLOW);
    }

    void sendRequest(Player p, Player t, String kit, double bet) {
        if (!kits.exists(kit)) { msg(p, "Ese kit no existe.", NamedTextColor.RED); return; }
        if (duels.containsKey(p.getUniqueId()) || duels.containsKey(t.getUniqueId())) {
            msg(p, "Uno de los dos ya está en un duelo.", NamedTextColor.RED);
            return;
        }
        if (freeArena(kit, p, t) == null) {
            msg(p, noArena(kit), NamedTextColor.RED);
            return;
        }
        if (bet > 0 && !economy.has(p, bet)) {
            msg(p, "No tienes " + money(bet) + " para apostar.", NamedTextColor.RED);
            return;
        }
        Request old = outgoing.get(p.getUniqueId());
        if (old != null && old.expires() > System.currentTimeMillis()) {
            msg(p, "Ya tienes un reto pendiente. Usa /queue leave.", NamedTextColor.RED);
            return;
        }
        outgoing.put(p.getUniqueId(), new Request(p.getUniqueId(), t.getUniqueId(), kit, bet, System.currentTimeMillis() + 60_000));
        msg(p, "Reto enviado a " + t.getName() + " (" + kitName(kit) + ").", NamedTextColor.GREEN);
        sendChallenge(p, t, kit, bet);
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
        if (duels.containsKey(p.getUniqueId()) || duels.containsKey(from.getUniqueId()) || p.isDead() || from.isDead()) {
            msg(p, "Ahora no se puede empezar.", NamedTextColor.RED);
            return;
        }
        startDuel(from, p, r.kit(), r.bet());
    }

    /** Busca arena, retiene la apuesta y empieza. */
    boolean startDuel(Player a, Player b, String kit, double bet) {
        if (duels.containsKey(a.getUniqueId()) || duels.containsKey(b.getUniqueId()) || a.isDead() || b.isDead()) {
            msg(b, "Ahora no se puede empezar.", NamedTextColor.RED);
            return false;
        }
        Arena arena = freeArena(kit, a, b);
        if (arena == null) { msg(b, noArena(kit), NamedTextColor.RED); return false; }
        String betId = null;
        if (bet > 0) {
            betId = economy.hold(a, b, bet);
            if (betId == null) {
                msg(a, "Alguno no tiene " + money(bet) + " para la apuesta.", NamedTextColor.RED);
                msg(b, "Alguno no tiene " + money(bet) + " para la apuesta.", NamedTextColor.RED);
                return false;
            }
        }
        if (!start(a, b, kit, arena)) {
            economy.release(betId, null);
            return false;
        }
        Duel d = duels.get(a.getUniqueId());
        d.bet = bet;
        d.betId = betId;
        for (Player p : List.of(a, b)) {
            outgoing.remove(p.getUniqueId());
            signs.leave(p.getUniqueId());
        }
        return true;
    }

    /** Una arena lista, sin duelo y sin otros jugadores dentro. */
    private Arena freeArena(String kit, Player a, Player b) {
        return arenas.values().stream()
                .filter(x -> x.ready() && !x.busy && x.world() != null && x.kits.contains(kit))
                .filter(x -> x.world().getPlayers().stream().noneMatch(o -> !o.equals(a) && !o.equals(b)
                        && o.getGameMode() != GameMode.SPECTATOR && x.contains(o.getLocation())))
                .findFirst().orElse(null);
    }

    private String noArena(String kit) {
        boolean any = arenas.values().stream().anyMatch(x -> x.ready() && x.kits.contains(kit));
        return any ? "Arena ocupada, intenta en un momento." : "No hay arenas disponibles para ese kit.";
    }

    // ---------- Duelo ----------

    private boolean start(Player a, Player b, String kit, Arena arena) {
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
            return false;
        }
        Duel d = new Duel(a.getUniqueId(), b.getUniqueId(), kit, arena);
        arena.busy = true;
        duels.put(d.a, d);
        duels.put(d.b, d);
        prepare(a, kit, arena.spawn1);
        prepare(b, kit, arena.spawn2);
        countdown(d);
        return true;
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
            title(a, "¡Pelea!", "", NamedTextColor.GREEN);
            title(b, "¡Pelea!", "", NamedTextColor.GREEN);
            return;
        }
        title(a, String.valueOf(d.seconds), "/duel cancel para salir", NamedTextColor.YELLOW);
        title(b, String.valueOf(d.seconds), "/duel cancel para salir", NamedTextColor.YELLOW);
        d.seconds--;
        getServer().getScheduler().runTaskLater(this, () -> countdown(d), 20);
    }

    private void title(Player p, String big, String small, NamedTextColor color) {
        p.showTitle(Title.title(Component.text(big, color, TextDecoration.BOLD), Component.text(small, NamedTextColor.GRAY),
                Title.Times.times(Duration.ZERO, Duration.ofMillis(1100), Duration.ofMillis(200))));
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
        d.arena.busy = false;
        Player won = winner == null ? null : Bukkit.getPlayer(winner);
        Player lost = winner == null ? null : Bukkit.getPlayer(d.other(winner));
        // La vida se lee antes de devolverle sus cosas.
        double hearts = won == null ? 0 : (won.getHealth() + won.getAbsorptionAmount()) / 2;
        for (UUID u : List.of(d.a, d.b)) {
            Player p = Bukkit.getPlayer(u);
            if (p == null) continue;
            if (!p.isDead()) PlayerState.restore(states, p);
            if (winner == null) msg(p, reason, NamedTextColor.YELLOW);
        }
        if (won != null && lost != null) {
            Bukkit.broadcast(prefix()
                    .append(Component.text(won.getName(), NamedTextColor.GREEN))
                    .append(Component.text(" derrotó a ", NamedTextColor.WHITE))
                    .append(Component.text(lost.getName(), NamedTextColor.RED))
                    .append(Component.text(" en ", NamedTextColor.WHITE))
                    .append(Component.text(kitName(d.kit), NamedTextColor.YELLOW))
                    .append(Component.text(" con " + String.format(Locale.US, "%.1f", hearts) + " ❤", NamedTextColor.RED)));
            int delta = ranking.record(won, lost, d.kit);
            msg(won, "+" + delta + " puntos en " + kitName(d.kit) + ".", NamedTextColor.AQUA);
            msg(lost, "-" + delta + " puntos en " + kitName(d.kit) + ".", NamedTextColor.GRAY);
            reward(won, lost);
        }
        economy.release(d.betId, winner);
        if (d.bet > 0 && won != null) msg(won, "Te llevas el bote de " + money(d.bet * 2) + ".", NamedTextColor.GREEN);
        d.arena.reset();
    }

    private void reward(Player p, Player loser) {
        double amount = getConfig().getDouble("premio", 100);
        if (amount <= 0 || economy.get() == null) return;
        // Se cuenta por pareja, gane quien gane, y se guarda para que sobreviva a reinicios.
        File file = new File(getDataFolder(), "premios.yml");
        YamlConfiguration data = YamlConfiguration.loadConfiguration(file);
        String today = LocalDate.now().toString();
        if (!today.equals(data.getString("fecha"))) {
            data = new YamlConfiguration();
            data.set("fecha", today);
        }
        String a = p.getUniqueId().toString(), b = loser.getUniqueId().toString();
        String pair = "parejas." + (a.compareTo(b) < 0 ? a + "_" + b : b + "_" + a);
        int used = data.getInt(pair);
        int max = getConfig().getInt("premios-por-dia-misma-persona", 3);
        if (used >= max) {
            msg(p, "Sin premio: ya se dieron " + max + " hoy entre ustedes dos.", NamedTextColor.GRAY);
            return;
        }
        data.set(pair, used + 1);
        try {
            data.save(file);
        } catch (IOException e) {
            getLogger().warning("No pude guardar premios.yml, no se paga el premio: " + e);
            return;
        }
        if (economy.pay(p, amount))
            msg(p, "Ganaste " + money(amount) + " por tu victoria.", NamedTextColor.GREEN);
    }

    // ---------- Menus ----------

    private void openMenu(Player p, Player target, double bet) {
        Menu m = new Menu(target.getUniqueId(), null);
        m.bet = bet;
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
