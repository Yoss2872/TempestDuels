package me.duelos;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.*;

/** Parties de dos jugadores para el 2v2. */
final class Equipos {
    private final Map<UUID, UUID> parties = new HashMap<>(); // lider -> compañero
    private final Map<UUID, UUID> invites = new HashMap<>(); // invitado -> lider

    UUID leaderOf(UUID u) {
        if (parties.containsKey(u)) return u;
        return parties.entrySet().stream().filter(e -> e.getValue().equals(u)).map(Map.Entry::getKey).findFirst().orElse(null);
    }

    /** Los dos jugadores de la party (lider primero), o null si no tiene. */
    List<Player> team(UUID u) {
        UUID leader = leaderOf(u);
        if (leader == null) return null;
        Player a = Bukkit.getPlayer(leader), b = Bukkit.getPlayer(parties.get(leader));
        return a == null || b == null ? null : List.of(a, b);
    }

    void command(Player p, String[] args) {
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        Player other = args.length > 2 ? Bukkit.getPlayerExact(args[2]) : null;
        if (action.equals("leave")) {
            if (!leave(p.getUniqueId())) Duelos.msg(p, "No estás en una party.", NamedTextColor.RED);
            return;
        }
        if (!(action.equals("invite") || action.equals("accept")) || other == null || other.equals(p)) {
            Duelos.msg(p, "/duel party invite|accept <jugador>  |  /duel party leave", NamedTextColor.YELLOW);
            return;
        }
        if (leaderOf(p.getUniqueId()) != null || leaderOf(other.getUniqueId()) != null) {
            Duelos.msg(p, "Uno de los dos ya está en una party.", NamedTextColor.RED);
        } else if (action.equals("invite")) {
            invites.put(other.getUniqueId(), p.getUniqueId());
            String accept = "/duel party accept " + p.getName();
            Duelos.msg(p, "Invitaste a " + other.getName() + ".", NamedTextColor.GREEN);
            other.sendMessage(Duelos.prefix().append(Component.text(p.getName() + " te invita a su party. ", NamedTextColor.WHITE))
                    .append(Component.text("[ACEPTAR]", NamedTextColor.GREEN, TextDecoration.BOLD).clickEvent(ClickEvent.runCommand(accept))));
            other.sendMessage(Component.text("   Bedrock: " + accept, NamedTextColor.GRAY));
        } else if (other.getUniqueId().equals(invites.get(p.getUniqueId()))) {
            invites.remove(p.getUniqueId());
            parties.put(other.getUniqueId(), p.getUniqueId());
            Duelos.msg(p, "Ahora estás en la party de " + other.getName() + ".", NamedTextColor.GREEN);
            Duelos.msg(other, p.getName() + " entró a tu party. Usa /duel 2v2 <líder rival>.", NamedTextColor.GREEN);
        } else Duelos.msg(p, "Ese jugador no te ha invitado.", NamedTextColor.RED);
    }

    boolean leave(UUID u) {
        invites.remove(u);
        invites.values().removeIf(u::equals);
        UUID leader = leaderOf(u);
        if (leader == null) return false;
        UUID partner = parties.remove(leader);
        for (UUID id : List.of(leader, partner)) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) Duelos.msg(p, "La party se deshizo.", NamedTextColor.YELLOW);
        }
        return true;
    }
}
