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

/**
 * /msg <ник> <текст>     — отправить сообщение другу
 */
public class MsgCommand implements CommandExecutor {

    private final FriendsManager friends;
    private final MessageManager messages;
    private final PurpleStatusPlugin plugin;

    public MsgCommand(PurpleStatusPlugin plugin, FriendsManager friends, MessageManager messages) {
        this.plugin = plugin;
        this.friends = friends;
        this.messages = messages;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) { sender.sendMessage("Только для игроков."); return true; }
        Player p = (Player) sender;
        if (args.length < 2) {
            p.sendMessage(Component.text("Используй: /msg <ник> <текст>", NamedTextColor.RED));
            return true;
        }
        String to = args[0];

        // Собираем текст сразу
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < args.length; i++) { if (i > 1) sb.append(' '); sb.append(args[i]); }
        String text = sb.toString().trim();
        if (text.isEmpty()) { p.sendMessage(Component.text("Пустое сообщение.", NamedTextColor.RED)); return true; }

        // Проверка: я игнорю получателя
        if (friends.isIgnored(p.getName(), to)) {
            p.sendMessage(Component.text("Ты заблокировал этого игрока. Сначала разблокируй: /friend unignore " + to, NamedTextColor.RED));
            return true;
        }

        // Получатель игнорит меня — не палим, имитируем «отправлено»
        if (friends.isIgnored(to, p.getName())) {
            messages.send(p.getName(), to, text);
            p.sendMessage(Component.text("→ ", NamedTextColor.DARK_GRAY)
                    .append(Component.text(to, NamedTextColor.LIGHT_PURPLE))
                    .append(Component.text(": ", NamedTextColor.DARK_GRAY))
                    .append(Component.text(text, NamedTextColor.GRAY)));
            return true;
        }

        if (!friends.areFriends(p.getName(), to)) {
            p.sendMessage(Component.text("Можно писать только друзьям. Добавь сначала: /friend add " + to, NamedTextColor.RED));
            return true;
        }

        MessageManager.Message m = messages.send(p.getName(), to, text);

        // Эхо отправителю
        p.sendMessage(Component.text("→ ", NamedTextColor.DARK_GRAY)
                .append(Component.text(to, NamedTextColor.LIGHT_PURPLE))
                .append(Component.text(": ", NamedTextColor.DARK_GRAY))
                .append(Component.text(text, NamedTextColor.GRAY)));

        // Доставка получателю если онлайн
        Player target = Bukkit.getPlayerExact(to);
        if (target != null) sendIncoming(target, p.getName(), text);

        // WS push
        if (plugin != null) {
            org.json.JSONObject ev = PurpleStatusPlugin.wsMessageEvent(m);
            plugin.wsSendTo(to, ev);
            plugin.wsSendTo(p.getName(), ev);
        }
        return true;
    }

    /** Красивое сообщение «💬 X → тебе: ...» с кнопкой [✉ ОТВЕТИТЬ]. */
    public static void sendIncoming(Player to, String fromNick, String text) {
        // Скрываем технический формат [screenshot:id] — показываем как 📷 скриншот
        String displayText = text.replaceAll("\\[screenshot:[a-zA-Z0-9_-]+\\]", "§d§o📷 [скриншот]§r§7").trim();
        if (displayText.isEmpty()) displayText = "📷 [скриншот]";

        Component header = Component.text("💬 ", NamedTextColor.LIGHT_PURPLE)
                .append(Component.text(fromNick, NamedTextColor.WHITE, TextDecoration.BOLD))
                .append(Component.text(" → тебе: ", NamedTextColor.GRAY))
                .append(Component.text(displayText, NamedTextColor.WHITE));

        Component reply = Component.text(" [✉ ОТВЕТИТЬ]", NamedTextColor.AQUA, TextDecoration.BOLD)
                .clickEvent(ClickEvent.suggestCommand("/msg " + fromNick + " "))
                .hoverEvent(HoverEvent.showText(Component.text("Ответить " + fromNick)));

        Component openInLauncher = Component.text(" [🖼 ОТКРЫТЬ В ЛАУНЧЕРЕ]", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)
                .hoverEvent(HoverEvent.showText(Component.text("Посмотреть в лаунчере Amaterasu")));

        to.sendMessage(header);
        boolean hasScreenshot = text.contains("[screenshot:");
        Component actions = Component.text("    ").append(reply);
        if (hasScreenshot) actions = actions.append(openInLauncher);
        to.sendMessage(actions);
    }
}
