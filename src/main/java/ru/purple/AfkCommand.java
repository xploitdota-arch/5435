package ru.purple;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.lang.reflect.Field;
import java.util.UUID;

public class AfkCommand implements CommandExecutor {

    private final PurpleStatusPlugin plugin;

    public AfkCommand(PurpleStatusPlugin plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) { sender.sendMessage("Только для игроков."); return true; }
        Player p = (Player) sender;
        ActivityTracker tracker = plugin.getActivity();
        if (tracker == null) return true;

        try {
            // принудительно сбросить lastActive далеко в прошлое → tick переведёт в AFK
            ActivityTracker.Status cur = tracker.getStatus(p);
            if (cur == ActivityTracker.Status.AFK) {
                // выйти из AFK
                Field lastActiveField = ActivityTracker.class.getDeclaredField("lastActive");
                lastActiveField.setAccessible(true);
                @SuppressWarnings("unchecked")
                java.util.Map<UUID, Long> map = (java.util.Map<UUID, Long>) lastActiveField.get(tracker);
                map.put(p.getUniqueId(), System.currentTimeMillis());
                p.sendMessage(Component.text("Ты больше не AFK.", NamedTextColor.GREEN));
            } else {
                Field lastActiveField = ActivityTracker.class.getDeclaredField("lastActive");
                lastActiveField.setAccessible(true);
                @SuppressWarnings("unchecked")
                java.util.Map<UUID, Long> map = (java.util.Map<UUID, Long>) lastActiveField.get(tracker);
                map.put(p.getUniqueId(), 0L);
                p.sendMessage(Component.text("Ты теперь AFK 💤", NamedTextColor.YELLOW));
            }
        } catch (Exception ignored) {}
        return true;
    }
}
