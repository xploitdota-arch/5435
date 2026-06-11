package ru.purple;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.Set;

/**
 * /friend list
 * /friend accept <ник>
 * /friend deny   <ник>
 * /friend remove <ник>
 * /friend add    <ник>           (можно отправить заявку прямо из игры)
 * /friend requests               (показать входящие)
 */
public class FriendCommand implements CommandExecutor {

    private final FriendsManager manager;
    private final PurpleStatusPlugin plugin;

    public FriendCommand(PurpleStatusPlugin plugin, FriendsManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage("Только для игроков.");
            return true;
        }
        Player p = (Player) sender;
        manager.rememberDisplay(p.getName());

        if (args.length == 0) { sendHelp(p); return true; }

        String sub = args[0].toLowerCase();
        switch (sub) {
            case "list":
            case "friends": {
                Set<String> list = manager.getFriends(p.getName());
                if (list.isEmpty()) { p.sendMessage(Component.text("У тебя пока нет друзей.", NamedTextColor.GRAY)); return true; }
                p.sendMessage(Component.text("Твои друзья (" + list.size() + "):", NamedTextColor.LIGHT_PURPLE));
                for (String f : list) {
                    boolean online = Bukkit.getPlayerExact(f) != null;
                    p.sendMessage(Component.text(" • ", NamedTextColor.DARK_GRAY)
                            .append(Component.text(manager.display(f),
                                    online ? NamedTextColor.GREEN : NamedTextColor.GRAY)));
                }
                return true;
            }
            case "requests":
            case "incoming": {
                Map<String, Long> inc = manager.getIncoming(p.getName());
                if (inc.isEmpty()) { p.sendMessage(Component.text("Входящих заявок нет.", NamedTextColor.GRAY)); return true; }
                p.sendMessage(Component.text("Входящие заявки:", NamedTextColor.LIGHT_PURPLE));
                for (String fromKey : inc.keySet()) {
                    sendRequestPrompt(p, manager.display(fromKey));
                }
                return true;
            }
            case "accept": {
                if (args.length < 2) { p.sendMessage(Component.text("Используй: /friend accept <ник>", NamedTextColor.RED)); return true; }
                FriendsManager.Result r = manager.accept(p.getName(), args[1]);
                if (r == FriendsManager.Result.OK) {
                    p.sendMessage(Component.text("✔ Вы теперь друзья с " + args[1], NamedTextColor.GREEN));
                    Player other = Bukkit.getPlayerExact(args[1]);
                    if (other != null) other.sendMessage(Component.text(p.getName() + " принял твою заявку в друзья!", NamedTextColor.GREEN));
                    if (plugin != null) {
                        plugin.wsSendTo(args[1], new org.json.JSONObject().put("type","friend_accept").put("from", p.getName()));
                        plugin.wsSendTo(p.getName(), new org.json.JSONObject().put("type","friend_accept").put("from", args[1]));
                        if (plugin.getGlow() != null) plugin.getGlow().refreshAll(); if (plugin.getFriendTags() != null) plugin.getFriendTags().refreshAll();
                    }
                } else p.sendMessage(Component.text("Нет такой заявки.", NamedTextColor.RED));
                return true;
            }
            case "deny":
            case "decline": {
                if (args.length < 2) { p.sendMessage(Component.text("Используй: /friend deny <ник>", NamedTextColor.RED)); return true; }
                FriendsManager.Result r = manager.deny(p.getName(), args[1]);
                p.sendMessage(r == FriendsManager.Result.OK
                        ? Component.text("Заявка от " + args[1] + " отклонена.", NamedTextColor.YELLOW)
                        : Component.text("Нет такой заявки.", NamedTextColor.RED));
                return true;
            }
            case "remove":
            case "delete": {
                if (args.length < 2) { p.sendMessage(Component.text("Используй: /friend remove <ник>", NamedTextColor.RED)); return true; }
                FriendsManager.Result r = manager.remove(p.getName(), args[1]);
                p.sendMessage(r == FriendsManager.Result.OK
                        ? Component.text(args[1] + " удалён из друзей.", NamedTextColor.YELLOW)
                        : Component.text("Этого игрока нет в твоих друзьях.", NamedTextColor.RED));
                if (r == FriendsManager.Result.OK && plugin != null && plugin.getGlow() != null) plugin.getGlow().refreshAll();
                return true;
            }
            case "add":
            case "request": {
                if (args.length < 2) { p.sendMessage(Component.text("Используй: /friend add <ник>", NamedTextColor.RED)); return true; }
                FriendsManager.Result r = manager.request(p.getName(), args[1]);
                switch (r) {
                    case OK:
                        p.sendMessage(Component.text("Заявка отправлена игроку " + args[1], NamedTextColor.GREEN));
                        Player target = Bukkit.getPlayerExact(args[1]);
                        if (target != null) sendRequestPrompt(target, p.getName());
                        if (plugin != null) plugin.wsSendTo(args[1], new org.json.JSONObject().put("type","friend_request").put("from", p.getName()));
                        break;
                    case ALREADY_FRIENDS: p.sendMessage(Component.text("Вы уже друзья.", NamedTextColor.YELLOW)); break;
                    case ALREADY_REQUESTED: p.sendMessage(Component.text("Заявка уже отправлена.", NamedTextColor.YELLOW)); break;
                    case SELF: p.sendMessage(Component.text("Нельзя добавить в друзья себя.", NamedTextColor.RED)); break;
                    default: p.sendMessage(Component.text("Ошибка.", NamedTextColor.RED));
                }
                return true;
            }
            case "ignore":
            case "block": {
                if (args.length < 2) { p.sendMessage(Component.text("Используй: /friend ignore <ник>", NamedTextColor.RED)); return true; }
                FriendsManager.Result r = manager.ignore(p.getName(), args[1]);
                switch (r) {
                    case OK: p.sendMessage(Component.text("🚫 " + args[1] + " добавлен в игнор.", NamedTextColor.YELLOW)); break;
                    case ALREADY_IGNORED: p.sendMessage(Component.text("Уже в игноре.", NamedTextColor.GRAY)); break;
                    case SELF: p.sendMessage(Component.text("Нельзя игнорить себя.", NamedTextColor.RED)); break;
                    default: p.sendMessage(Component.text("Ошибка.", NamedTextColor.RED));
                }
                if (r == FriendsManager.Result.OK && plugin != null && plugin.getGlow() != null) plugin.getGlow().refreshAll();
                return true;
            }
            case "unignore":
            case "unblock": {
                if (args.length < 2) { p.sendMessage(Component.text("Используй: /friend unignore <ник>", NamedTextColor.RED)); return true; }
                FriendsManager.Result r = manager.unignore(p.getName(), args[1]);
                p.sendMessage(r == FriendsManager.Result.OK
                        ? Component.text("✓ " + args[1] + " больше не в игноре.", NamedTextColor.GREEN)
                        : Component.text("Этого игрока нет в твоём игноре.", NamedTextColor.RED));
                return true;
            }
            case "ignored":
            case "blocklist": {
                Set<String> list = manager.getIgnored(p.getName());
                if (list.isEmpty()) { p.sendMessage(Component.text("Игнор-лист пуст.", NamedTextColor.GRAY)); return true; }
                p.sendMessage(Component.text("Игнор-лист (" + list.size() + "):", NamedTextColor.LIGHT_PURPLE));
                for (String f : list) {
                    p.sendMessage(Component.text(" • ", NamedTextColor.DARK_GRAY)
                            .append(Component.text(manager.display(f), NamedTextColor.RED)));
                }
                return true;
            }
            default:
                sendHelp(p);
                return true;
        }
    }

    private void sendHelp(Player p) {
        p.sendMessage(Component.text("== Команды друзей ==", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD));
        p.sendMessage(Component.text("/friend list", NamedTextColor.AQUA).append(Component.text(" — список друзей", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("/friend requests", NamedTextColor.AQUA).append(Component.text(" — входящие заявки", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("/friend add <ник>", NamedTextColor.AQUA).append(Component.text(" — отправить заявку", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("/friend accept <ник>", NamedTextColor.AQUA).append(Component.text(" — принять", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("/friend deny <ник>", NamedTextColor.AQUA).append(Component.text(" — отклонить", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("/friend remove <ник>", NamedTextColor.AQUA).append(Component.text(" — удалить из друзей", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("/friend ignore <ник>", NamedTextColor.AQUA).append(Component.text(" — заблокировать", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("/friend unignore <ник>", NamedTextColor.AQUA).append(Component.text(" — разблокировать", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("/friend ignored", NamedTextColor.AQUA).append(Component.text(" — мой игнор-лист", NamedTextColor.GRAY)));
    }

    /** Красивое сообщение с кликабельными [ПРИНЯТЬ] [ОТКЛОНИТЬ]. */
    public static void sendRequestPrompt(Player to, String fromNick) {
        Component header = Component.text("✦ ", NamedTextColor.LIGHT_PURPLE)
                .append(Component.text(fromNick, NamedTextColor.WHITE, TextDecoration.BOLD))
                .append(Component.text(" хочет добавить тебя в друзья", NamedTextColor.GRAY));

        Component accept = Component.text(" [ПРИНЯТЬ] ", NamedTextColor.GREEN, TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand("/friend accept " + fromNick))
                .hoverEvent(HoverEvent.showText(Component.text("Принять заявку от " + fromNick)));

        Component deny = Component.text("[ОТКЛОНИТЬ]", NamedTextColor.RED, TextDecoration.BOLD)
                .clickEvent(ClickEvent.runCommand("/friend deny " + fromNick))
                .hoverEvent(HoverEvent.showText(Component.text("Отклонить заявку")));

        to.sendMessage(Component.text(""));
        to.sendMessage(header);
        to.sendMessage(Component.text("    ").append(accept).append(deny));
        to.sendMessage(Component.text(""));
    }
}
