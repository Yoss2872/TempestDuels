package me.duelos;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.Locale;
import java.util.UUID;

final class Listeners implements Listener {
    private final Duelos plugin;

    Listeners(Duelos plugin) { this.plugin = plugin; }

    private Duelos.Duel duel(org.bukkit.entity.Entity e) { return plugin.duels.get(e.getUniqueId()); }

    /** Arena con duelo en curso en la que este jugador no deberia estar. */
    private boolean occupied(Player p, Location l) {
        if (p.getGameMode() == GameMode.SPECTATOR) return false;
        Arena a = arenaAt(l);
        return a != null && a.busy;
    }

    private void warnOccupied(Player p) {
        p.sendActionBar(Component.text("Arena ocupada", NamedTextColor.RED));
    }

    private Arena arenaAt(Location l) {
        for (Arena a : plugin.arenas.values()) if (a.contains(l)) return a;
        return null;
    }

    // ---------- Entrar y salir ----------

    @EventHandler
    public void join(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!p.isOnline() || p.isDead()) return;
            PlayerState.restore(plugin.states, p);
            if (duel(p) == null && occupied(p, p.getLocation()))
                p.teleport(plugin.getServer().getWorlds().get(0).getSpawnLocation());
        });
    }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        plugin.outgoing.remove(p.getUniqueId());
        plugin.selections.remove(p.getUniqueId());
        plugin.matches.quit(p);
        plugin.parties.leave(p.getUniqueId());
    }

    @EventHandler
    public void respawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && duel(p) == null) PlayerState.restore(plugin.states, p);
        });
    }

    // ---------- Dano ----------

    @EventHandler(priority = EventPriority.HIGH)
    public void damage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        Duelos.Duel d = duel(p);
        // Incluye flechas, cristales y TNT: el jugador que causo el dano.
        Player attacker = e.getDamageSource().getCausingEntity() instanceof Player a ? a : null;
        if (attacker == null && e instanceof EntityDamageByEntityEvent by) {
            if (by.getDamager() instanceof Player a) attacker = a;
            else if (by.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player a) attacker = a;
        }
        if (d == null) {
            // Alguien en duelo no puede pegarle a quien no pelea.
            if (attacker != null && duel(attacker) != null) e.setCancelled(true);
            return;
        }
        long now = System.currentTimeMillis();
        boolean rival = attacker != null && !attacker.equals(p);
        if (!d.fighting || d.over || d.out.contains(p.getUniqueId()) || now < d.protectedUntil
                || (rival && !rivals(d, attacker, p))) {
            e.setCancelled(true);
            return;
        }
        if (rival) {
            d.lastAttacker = attacker.getUniqueId();
            d.lastHit = now;
            duel(attacker).protectedUntil = 0; // quien ataca pierde la proteccion
        }
        if (d.kit.equals("sumo")) {
            e.setDamage(0);
            return;
        }
        if (d.kit.equals("box")) {
            e.setDamage(0);
            if (rival && e.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                    && p.getNoDamageTicks() <= p.getMaximumNoDamageTicks() / 2) {
                UUID team = d.team(attacker.getUniqueId()).get(0);
                int hits = d.hits.merge(team, 1, Integer::sum);
                attacker.sendActionBar(Component.text("Golpes: " + hits + "/100"));
                if (hits >= 100) plugin.matches.finish(d, team, "100 golpes.");
            }
            return;
        }
        if (e.getFinalDamage() >= p.getHealth()) {
            boolean totem = p.getInventory().getItemInMainHand().getType() == Material.TOTEM_OF_UNDYING
                    || p.getInventory().getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING;
            if (totem && e.getCause() != EntityDamageEvent.DamageCause.VOID
                    && e.getCause() != EntityDamageEvent.DamageCause.KILL) return;
            e.setCancelled(true); // nadie muere de verdad: no cae nada al suelo
            plugin.matches.defeat(p, d, p.getName() + " cayó.");
        }
    }

    /** Si attacker puede hacer dano al jugador de la partida d. */
    private boolean rivals(Duelos.Duel d, Player attacker, Player victim) {
        Duelos.Duel other = duel(attacker);
        if (other == null || other.over || other.out.contains(attacker.getUniqueId())) return false;
        if (d.ffa) return other.ffa && other.arena == d.arena;
        return other == d && d.team(attacker.getUniqueId()) != d.team(victim.getUniqueId());
    }

    @EventHandler
    public void death(PlayerDeathEvent e) {
        Duelos.Duel d = duel(e.getEntity());
        if (d == null) return;
        e.setKeepInventory(true);
        e.getDrops().clear();
        e.setKeepLevel(true);
        e.setDroppedExp(0);
        plugin.matches.defeat(e.getEntity(), d, e.getEntity().getName() + " cayó.");
    }

    @EventHandler
    public void regen(EntityRegainHealthEvent e) {
        Duelos.Duel d = duel(e.getEntity());
        if (d != null && d.kit.equals("uhc") && (e.getRegainReason() == EntityRegainHealthEvent.RegainReason.SATIATED
                || e.getRegainReason() == EntityRegainHealthEvent.RegainReason.REGEN)) e.setCancelled(true);
    }

    @EventHandler
    public void hunger(FoodLevelChangeEvent e) {
        Duelos.Duel d = duel(e.getEntity());
        if (d != null && (d.kit.equals("sumo") || d.kit.equals("box") || !d.fighting)) e.setCancelled(true);
    }

    // ---------- Movimiento ----------

    @EventHandler
    public void move(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Duelos.Duel d = duel(p);
        Location to = e.getTo();
        if (d == null) {
            if (occupied(p, to) && !occupied(p, e.getFrom())) {
                e.setTo(e.getFrom());
                warnOccupied(p);
            }
            return;
        }
        if (d.over || d.out.contains(p.getUniqueId())) return;
        Location spawn = d.teamB.contains(p.getUniqueId()) ? d.arena.spawn2 : d.arena.spawn1;
        if (!d.fighting) {
            if (e.getFrom().getX() != to.getX() || e.getFrom().getZ() != to.getZ()) {
                Location stay = e.getFrom().clone();
                stay.setYaw(to.getYaw());
                stay.setPitch(to.getPitch());
                e.setTo(stay);
            }
        } else if (d.kit.equals("sumo") && p.isInWater()) {
            plugin.matches.defeat(p, d, p.getName() + " cayó al agua.");
        } else if (!d.arena.contains(to)) {
            // Salir por abajo cuenta como derrota; por los lados o arriba, regresas al spawn.
            if (to.getBlockY() < d.arena.min[1]) plugin.matches.defeat(p, d, p.getName() + " cayó fuera.");
            else e.setTo(spawn);
        }
    }

    @EventHandler
    public void teleport(PlayerTeleportEvent e) {
        Duelos.Duel d = duel(e.getPlayer());
        if (d != null) {
            if (!d.over && !d.arena.contains(e.getTo())) e.setCancelled(true);
        } else if (occupied(e.getPlayer(), e.getTo())) {
            e.setCancelled(true);
            warnOccupied(e.getPlayer());
        }
    }

    @EventHandler
    public void commands(PlayerCommandPreprocessEvent e) {
        if (duel(e.getPlayer()) == null) return;
        String first = e.getMessage().split(" ")[0].toLowerCase(Locale.ROOT);
        if (!first.equals("/duel")) {
            e.setCancelled(true);
            Duelos.msg(e.getPlayer(), "No puedes usar comandos en un duelo.", NamedTextColor.RED);
        }
    }

    // ---------- Objetos y bloques ----------

    @EventHandler
    public void drop(PlayerDropItemEvent e) {
        if (duel(e.getPlayer()) != null) e.setCancelled(true);
    }

    @EventHandler
    public void pickup(EntityPickupItemEvent e) {
        if (duel(e.getEntity()) == null && arenaAt(e.getItem().getLocation()) != null) e.setCancelled(true);
    }

    @EventHandler
    public void open(InventoryOpenEvent e) {
        // Sin cofres ni ender chest: el kit no puede salir del duelo.
        if (duel(e.getPlayer()) != null) e.setCancelled(true);
    }

    @EventHandler
    public void interactEntity(PlayerInteractEntityEvent e) {
        if (duel(e.getPlayer()) != null) e.setCancelled(true);
    }

    @EventHandler
    public void armorStand(PlayerArmorStandManipulateEvent e) {
        if (duel(e.getPlayer()) != null) e.setCancelled(true);
    }

    private boolean mayBuild(Player p, Block b) {
        Duelos.Duel d = duel(p);
        if (d != null) return d.fighting && !d.over && d.arena.contains(b.getLocation());
        return p.hasPermission("duelos.admin") || arenaAt(b.getLocation()) == null;
    }

    @EventHandler
    public void place(BlockPlaceEvent e) {
        if (!mayBuild(e.getPlayer(), e.getBlock())) e.setCancelled(true);
    }

    @EventHandler
    public void broke(BlockBreakEvent e) {
        if (!mayBuild(e.getPlayer(), e.getBlock())) e.setCancelled(true);
        else if (duel(e.getPlayer()) != null) e.setDropItems(false);
    }

    @EventHandler
    public void bucketEmpty(PlayerBucketEmptyEvent e) {
        if (!mayBuild(e.getPlayer(), e.getBlock())) e.setCancelled(true);
    }

    @EventHandler
    public void bucketFill(PlayerBucketFillEvent e) {
        if (!mayBuild(e.getPlayer(), e.getBlock())) e.setCancelled(true);
    }

    @EventHandler
    public void flow(BlockFromToEvent e) {
        Arena a = arenaAt(e.getBlock().getLocation());
        if (a != null && !a.contains(e.getToBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void explode(EntityExplodeEvent e) {
        Arena a = arenaAt(e.getLocation());
        if (a == null) return;
        e.blockList().removeIf(b -> !a.contains(b.getLocation()));
        e.setYield(0);
    }

    // ---------- Soup, varita y menus ----------

    @EventHandler
    public void interact(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        ItemStack it = e.getItem();
        if (it == null) return;
        Duelos.Selection s = plugin.selections.get(p.getUniqueId());
        if (s != null && e.getClickedBlock() != null && e.getHand() == EquipmentSlot.HAND && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(plugin.wandKey)) {
            e.setCancelled(true);
            Location l = e.getClickedBlock().getLocation();
            if (s.first == null) {
                s.first = l;
                Duelos.msg(p, "Esquina 1 lista. Toca la esquina opuesta.", NamedTextColor.AQUA);
            } else if (!s.first.getWorld().equals(l.getWorld()) || !s.arena.select(s.first, l)) {
                s.first = null;
                Duelos.msg(p, "Seleccion muy grande o en otro mundo. Empieza de nuevo.", NamedTextColor.RED);
            } else {
                plugin.selections.remove(p.getUniqueId());
                it.setAmount(0);
                plugin.saveArena(p, s.arena);
            }
            return;
        }
        Duelos.Duel d = duel(p);
        if (d != null && d.kit.equals("soup") && it.getType() == Material.MUSHROOM_STEW && e.getAction().isRightClick()) {
            e.setCancelled(true);
            double max = p.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue();
            if (p.getHealth() >= max) return;
            p.setHealth(Math.min(max, p.getHealth() + 7));
            it.setType(Material.BOWL);
        }
    }

    @EventHandler
    public void click(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof Duelos.Menu m)) return;
        Player p = (Player) e.getWhoClicked();
        if (m.editing != null) {
            // Las casillas 41-44 del editor no se usan.
            if (e.getRawSlot() >= Kits.SIZE && e.getRawSlot() < 45) e.setCancelled(true);
            return;
        }
        e.setCancelled(true);
        int slot = e.getRawSlot();
        String[] names = plugin.kits.names().toArray(new String[0]);
        if (slot >= 0 && slot < names.length) {
            m.chosen = names[slot];
            m.inventory.setItem(22, Duelos.button(Material.LIME_CONCRETE, "Confirmar: " + m.chosen));
        } else if (slot == 22 && m.chosen != null) {
            Player t = plugin.getServer().getPlayer(m.target);
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                p.closeInventory();
                if (t != null) plugin.sendRequest(p, t, m.chosen, m.bet, m.team);
            });
        }
    }

    @EventHandler
    public void drag(InventoryDragEvent e) {
        if (e.getInventory().getHolder(false) instanceof Duelos.Menu m && m.editing == null) e.setCancelled(true);
    }

    @EventHandler
    public void close(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder(false) instanceof Duelos.Menu m) || m.editing == null) return;
        ItemStack[] items = new ItemStack[Kits.SIZE];
        for (int i = 0; i < Kits.SIZE; i++) {
            ItemStack it = m.inventory.getItem(i);
            items[i] = it == null ? null : it.clone();
        }
        plugin.kits.set(m.editing, items);
        Duelos.msg(e.getPlayer(), "Kit " + m.editing + " guardado.", NamedTextColor.GREEN);
    }
}
