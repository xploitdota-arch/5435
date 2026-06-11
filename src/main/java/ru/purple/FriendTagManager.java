package ru.purple;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Невидимая по умолчанию TextDisplay-сущность с текстом «✦ Друг»,
 * "приклеена" к игроку как пассажир (riding), чтобы двигалась плавно вместе с ним.
 * Виден только тем, кто реально в друзьях у владельца тега.
 */
public class FriendTagManager {

    /** Смещение по Y относительно "места посадки" — выше базового nameTag */
    private static final float Y_TRANSFORM_OFFSET = 0.6f;

    private final PurpleStatusPlugin plugin;
    private final Map<UUID, TextDisplay> tags = new HashMap<>();
    private BukkitTask tickTask;

    public FriendTagManager(PurpleStatusPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        // На случай reload — почистим старые висящие TextDisplay
        cleanupOrphans();
        for (Player p : Bukkit.getOnlinePlayers()) ensureTag(p);
        // Тик — переподцепить если по какой-то причине отцепилось + reapply видимости новым игрокам
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 40L, 40L);
    }

    public void stop() {
        if (tickTask != null) {
            try { tickTask.cancel(); } catch (Exception ignored) {}
            tickTask = null;
        }
        for (TextDisplay td : tags.values()) {
            try { td.remove(); } catch (Exception ignored) {}
        }
        tags.clear();
        cleanupOrphans();
    }

    /** На случай reload — удаляем все TextDisplay с маркером purple_friend_tag. */
    private void cleanupOrphans() {
        for (org.bukkit.World w : Bukkit.getWorlds()) {
            try {
                for (org.bukkit.entity.Entity e : w.getEntitiesByClass(TextDisplay.class)) {
                    if (e.getScoreboardTags().contains("purple_friend_tag")) {
                        try { e.remove(); } catch (Exception ignored) {}
                    }
                }
            } catch (Exception ignored) {}
        }
    }

    /** Создать тег у игрока (если ещё нет) и обновить кому он виден. */
    public void ensureTag(Player player) {
        if (player == null || !player.isOnline()) return;
        TextDisplay existing = tags.get(player.getUniqueId());
        if (existing != null && existing.isValid()) {
            // если игрок поменял мир — entity потеряется, проверим
            if (existing.getWorld() != player.getWorld() || !player.getPassengers().contains(existing)) {
                try { existing.remove(); } catch (Exception ignored) {}
                tags.remove(player.getUniqueId());
            } else {
                refreshVisibility(player);
                return;
            }
        }

        Location loc = player.getLocation();
        TextDisplay td;
        try {
            td = player.getWorld().spawn(loc, TextDisplay.class, t -> {
                t.text(Component.text("✦ Друг", NamedTextColor.GREEN, TextDecoration.BOLD));
                t.setBillboard(Display.Billboard.CENTER);
                t.setSeeThrough(true);
                t.setShadowed(true);
                try { t.setBackgroundColor(Color.fromARGB(80, 0, 0, 0)); } catch (Throwable ignored) {}
                try { t.setPersistent(false); } catch (Throwable ignored) {}
                t.setInvulnerable(true);
                t.addScoreboardTag("purple_friend_tag");
                // Сдвигаем визуально вверх через Transformation — выше стандартного nameTag
                try {
                    t.setTransformation(new Transformation(
                            new Vector3f(0f, Y_TRANSFORM_OFFSET, 0f),
                            new AxisAngle4f(0f, 0f, 0f, 1f),
                            new Vector3f(1f, 1f, 1f),
                            new AxisAngle4f(0f, 0f, 0f, 1f)
                    ));
                } catch (Throwable ignored) {}
            });
        } catch (Throwable th) {
            plugin.getLogger().warning("FriendTag spawn failed: " + th.getMessage());
            return;
        }

        // Подцепляем как пассажира — будет двигаться вместе с игроком плавно
        try { player.addPassenger(td); } catch (Throwable th) {
            plugin.getLogger().warning("FriendTag addPassenger failed: " + th.getMessage());
        }

        tags.put(player.getUniqueId(), td);
        // По умолчанию прячем от ВСЕХ
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            try { viewer.hideEntity(plugin, td); } catch (Throwable ignored) {}
        }
        refreshVisibility(player);
    }

    public void removeTag(Player player) {
        if (player == null) return;
        TextDisplay td = tags.remove(player.getUniqueId());
        if (td != null) try { td.remove(); } catch (Exception ignored) {}
    }

    public void refreshAll() {
        for (Player p : Bukkit.getOnlinePlayers()) ensureTag(p);
        for (Player p : Bukkit.getOnlinePlayers()) refreshVisibility(p);
    }

    /**
     * Обновить кому показывать тег этого игрока:
     *   - друзьям → showEntity
     *   - остальным (включая его самого) → hideEntity
     */
    public void refreshVisibility(Player target) {
        if (target == null) return;
        TextDisplay td = tags.get(target.getUniqueId());
        if (td == null || !td.isValid()) return;
        FriendsManager friends = plugin.getFriends();
        if (friends == null) return;
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            try {
                if (viewer.equals(target)) {
                    viewer.hideEntity(plugin, td); // сам себе не показываем
                    continue;
                }
                if (friends.areFriends(viewer.getName(), target.getName())) {
                    viewer.showEntity(plugin, td);
                } else {
                    viewer.hideEntity(plugin, td);
                }
            } catch (Throwable ignored) {}
        }
    }

    /** Раз в 2 секунды — проверяем не отвалился ли тег (мир сменился и т.п.) */
    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            TextDisplay td = tags.get(p.getUniqueId());
            if (td == null || !td.isValid() || td.getWorld() != p.getWorld() || !p.getPassengers().contains(td)) {
                ensureTag(p);
            }
        }
    }
}
