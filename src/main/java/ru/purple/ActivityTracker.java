package ru.purple;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.json.JSONObject;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Трекает активность каждого игрока и определяет статус:
 *   PLAYING — двигался/взаимодействовал недавно
 *   MENU    — открыл инвентарь/контейнер
 *   AFK     — не двигался > AFK_THRESHOLD_MS
 */
public class ActivityTracker implements Listener {

    public enum Status { PLAYING, MENU, AFK }

    private static final long AFK_THRESHOLD_MS  = 3 * 60 * 1000;   // 3 минуты
    private static final long CHECK_PERIOD_TICKS = 20L * 15;       // каждые 15 сек

    private final PurpleStatusPlugin plugin;
    private final Map<UUID, Long>   lastActive = new ConcurrentHashMap<>();
    private final Map<UUID, Status> currentStatus = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> openInventories = new ConcurrentHashMap<>(); // стек открытых

    public ActivityTracker(PurpleStatusPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        for (Player p : Bukkit.getOnlinePlayers()) {
            lastActive.put(p.getUniqueId(), System.currentTimeMillis());
            currentStatus.put(p.getUniqueId(), Status.PLAYING);
        }
        new BukkitRunnable() {
            @Override public void run() { tick(); }
        }.runTaskTimer(plugin, CHECK_PERIOD_TICKS, CHECK_PERIOD_TICKS);
    }

    public Status getStatus(Player p) {
        return currentStatus.getOrDefault(p.getUniqueId(), Status.PLAYING);
    }

    public Status getStatus(UUID uuid) {
        return currentStatus.getOrDefault(uuid, Status.PLAYING);
    }

    public static String statusLabel(Status s) {
        switch (s) {
            case AFK: return "afk";
            case MENU: return "menu";
            default: return "playing";
        }
    }

    private void mark(Player p) {
        lastActive.put(p.getUniqueId(), System.currentTimeMillis());
        // если был AFK — переводим в PLAYING (если меню не открыто)
        Status cur = currentStatus.get(p.getUniqueId());
        if (cur == Status.AFK) {
            Status next = openInventories.getOrDefault(p.getUniqueId(), 0) > 0 ? Status.MENU : Status.PLAYING;
            setStatus(p, next);
        }
    }

    private void setStatus(Player p, Status s) {
        Status prev = currentStatus.put(p.getUniqueId(), s);
        if (prev != s) {
            // Пуш по WS — каждому, кто дружит с этим игроком
            JSONObject ev = new JSONObject()
                    .put("type", "friend_status")
                    .put("name", p.getName())
                    .put("status", statusLabel(s));
            if (plugin.getFriends() != null) {
                for (String fKey : plugin.getFriends().getFriends(p.getName())) {
                    plugin.wsSendTo(plugin.getFriends().display(fKey), ev);
                }
            }
        }
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            long last = lastActive.getOrDefault(id, now);
            Status cur = currentStatus.getOrDefault(id, Status.PLAYING);
            boolean inMenu = openInventories.getOrDefault(id, 0) > 0;

            if (now - last > AFK_THRESHOLD_MS) {
                if (cur != Status.AFK) setStatus(p, Status.AFK);
            } else if (inMenu) {
                if (cur != Status.MENU) setStatus(p, Status.MENU);
            } else {
                if (cur != Status.PLAYING) setStatus(p, Status.PLAYING);
            }
        }
    }

    // --- события активности ---

    @EventHandler public void onMove(PlayerMoveEvent e) {
        if (e.getFrom().getX() == e.getTo().getX() &&
            e.getFrom().getY() == e.getTo().getY() &&
            e.getFrom().getZ() == e.getTo().getZ()) return; // только поворот головы — не считаем
        mark(e.getPlayer());
    }
    @EventHandler public void onChat(AsyncPlayerChatEvent e) { mark(e.getPlayer()); }
    @EventHandler public void onCmd(PlayerCommandPreprocessEvent e) { mark(e.getPlayer()); }
    @EventHandler public void onInteract(PlayerInteractEvent e) { mark(e.getPlayer()); }
    @EventHandler public void onDrop(PlayerDropItemEvent e) { mark(e.getPlayer()); }
    @EventHandler public void onPickup(PlayerPickupItemEvent e) { mark(e.getPlayer()); }
    @EventHandler public void onSwap(PlayerItemHeldEvent e) { mark(e.getPlayer()); }

    @EventHandler public void onJoin(PlayerJoinEvent e) {
        lastActive.put(e.getPlayer().getUniqueId(), System.currentTimeMillis());
        currentStatus.put(e.getPlayer().getUniqueId(), Status.PLAYING);
    }
    @EventHandler public void onQuit(PlayerQuitEvent e) {
        lastActive.remove(e.getPlayer().getUniqueId());
        currentStatus.remove(e.getPlayer().getUniqueId());
        openInventories.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler public void onInvOpen(InventoryOpenEvent e) {
        if (!(e.getPlayer() instanceof Player)) return;
        Player p = (Player) e.getPlayer();
        openInventories.merge(p.getUniqueId(), 1, Integer::sum);
        if (currentStatus.get(p.getUniqueId()) != Status.AFK) setStatus(p, Status.MENU);
    }
    @EventHandler public void onInvClose(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player)) return;
        Player p = (Player) e.getPlayer();
        int n = openInventories.getOrDefault(p.getUniqueId(), 0) - 1;
        if (n <= 0) {
            openInventories.remove(p.getUniqueId());
            if (currentStatus.get(p.getUniqueId()) == Status.MENU) setStatus(p, Status.PLAYING);
        } else {
            openInventories.put(p.getUniqueId(), n);
        }
    }
}
