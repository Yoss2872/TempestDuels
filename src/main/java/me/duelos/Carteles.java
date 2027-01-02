package me.duelos;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;

import java.util.*;

/** Carteles [duelo] + kit: el primero espera, el segundo empieza el duelo. */
final class Carteles implements Listener {
    private final Duelos plugin;
    private final NamespacedKey key;
    private final Map<String, UUID> waiting = new HashMap<>();

    Carteles(Duelos plugin) {
        this.plugin = plugin;
        key = new NamespacedKey(plugin, "kit");
    }

    boolean leave(UUID u) { return waiting.values().removeIf(u::equals); }

    @EventHandler
    public void create(SignChangeEvent e) {
        var plain = PlainTextComponentSerializer.plainText();
        Component first = e.line(0), second = e.line(1);
        if (first == null) return;
        String header = plain.serialize(first).trim().toLowerCase(Locale.ROOT);
        boolean ffa = header.equals("[ffa]");
        if (!ffa && !header.equals("[duelo]")) return;
        Player p = e.getPlayer();
        String kit = second == null ? "" : plain.serialize(second).trim().toLowerCase(Locale.ROOT);
        if (!p.hasPermission("duelos.admin") || !plugin.kits.exists(kit)) {
            Duelos.msg(p, "Escribe [duelo] o [ffa] y debajo el nombre del kit (solo OP).", NamedTextColor.RED);
            return;
        }
        e.line(0, Component.text(ffa ? "[FFA]" : "[Duelo]", NamedTextColor.GOLD));
        e.line(1, Component.text(Duelos.kitName(kit), NamedTextColor.DARK_BLUE));
        e.line(2, Component.text("Clic para jugar"));
        e.line(3, Component.empty());
        var block = e.getBlock();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!(block.getState() instanceof Sign sign)) return;
            sign.getPersistentDataContainer().set(key, PersistentDataType.STRING, ffa ? "ffa:" + kit : kit);
            sign.setWaxed(true);
            sign.update();
        });
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void click(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null
                || !(e.getClickedBlock().getState() instanceof Sign sign)) return;
        String kit = sign.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        if (kit == null) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (plugin.duels.containsKey(p.getUniqueId())) return;
        if (kit.startsWith("ffa:")) {
            plugin.matches.joinFfa(p, kit.substring(4));
            return;
        }
        Player other = waiting.containsKey(kit) ? plugin.getServer().getPlayer(waiting.get(kit)) : null;
        if (other == null) {
            leave(p.getUniqueId());
            waiting.put(kit, p.getUniqueId());
            Duelos.msg(p, "Esperando rival en " + Duelos.kitName(kit) + ". /queue leave para salir.", NamedTextColor.YELLOW);
            plugin.getServer().broadcast(Duelos.prefix().append(Component.text(p.getName() + " busca rival en "
                    + Duelos.kitName(kit) + ". ¡Toca el cartel en /warp duelos!", NamedTextColor.WHITE)));
        } else if (other.equals(p)) {
            Duelos.msg(p, "Ya estás esperando. /queue leave para salir.", NamedTextColor.GRAY);
        } else if (!plugin.matches.start(List.of(other), List.of(p), kit, 0)) {
            Duelos.msg(other, "No se pudo empezar, sigues en espera.", NamedTextColor.GRAY);
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) { leave(e.getPlayer().getUniqueId()); }
}
