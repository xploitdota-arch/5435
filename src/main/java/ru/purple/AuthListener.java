package ru.purple;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * При входе:
 *   - если ник НЕ зарегистрирован → требует "/am reg <пароль> <пароль>"
 *   - если зарегистрирован:
 *       * если есть prelogin-маркер от лаунчера → авто-авторизация
 *       * иначе требует "/am login <пароль>"
 *
 * Пока не авторизован:
 *   - игрока нельзя двигать (телепортируем обратно)
 *   - блочим урон, инвентарь, чат (кроме /am), дроп, поломку
 *
 * Команды:
 *   /am reg   <пароль> <пароль>
 *   /am login <пароль>
 *   /am info
 */
public class AuthListener implements Listener, CommandExecutor {

    private final PurpleStatusPlugin plugin;
    private final AccountManager accounts;
    private final PreloginManager prelogin;

    /** UUID -> точка спавна (куда тп при попытке движения) */
    private final Map<UUID, Location> lockedAt = new ConcurrentHashMap<>();
    /** UUID -> авторизован */
    private final Map<UUID, Boolean> authorized = new ConcurrentHashMap<>();
    /** UUID -> таск напоминалки */
    private final Map<UUID, BukkitTask> reminderTasks = new ConcurrentHashMap<>();
    /** UUID -> прежний GameMode чтобы восстановить */
    private final Map<UUID, GameMode> savedGm = new ConcurrentHashMap<>();
    /** UUID -> BossBar таймера */
    private final Map<UUID, BossBar> bossBars = new ConcurrentHashMap<>();

    public AuthListener(PurpleStatusPlugin plugin, AccountManager accounts, PreloginManager prelogin) {
        this.plugin = plugin;
        this.accounts = accounts;
        this.prelogin = prelogin;
    }

    public boolean isAuthed(Player p) { return p != null && Boolean.TRUE.equals(authorized.get(p.getUniqueId())); }

