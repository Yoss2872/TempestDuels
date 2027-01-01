package me.duelos;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

/** Dinero de Vault y apuestas retenidas (se guardan en disco por si se cae el servidor). */
final class Economia {
    private final Duelos plugin;
    private final File file;
    private final YamlConfiguration data;

    Economia(Duelos plugin) {
        this.plugin = plugin;
        file = new File(plugin.getDataFolder(), "apuestas.yml");
        data = YamlConfiguration.loadConfiguration(file);
    }

    Economy get() {
        if (plugin.getServer().getPluginManager().getPlugin("Vault") == null) return null;
        var provider = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        return provider == null ? null : provider.getProvider();
    }

    boolean has(OfflinePlayer p, double amount) {
        Economy e = get();
        return e != null && e.has(p, amount);
    }

    /** Cobra a los dos y deja el dinero retenido. Devuelve el id, o null si no se pudo. */
    String hold(OfflinePlayer a, OfflinePlayer b, double amount) {
        Economy e = get();
        if (e == null || !e.has(a, amount) || !e.has(b, amount)) return null;
        if (!e.withdrawPlayer(a, amount).transactionSuccess()) return null;
        if (!e.withdrawPlayer(b, amount).transactionSuccess()) {
            pay(a, amount);
            return null;
        }
        String id = UUID.randomUUID().toString();
        data.set(id + ".a", a.getUniqueId().toString());
        data.set(id + ".b", b.getUniqueId().toString());
        data.set(id + ".amount", amount);
        if (!save()) {
            data.set(id, null);
            pay(a, amount);
            pay(b, amount);
            return null;
        }
        return id;
    }

    /** Entrega el bote al ganador, o devuelve a cada uno lo suyo si winner es null. */
    void release(String id, UUID winner) {
        if (id == null) return;
        ConfigurationSection s = data.getConfigurationSection(id);
        if (s == null || get() == null) return; // sin economia: se queda guardado para despues
        UUID a = UUID.fromString(s.getString("a")), b = UUID.fromString(s.getString("b"));
        double amount = s.getDouble("amount");
        data.set(id, null);
        if (!save()) plugin.getLogger().severe("Revisa apuestas.yml: no se pudo guardar");
        if (winner != null) pay(Bukkit.getOfflinePlayer(winner), amount * 2);
        else {
            pay(Bukkit.getOfflinePlayer(a), amount);
            pay(Bukkit.getOfflinePlayer(b), amount);
        }
    }

    /** Al encender: devuelve las apuestas de duelos que no terminaron. */
    void refundPending() {
        for (String id : data.getKeys(false).toArray(new String[0])) release(id, null);
    }

    boolean pay(OfflinePlayer p, double amount) {
        Economy e = get();
        boolean ok = e != null && e.depositPlayer(p, amount).transactionSuccess();
        if (!ok) plugin.getLogger().severe("No se pudo pagar " + amount + " a " + p.getUniqueId());
        return ok;
    }

    private boolean save() {
        try {
            data.save(file);
            return true;
        } catch (IOException e) {
            plugin.getLogger().severe("apuestas.yml: " + e);
            return false;
        }
    }
}