    private void freeze(Player p) {
        lockedAt.put(p.getUniqueId(), p.getLocation().clone());
        savedGm.put(p.getUniqueId(), p.getGameMode());
        try { p.setGameMode(GameMode.ADVENTURE); } catch (Throwable ignored) {}
        try { p.setInvulnerable(true); } catch (Throwable ignored) {}
        try { p.setAllowFlight(true); p.setFlying(true); } catch (Throwable ignored) {}  // не падает с неба
        // Эффекты: слепота + замедление
        try {
            p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS,         Integer.MAX_VALUE, 1, false, false, false));
            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS,          Integer.MAX_VALUE, 7, false, false, false));
            p.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST,        Integer.MAX_VALUE, 128, false, false, false));
            p.addPotionEffect(new PotionEffect(PotionEffectType.MINING_FATIGUE,    Integer.MAX_VALUE, 5, false, false, false));
            p.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS,          Integer.MAX_VALUE, 5, false, false, false));
        } catch (Throwable t) {
            plugin.getLogger().warning("freeze potion effects: " + t.getMessage());
        }
    }

    private void unfreeze(Player p) {
        lockedAt.remove(p.getUniqueId());
        GameMode prev = savedGm.remove(p.getUniqueId());
        try {
            p.setInvulnerable(false);
            if (prev != null) p.setGameMode(prev);
            if (prev != GameMode.CREATIVE && prev != GameMode.SPECTATOR) {
                try { p.setFlying(false); p.setAllowFlight(false); } catch (Throwable ignored) {}
            }
            // Снимаем все наложенные эффекты
            try { p.removePotionEffect(PotionEffectType.BLINDNESS); } catch (Throwable ignored) {}
            try { p.removePotionEffect(PotionEffectType.SLOWNESS); } catch (Throwable ignored) {}
            try { p.removePotionEffect(PotionEffectType.JUMP_BOOST); } catch (Throwable ignored) {}
            try { p.removePotionEffect(PotionEffectType.MINING_FATIGUE); } catch (Throwable ignored) {}
            try { p.removePotionEffect(PotionEffectType.WEAKNESS); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
        BukkitTask t = reminderTasks.remove(p.getUniqueId());
        if (t != null) try { t.cancel(); } catch (Exception ignored) {}
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        authorized.put(p.getUniqueId(), false);

        boolean registered = accounts.isRegistered(p.getName());
        boolean hasMarker  = prelogin.consume(p.getName());
        plugin.getLogger().info("[Auth] " + p.getName() + " зашёл — registered=" + registered + ", preloginMarker=" + hasMarker);

        // Авто-логин если есть prelogin-маркер с лаунчера
        if (registered && hasMarker) {
            authorize(p, true);
            return;
        }

        freeze(p);

        // Сообщение в чат — с задержкой 20 тиков чтоб точно дошло
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (isAuthed(p)) return;
            if (!accounts.isRegistered(p.getName())) {
                sendRegPrompt(p);
            } else {
                sendLoginPrompt(p);
            }
        }, 20L);

        // Таймер обратного отсчёта 60 секунд + кик
        startCountdown(p, 60);
    }

    /** Стартует обратный отсчёт через BossBar (наверху экрана, не дерётся с MMOCore).
     *  При 0 — кикает игрока. Если игрок авторизовался — таск останавливается. */
    private void startCountdown(Player p, int seconds) {
        // Создаём BossBar и показываем
        BossBar bar = BossBar.bossBar(
            Component.text("⏱ Войди в аккаунт — 60 сек", C_GOLD_BR, TextDecoration.BOLD),
            1.0f,
            BossBar.Color.PURPLE,
            BossBar.Overlay.PROGRESS
        );
        try { p.showBossBar(bar); } catch (Throwable ignored) {}
        bossBars.put(p.getUniqueId(), bar);

        final int[] left = { seconds };
        BukkitTask t = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!p.isOnline()) { cancelTask(p); removeBossBar(p); return; }
            if (isAuthed(p))   { cancelTask(p); removeBossBar(p); return; }

            int sec = left[0];
            float progress = Math.max(0f, Math.min(1f, (float) sec / seconds));

            // Цвет BossBar: зелёный → жёлтый → красный
            BossBar.Color barColor;
            TextColor txt;
            if (sec > 30)      { barColor = BossBar.Color.PURPLE; txt = C_PURPLE_L; }
            else if (sec > 15) { barColor = BossBar.Color.YELLOW; txt = C_AMBER; }
            else if (sec > 5)  { barColor = BossBar.Color.RED;    txt = TextColor.color(0xFF8C42); }
            else               { barColor = BossBar.Color.RED;    txt = C_RED; }

            try {
                bar.color(barColor);
                bar.progress(progress);
                bar.name(Component.text("⏱ ", txt, TextDecoration.BOLD)
                    .append(Component.text("Войди в аккаунт ", txt))
                    .append(Component.text("· ", C_DIM))
                    .append(Component.text(sec + " сек", txt, TextDecoration.BOLD))
                    .append(Component.text(" до кика", C_DIM)));
            } catch (Throwable ignored) {}

            // Тикающий звук на последних 5 секундах
            if (sec <= 5 && sec > 0) {
                try { p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 0.8f, 1.5f); } catch (Throwable ignored) {}
            }
            // Повтор подсказки на 40 и 20 секунде
            if (sec == 40 || sec == 20) {
                if (!accounts.isRegistered(p.getName())) sendRegPrompt(p);
                else sendLoginPrompt(p);
            }
            if (sec <= 0) {
                cancelTask(p);
                removeBossBar(p);
                p.kick(Component.text("⏱ Время вышло — войди в аккаунт чтобы играть", C_RED, TextDecoration.BOLD));
                return;
            }
            left[0]--;
        }, 20L, 20L);
        reminderTasks.put(p.getUniqueId(), t);
    }

    private void cancelTask(Player p) {
        BukkitTask t = reminderTasks.remove(p.getUniqueId());
        if (t != null) try { t.cancel(); } catch (Exception ignored) {}
    }

    private void removeBossBar(Player p) {
        BossBar bar = bossBars.remove(p.getUniqueId());
        if (bar != null) try { p.hideBossBar(bar); } catch (Throwable ignored) {}
    }

    // Палитра «Amaterasu» — нежные градиенты
    private static final TextColor C_GOLD_BR  = TextColor.color(0xFFE066); // яркое золото
    private static final TextColor C_GOLD     = TextColor.color(0xFFD755); // золото
    private static final TextColor C_GOLD_D   = TextColor.color(0xC79C28); // тёмное золото
    private static final TextColor C_AMBER    = TextColor.color(0xFBBF24); // янтарь
    private static final TextColor C_PURPLE_L = TextColor.color(0xD8B4FE); // светло-сиреневый
    private static final TextColor C_PURPLE   = TextColor.color(0xC4B5FD); // лаванда
    private static final TextColor C_VIOLET   = TextColor.color(0xA78BFA); // фиолетовый
    private static final TextColor C_VIOLET_D = TextColor.color(0x7C3AED); // насыщ. фиолетовый
    private static final TextColor C_INK      = TextColor.color(0x4B3E62); // тёмно-фиолетовый
    private static final TextColor C_PINK     = TextColor.color(0xF0ABFC); // розовый акцент
    private static final TextColor C_DIM      = TextColor.color(0x6B6B7B); // тусклый
    private static final TextColor C_WHITE    = TextColor.color(0xFFFFFF);
    private static final TextColor C_GREEN    = TextColor.color(0x86EFAC);
    private static final TextColor C_RED      = TextColor.color(0xFCA5A5);

    private void sendRegPrompt(Player p) {
        try { p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.6f, 1.4f); } catch (Throwable ignored) {}
        try {
            p.showTitle(Title.title(
                Component.text("天 照", C_GOLD_BR, TextDecoration.BOLD),
                Component.text("✦ Создание аккаунта ✦", C_PURPLE_L, TextDecoration.ITALIC),
                Title.Times.times(java.time.Duration.ofMillis(300),
                                  java.time.Duration.ofSeconds(4),
                                  java.time.Duration.ofMillis(700))
            ));
        } catch (Throwable ignored) {}

        Component cmd = gradientText("/am reg <пароль> <пароль>",
                new TextColor[]{ C_GOLD_BR, C_GOLD, C_AMBER, C_GOLD_BR })
            .decoration(TextDecoration.BOLD, true)
            .clickEvent(ClickEvent.suggestCommand("/am reg "))
            .hoverEvent(HoverEvent.showText(Component.text("➤ Кликни — команда вставится в чат", C_GOLD)));

        Component example = Component.text("/am reg qwerty qwerty", C_PURPLE)
            .clickEvent(ClickEvent.suggestCommand("/am reg qwerty qwerty"))
            .hoverEvent(HoverEvent.showText(Component.text("➤ Кликни — вставит готовый пример", C_DIM)));

        p.sendMessage(Component.empty());
        sendDecorLine(p);
        sendTitleLine(p);
        sendDecorLine(p);
        p.sendMessage(Component.empty());
        p.sendMessage(Component.text(" ✦ ", C_GOLD_BR, TextDecoration.BOLD)
            .append(Component.text("Добро пожаловать, ", C_WHITE))
            .append(Component.text(p.getName(), C_GOLD_BR, TextDecoration.BOLD))
            .append(Component.text("!", C_WHITE)));
        p.sendMessage(Component.text("   ", C_WHITE)
            .append(Component.text("Этот ник свободен — создай свой аккаунт", C_PURPLE_L)));
        p.sendMessage(Component.empty());
        p.sendMessage(Component.text(" ➤ ", C_VIOLET, TextDecoration.BOLD).append(cmd));
        p.sendMessage(Component.text("    ", C_WHITE)
            .append(Component.text("пример: ", C_DIM))
            .append(example));
        p.sendMessage(Component.empty());
        p.sendMessage(Component.text(" ⚠ ", C_AMBER, TextDecoration.BOLD)
            .append(Component.text("Запомни пароль — восстановить нельзя", C_DIM, TextDecoration.ITALIC)));
        sendDecorLine(p);
        p.sendMessage(Component.empty());
    }

    private void sendLoginPrompt(Player p) {
        try { p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HARP, 0.8f, 1.6f); } catch (Throwable ignored) {}
        try {
            p.showTitle(Title.title(
                Component.text("🔒", C_GOLD_BR, TextDecoration.BOLD),
                Component.text("Авторизация Amaterasu", C_PURPLE_L, TextDecoration.ITALIC),
                Title.Times.times(java.time.Duration.ofMillis(300),
                                  java.time.Duration.ofSeconds(4),
                                  java.time.Duration.ofMillis(700))
            ));
        } catch (Throwable ignored) {}

        Component cmd = gradientText("/am login <пароль>",
                new TextColor[]{ C_GOLD_BR, C_GOLD, C_AMBER, C_GOLD_BR })
            .decoration(TextDecoration.BOLD, true)
            .clickEvent(ClickEvent.suggestCommand("/am login "))
            .hoverEvent(HoverEvent.showText(Component.text("➤ Кликни — команда вставится в чат", C_GOLD)));

        p.sendMessage(Component.empty());
        sendDecorLine(p);
        sendTitleLine(p);
        sendDecorLine(p);
        p.sendMessage(Component.empty());
        p.sendMessage(Component.text(" 🌸 ", C_PINK, TextDecoration.BOLD)
            .append(Component.text("С возвращением, ", C_WHITE))
            .append(Component.text(p.getName(), C_GOLD_BR, TextDecoration.BOLD))
            .append(Component.text("!", C_WHITE)));
        p.sendMessage(Component.text("    ", C_WHITE)
            .append(Component.text("Этот ник защищён — введи пароль", C_PURPLE_L)));
        p.sendMessage(Component.empty());
        p.sendMessage(Component.text(" ➤ ", C_VIOLET, TextDecoration.BOLD).append(cmd));
        p.sendMessage(Component.empty());
        p.sendMessage(Component.text(" ✦ ", C_PINK)
            .append(Component.text("Кликни на команду — она вставится в чат", C_DIM, TextDecoration.ITALIC)));
        sendDecorLine(p);
        p.sendMessage(Component.empty());
    }

    /** Декоративная линия из «·» с градиентом — выглядит ровно на любом шрифте. */
    private void sendDecorLine(Player p) {
        p.sendMessage(gradientText("· ─ · ─ · ─ · ─ · ─ · ─ · ─ · ─ · ─ · ─ ·",
                new TextColor[]{ C_VIOLET_D, C_VIOLET, C_PURPLE_L, C_VIOLET, C_VIOLET_D }));
    }

    /** Заголовок с эмблемой ⛩ AMATERASU ⛩ */
    private void sendTitleLine(Player p) {
        Component title = Component.text("        ⛩  ", C_GOLD_BR, TextDecoration.BOLD)
            .append(gradientText("A M A T E R A S U",
                    new TextColor[]{ C_GOLD_BR, C_GOLD, C_AMBER, C_GOLD, C_GOLD_BR })
                .decoration(TextDecoration.BOLD, true))
            .append(Component.text("  ⛩", C_GOLD_BR, TextDecoration.BOLD));
        p.sendMessage(title);
        p.sendMessage(Component.text("              ", C_WHITE)
            .append(Component.text("天照大神 · System Authorization", C_PURPLE, TextDecoration.ITALIC)));
    }

    /** Делает плавный градиент по буквам. */
    private Component gradientText(String text, TextColor[] colors) {
        if (text.isEmpty()) return Component.empty();
        Component result = Component.empty();
        int n = text.length();
        for (int i = 0; i < n; i++) {
            float pos = (n == 1) ? 0f : (float) i / (n - 1);
            TextColor color = interpolatePalette(colors, pos);
            result = result.append(Component.text(String.valueOf(text.charAt(i)), color));
        }
        return result;
    }

    private TextColor interpolatePalette(TextColor[] colors, float t) {
        if (colors.length == 1) return colors[0];
        float scaled = t * (colors.length - 1);
        int idx = (int) Math.floor(scaled);
        if (idx >= colors.length - 1) return colors[colors.length - 1];
        float local = scaled - idx;
        TextColor a = colors[idx], b = colors[idx + 1];
        int r = (int) (a.red()   + (b.red()   - a.red())   * local);
        int g = (int) (a.green() + (b.green() - a.green()) * local);
        int bl= (int) (a.blue()  + (b.blue()  - a.blue())  * local);
        return TextColor.color(r, g, bl);
    }

    public void authorize(Player p, boolean auto) {
        authorized.put(p.getUniqueId(), true);
        unfreeze(p);
        cancelTask(p);
        removeBossBar(p);

        // Звук — успех
        try {
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.5f, 1.2f);
            p.playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, 1.6f);
        } catch (Throwable ignored) {}

        // Title — большое «Добро пожаловать»
        try {
            String subtitle = auto ? "Авто-вход через Amaterasu" : "Авторизация успешна";
            p.showTitle(Title.title(
                Component.text("✓ ", C_GREEN, TextDecoration.BOLD)
                    .append(Component.text(p.getName(), C_GOLD, TextDecoration.BOLD)),
                Component.text(subtitle, C_PURPLE, TextDecoration.ITALIC),
                Title.Times.times(java.time.Duration.ofMillis(400),
                                  java.time.Duration.ofMillis(1800),
                                  java.time.Duration.ofMillis(600))
            ));
        } catch (Throwable ignored) {}

        // Action bar
        try {
            p.sendActionBar(Component.text("✦ Приятной игры! ✦", C_GOLD, TextDecoration.BOLD));
        } catch (Throwable ignored) {}

        // Чат — лаконично
        p.sendMessage(Component.empty());
        p.sendMessage(Component.text("   ✓ ", C_GREEN, TextDecoration.BOLD)
            .append(Component.text(auto ? "Авто-вход через лаунчер" : "Добро пожаловать!", C_WHITE)));
        p.sendMessage(Component.empty());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) { sender.sendMessage("Только для игроков."); return true; }
        Player p = (Player) sender;
        if (args.length == 0) { sendHelp(p); return true; }
        String sub = args[0].toLowerCase();
        switch (sub) {
            case "reg":
            case "register": {
                if (isAuthed(p)) { p.sendMessage(Component.text("Ты уже вошёл.", NamedTextColor.YELLOW)); return true; }
                if (accounts.isRegistered(p.getName())) {
                    p.sendMessage(Component.text("Этот ник уже зарегистрирован. Используй /am login <пароль>", NamedTextColor.RED));
                    return true;
                }
                if (args.length < 3) {
                    p.sendMessage(Component.text("Используй: /am reg <пароль> <повтор пароля>", NamedTextColor.RED));
                    return true;
                }
                String pw1 = args[1], pw2 = args[2];
                if (!pw1.equals(pw2)) {
                    p.sendMessage(Component.text("Пароли не совпадают.", NamedTextColor.RED));
                    return true;
                }
                if (!AccountManager.isValidPassword(pw1)) {
                    p.sendMessage(Component.text("Слишком короткий пароль (мин. 4 символа).", NamedTextColor.RED));
                    return true;
                }
                Object[] r = accounts.register(p.getName(), pw1);
                if (r[0] == AccountManager.Result.OK) {
                    p.sendMessage(Component.text("✓ Аккаунт создан! Запомни пароль — он понадобится для входа.", NamedTextColor.GREEN));
                    authorize(p, false);
                } else {
                    p.sendMessage(Component.text("Ошибка: " + r[0], NamedTextColor.RED));
                }
                return true;
            }
            case "login":
            case "l": {
                if (isAuthed(p)) { p.sendMessage(Component.text("Ты уже вошёл.", NamedTextColor.YELLOW)); return true; }
                if (!accounts.isRegistered(p.getName())) {
                    p.sendMessage(Component.text("Этот ник не зарегистрирован. Используй /am reg <пароль> <пароль>", NamedTextColor.RED));
                    return true;
                }
                if (args.length < 2) {
                    p.sendMessage(Component.text("Используй: /am login <пароль>", NamedTextColor.RED));
                    return true;
                }
                if (accounts.checkPassword(p.getName(), args[1])) {
                    authorize(p, false);
                } else {
                    p.sendMessage(Component.text("Неверный пароль.", NamedTextColor.RED));
                }
                return true;
            }
            case "info":
            case "help":
            default:
                sendHelp(p);
                return true;
        }
    }

    private void sendHelp(Player p) {
        p.sendMessage(Component.text("== /am ==", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD));
        p.sendMessage(Component.text("/am reg <пароль> <пароль>", NamedTextColor.AQUA)
                .append(Component.text(" — регистрация", NamedTextColor.GRAY)));
        p.sendMessage(Component.text("/am login <пароль>", NamedTextColor.AQUA)
                .append(Component.text(" — вход", NamedTextColor.GRAY)));
    }

    // ===== Блокировки до авторизации =====

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (isAuthed(e.getPlayer())) return;
        Location lock = lockedAt.get(e.getPlayer().getUniqueId());
        if (lock == null) return;
        Location to = e.getTo();
        if (to == null) return;
        // Сравниваем с допуском 0.01 чтобы не блокировать каждый микро-тик
        if (Math.abs(to.getX() - lock.getX()) > 0.01
                || Math.abs(to.getY() - lock.getY()) > 0.01
                || Math.abs(to.getZ() - lock.getZ()) > 0.01) {
            Location stay = lock.clone();
            stay.setYaw(to.getYaw());
            stay.setPitch(to.getPitch());
            e.setTo(stay);
        }
    }

    /** На случай если кто-то телепортирует (другой плагин, /tp и т.п.) — фиксируем новую точку */
    @EventHandler
    public void onTeleport(PlayerTeleportEvent e) {
        if (isAuthed(e.getPlayer())) return;
        if (e.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN ||
            e.getCause() == PlayerTeleportEvent.TeleportCause.COMMAND ||
            e.getCause() == PlayerTeleportEvent.TeleportCause.SPECTATE) {
            Location to = e.getTo();
            if (to != null) lockedAt.put(e.getPlayer().getUniqueId(), to.clone());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent e) {
        if (!isAuthed(e.getPlayer())) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(Component.text("Сначала войди: /am login <пароль>", NamedTextColor.RED));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onCmd(PlayerCommandPreprocessEvent e) {
        if (isAuthed(e.getPlayer())) return;
        String msg = e.getMessage().toLowerCase();
        if (msg.startsWith("/am") || msg.startsWith("/login") || msg.startsWith("/register") || msg.startsWith("/l ")) return;
        e.setCancelled(true);
        e.getPlayer().sendMessage(Component.text("Сначала войди: /am login <пароль>", NamedTextColor.RED));
    }

    @EventHandler(ignoreCancelled = true) public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player && !isAuthed((Player) e.getEntity())) e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void onPvp(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player && !isAuthed((Player) e.getDamager())) e.setCancelled(true);
        if (e.getEntity()  instanceof Player && !isAuthed((Player) e.getEntity()))  e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void onBreak(BlockBreakEvent e) {
        if (!isAuthed(e.getPlayer())) e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void onPlace(BlockPlaceEvent e) {
        if (!isAuthed(e.getPlayer())) e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void onInteract(PlayerInteractEvent e) {
        if (!isAuthed(e.getPlayer())) e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void onDrop(PlayerDropItemEvent e) {
        if (!isAuthed(e.getPlayer())) e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void onPickup(PlayerPickupItemEvent e) {
        if (!isAuthed(e.getPlayer())) e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void onInvOpen(InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player && !isAuthed((Player) e.getPlayer())) e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void onInvClick(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player && !isAuthed((Player) e.getWhoClicked())) e.setCancelled(true);
    }

    @EventHandler public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        BukkitTask t = reminderTasks.remove(id);
        if (t != null) try { t.cancel(); } catch (Exception ignored) {}
        removeBossBar(e.getPlayer());
        authorized.remove(id);
        lockedAt.remove(id);
        savedGm.remove(id);
    }
}
