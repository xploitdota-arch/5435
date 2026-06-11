package ru.purple;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class PurpleStatusPlugin extends JavaPlugin implements Listener {

    private HttpServer server;
    private FriendsManager friends;
    private MessageManager messages;
    private PurpleWebSocket wsServer;
    private ActivityTracker activity;
    private ScreenshotManager screenshots;
    private GlowManager glow;
    private FriendTagManager friendTags;
    private DiscordNewsManager discordNews;
    private AccountStorage accountStorage;
    private AccountManager accounts;
    private PreloginManager prelogin;
    private AuthListener authListener;
    private ResourcePackManager resourcePack;
    private ResourcePackListener resourcePackListener;
    private org.bukkit.scheduler.BukkitTask saveTask;

    public GlowManager getGlow() { return glow; }
    public FriendTagManager getFriendTags() { return friendTags; }
    public DiscordNewsManager getDiscordNews() { return discordNews; }
    public AccountManager getAccounts() { return accounts; }
    public PreloginManager getPrelogin() { return prelogin; }
    public ResourcePackManager getResourcePack() { return resourcePack; }

    public FriendsManager getFriends() { return friends; }
    public MessageManager getMessages() { return messages; }
    public ActivityTracker getActivity() { return activity; }
    public ScreenshotManager getScreenshots() { return screenshots; }

    private final Map<UUID, Long> joinTimes = new HashMap<>();
    private final Map<UUID, Long> totalPlayTime = new HashMap<>();

    @Override
    public void onEnable() {
        int port = 30795;

        friends = new FriendsManager(getDataFolder());
        messages = new MessageManager(getDataFolder());
        screenshots = new ScreenshotManager(getDataFolder());

        // --- Аккаунты + выбор хранилища ---
        saveDefaultConfig();
        reloadConfig();
        String storageType = getConfig().getString("storage.type", "json").toLowerCase();
        accountStorage = null;
        if ("mysql".equals(storageType)) {
            try {
                String host  = getConfig().getString("storage.mysql.host", "localhost");
                int    mport = getConfig().getInt("storage.mysql.port", 3306);
                String db    = getConfig().getString("storage.mysql.database", "purple");
                String user  = getConfig().getString("storage.mysql.user", "root");
                String pw    = getConfig().getString("storage.mysql.password", "");
                String extra = getConfig().getString("storage.mysql.extra", "?useSSL=false&serverTimezone=UTC");
                String url = "jdbc:mysql://" + host + ":" + mport + "/" + db + (extra == null ? "" : extra);
                accountStorage = new MysqlAccountStorage(url, user, pw, getLogger());
                getLogger().info("Аккаунты: MySQL (" + host + ":" + mport + "/" + db + ")");
            } catch (Exception ex) {
                getLogger().severe("Не удалось подключиться к MySQL: " + ex.getMessage() + " — откатываюсь на JSON");
                accountStorage = new JsonAccountStorage(getDataFolder());
            }
        } else {
            accountStorage = new JsonAccountStorage(getDataFolder());
            getLogger().info("Аккаунты: JSON (accounts.json)");
        }
        accounts = new AccountManager(accountStorage);
        prelogin = new PreloginManager();

        authListener = new AuthListener(this, accounts, prelogin);

        // --- Обязательный ресурспак ---
        String packUrl = getConfig().getString("resourcepack.url",
                "https://github.com/xploitdota-arch/1234/releases/download/sss/pack.3.zip");
        String serveUrl = getConfig().getString("resourcepack.serve-url",
                "http://185.9.145.151:30795/api/purple/pack.zip");
        boolean packEnabled = getConfig().getBoolean("resourcepack.enabled", true);
        if (packEnabled) {
            resourcePack = new ResourcePackManager(this, packUrl, serveUrl);
            resourcePackListener = new ResourcePackListener(this);
            // Скачиваем асинхронно при старте
            resourcePack.prepareAsync().thenRun(() -> {
                if (resourcePack.isReady()) {
                    getLogger().info("ResourcePack готов к раздаче (" + serveUrl + ")");
                } else {
                    getLogger().severe("ResourcePack НЕ готов — игроки будут заходить без него (это ошибка!)");
                }
            });
        }

        activity = new ActivityTracker(this);
        activity.start();
        glow = new GlowManager(this);
        friendTags = new FriendTagManager(this);
        friendTags.start();
        discordNews = new DiscordNewsManager(this);
        discordNews.start();

        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(authListener, this);
        if (resourcePackListener != null) {
            getServer().getPluginManager().registerEvents(resourcePackListener, this);
        }
        if (getCommand("friend") != null) {
            getCommand("friend").setExecutor(new FriendCommand(this, friends));
        }
        if (getCommand("msg") != null) {
            getCommand("msg").setExecutor(new MsgCommand(this, friends, messages));
        }
        if (getCommand("afk") != null) {
            getCommand("afk").setExecutor(new AfkCommand(this));
        }
        if (getCommand("am") != null) {
            getCommand("am").setExecutor(authListener);
        }
        if (getCommand("login") != null) {
            getCommand("login").setExecutor(authListener);
        }
        if (getCommand("register") != null) {
            getCommand("register").setExecutor(authListener);
        }
        if (getCommand("purplereload") != null) {
            getCommand("purplereload").setExecutor((sender, cmd, lbl, args) -> {
                if (!sender.hasPermission("purple.admin") && sender.isOp() == false) {
                    sender.sendMessage("§cНет прав.");
                    return true;
                }
                sender.sendMessage("§dPurple: перезагрузка...");
                try { onDisable(); } catch (Exception ignored) {}
                try { onEnable(); sender.sendMessage("§a✓ Покрашен и перезапущен."); }
                catch (Exception e) { sender.sendMessage("§cОшибка: " + e.getMessage()); }
                return true;
            });
        }
        if (getCommand("purplepack") != null) {
            getCommand("purplepack").setExecutor((sender, cmd, lbl, args) -> {
                if (!sender.hasPermission("purple.admin") && !sender.isOp()) {
                    sender.sendMessage("§cНет прав.");
                    return true;
                }
                if (args.length == 0 || args[0].equalsIgnoreCase("info")) {
                    if (resourcePack == null) { sender.sendMessage("§eResourcePack отключён в config.yml"); return true; }
                    sender.sendMessage("§d=== ResourcePack ===");
                    sender.sendMessage("§7URL: §f" + resourcePack.getUrl());
                    sender.sendMessage("§7SHA-1: §f" + (resourcePack.getSha1() == null ? "§c<не готов>" : resourcePack.getSha1()));
                    sender.sendMessage("§7Готов: " + (resourcePack.isReady() ? "§a✓" : "§c✘"));
                    return true;
                }
                if (args[0].equalsIgnoreCase("reload") || args[0].equalsIgnoreCase("redownload")) {
                    if (resourcePack == null) { sender.sendMessage("§cResourcePack отключён"); return true; }
                    sender.sendMessage("§dПересборка кэша ресурспака...");
                    resourcePack.forceReprepareAsync().thenRun(() -> {
                        Bukkit.getScheduler().runTask(this, () -> {
                            if (resourcePack.isReady()) {
                                sender.sendMessage("§a✓ Готово, SHA-1=" + resourcePack.getSha1());
                                // Раздаём всем онлайн заново
                                for (Player p : Bukkit.getOnlinePlayers()) {
                                    if (resourcePackListener != null) resourcePackListener.resetFor(p.getUniqueId());
                                    resourcePack.applyTo(p);
                                }
                            } else {
                                sender.sendMessage("§c✘ Не удалось скачать (см. логи)");
                            }
                        });
                    });
                    return true;
                }
                if (args[0].equalsIgnoreCase("apply")) {
                    if (resourcePack == null || !resourcePack.isReady()) { sender.sendMessage("§cПак не готов"); return true; }
                    int count = 0;
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (resourcePackListener != null) resourcePackListener.resetFor(p.getUniqueId());
                        if (resourcePack.applyTo(p)) count++;
                    }
                    sender.sendMessage("§aОтправлено " + count + " игрокам");
                    return true;
                }
                sender.sendMessage("§7Использование: §f/purplepack <info|reload|apply>");
                return true;
            });
        }

        // Если предыдущая инстанция не успела освободить порт — попробуем подождать
        try {
            server = createHttpServerWithRetry(port, 3);

            // === Статус сервера ===
            server.createContext("/api/purple/status", this::handleStatus);

            // === Друзья ===
            server.createContext("/api/purple/friends",         this::handleFriendsList);       // GET ?player=Nick
            server.createContext("/api/purple/friends/request", this::handleFriendsRequest);    // POST {from,to}
            server.createContext("/api/purple/friends/accept",  this::handleFriendsAccept);     // POST {player,from}
            server.createContext("/api/purple/friends/deny",    this::handleFriendsDeny);       // POST {player,from}
            server.createContext("/api/purple/friends/remove",  this::handleFriendsRemove);     // POST {player,other}
            server.createContext("/api/purple/friends/ignore",   this::handleFriendsIgnore);   // POST {player,other}
            server.createContext("/api/purple/friends/unignore", this::handleFriendsUnignore); // POST {player,other}
            server.createContext("/api/purple/friends/ignored",  this::handleFriendsIgnored);  // GET ?player=

            // === Сообщения ===
            server.createContext("/api/purple/messages",        this::handleMessagesList);      // GET ?player=&with=[&after=]
            server.createContext("/api/purple/messages/send",   this::handleMessagesSend);      // POST {from,to,text}
            server.createContext("/api/purple/messages/read",   this::handleMessagesRead);      // POST {player,with}
            server.createContext("/api/purple/messages/unread", this::handleMessagesUnread);    // GET ?player=

            // === Скриншоты ===
            server.createContext("/api/purple/screenshots",        this::handleScreenshotsList);   // GET ?player=  | ?public=1 | ?with=Other
            server.createContext("/api/purple/screenshots/upload", this::handleScreenshotUpload);  // POST {owner,to|public,caption,data(base64)}
            server.createContext("/api/purple/screenshots/file/",  this::handleScreenshotFile);    // GET .../file/<id>
            server.createContext("/api/purple/screenshots/delete", this::handleScreenshotDelete);  // POST {id, requester}

            // === Новости из Discord ===
            server.createContext("/api/purple/news", this::handleNews);  // GET

            // === Ресурспак — собственная раздача (без GitHub-редиректов) ===
            server.createContext("/api/purple/pack.zip", this::handlePackDownload);

            // === Аккаунты ===
            server.createContext("/api/purple/auth/register", this::handleAuthRegister); // POST {nick,password}
            server.createContext("/api/purple/auth/login",    this::handleAuthLogin);    // POST {nick,password}
            server.createContext("/api/purple/auth/check",    this::handleAuthCheck);    // POST {nick,token}
            server.createContext("/api/purple/auth/logout",   this::handleAuthLogout);   // POST {token}
            server.createContext("/api/purple/auth/exists",   this::handleAuthExists);   // GET ?nick=
            server.createContext("/api/purple/auth/prelogin", this::handleAuthPrelogin); // POST {nick,token}

            server.start();

            // === WebSocket-сервер для пушей ===
            wsServer = startWebSocketWithRetry(30796, 3);

            // Сохраняем статистику и friends каждые 5 минут
            BukkitRunnable saveRunnable = new BukkitRunnable() {
                @Override public void run() {
                    savePlayTime();
                    if (friends != null) friends.save();
                    if (messages != null) messages.save();
                }
            };
            saveTask = saveRunnable.runTaskTimer(this, 6000L, 6000L);

            // Применить glow у уже онлайн игроков (после reload)
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (glow != null) glow.refreshAll(); if (friendTags != null) friendTags.refreshAll();
            }, 20L);

            getLogger().info("Purple Status API запущен на порту " + port);
        } catch (IOException e) {
            getLogger().severe("Не удалось запустить HTTP-сервер: " + e.getMessage());
        }
    }

    private HttpServer createHttpServerWithRetry(int port, int attempts) throws IOException {
        IOException last = null;
        for (int i = 0; i < attempts; i++) {
            try {
                return HttpServer.create(new InetSocketAddress(port), 0);
            } catch (IOException e) {
                last = e;
                getLogger().warning("HTTP-порт " + port + " занят, попытка " + (i+1) + "/" + attempts + "...");
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            }
        }
        throw last != null ? last : new IOException("cannot bind " + port);
    }

    private PurpleWebSocket startWebSocketWithRetry(int port, int attempts) {
        for (int i = 0; i < attempts; i++) {
            try {
                PurpleWebSocket ws = new PurpleWebSocket(port);
                ws.start();
                getLogger().info("Purple WebSocket запущен на порту " + port);
                return ws;
            } catch (Exception we) {
                getLogger().warning("WS-порт " + port + " занят (" + we.getMessage() + "), попытка " + (i+1) + "/" + attempts + "...");
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            }
        }
        getLogger().warning("Не удалось запустить WebSocket после " + attempts + " попыток");
        return null;
    }

    // =========================================================
    //                       СОБЫТИЯ
    // =========================================================

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        joinTimes.put(p.getUniqueId(), System.currentTimeMillis());
        friends.rememberDisplay(p.getName());

        // Ресурспак — применяем с задержкой 3 сек чтобы клиент успел полностью загрузить мир
        if (resourcePack != null && resourcePack.isReady()) {
            if (resourcePackListener != null) resourcePackListener.resetFor(p.getUniqueId());
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (p.isOnline()) resourcePack.applyTo(p);
            }, 60L);
        }

        // Glow + теги «Друг»: обновим всё с задержкой
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (glow != null) glow.refreshAll(); if (friendTags != null) friendTags.refreshAll();
            if (friendTags != null) friendTags.refreshAll();
        }, 20L);

        // WS-уведомления друзьям о заходе
        for (String fKey : friends.getFriends(p.getName())) {
            wsSendTo(friends.display(fKey), new JSONObject()
                    .put("type", "friend_online")
                    .put("name", p.getName()));
        }

        // Доставляем все pending-заявки, накопившиеся пока он был офлайн
        Map<String, Long> incoming = friends.getIncoming(p.getName());
        if (!incoming.isEmpty()) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                p.sendMessage("§dУ тебя §f" + incoming.size() + "§d входящих заявок в друзья:");
                for (String fromKey : incoming.keySet()) {
                    FriendCommand.sendRequestPrompt(p, friends.display(fromKey));
                }
            }, 40L); // через 2 секунды после захода
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        UUID uuid = p.getUniqueId();
        if (joinTimes.containsKey(uuid)) {
            long time = System.currentTimeMillis() - joinTimes.get(uuid);
            totalPlayTime.put(uuid, totalPlayTime.getOrDefault(uuid, 0L) + time);
            joinTimes.remove(uuid);
        }
        // WS-уведомления друзьям об уходе
        for (String fKey : friends.getFriends(p.getName())) {
            wsSendTo(friends.display(fKey), new JSONObject()
                    .put("type", "friend_offline")
                    .put("name", p.getName()));
        }
        // Перерасчёт glow + удалить тег вышедшего
        if (friendTags != null) friendTags.removeTag(p);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (glow != null) glow.refreshAll(); if (friendTags != null) friendTags.refreshAll();
            if (friendTags != null) friendTags.refreshAll();
        }, 5L);
    }

    private long getPlayTime(UUID uuid) {
        long total = totalPlayTime.getOrDefault(uuid, 0L);
        if (joinTimes.containsKey(uuid)) total += System.currentTimeMillis() - joinTimes.get(uuid);
        return total / (1000 * 60); // в минутах
    }

    private void savePlayTime() { /* TODO: persistence */ }

    @Override
    public void onDisable() {
        // Снимаем glowing у всех чтобы не остался после reload
        try {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.isGlowing()) p.setGlowing(false);
            }
        } catch (Exception ignored) {}

        // Убираем теги «Друг»
        try { if (friendTags != null) friendTags.stop(); } catch (Exception ignored) {}

        // Останавливаем Discord News
        try { if (discordNews != null) discordNews.stop(); } catch (Exception ignored) {}

        // Сохраняем данные
        try { if (friends != null) friends.save(); } catch (Exception ignored) {}
        try { if (messages != null) messages.save(); } catch (Exception ignored) {}
        try { if (screenshots != null) screenshots.saveMeta(); } catch (Exception ignored) {}
        try { if (accountStorage != null) accountStorage.close(); } catch (Exception ignored) {}

        // Отменяем задачи
        try { if (saveTask != null) saveTask.cancel(); } catch (Exception ignored) {}
        try { Bukkit.getScheduler().cancelTasks(this); } catch (Exception ignored) {}

        // Отписываем listeners
        try { org.bukkit.event.HandlerList.unregisterAll((org.bukkit.plugin.Plugin) this); } catch (Exception ignored) {}

        // Останавливаем HTTP (поток + ждём)
        if (server != null) {
            try { server.stop(0); } catch (Exception ignored) {}
            server = null;
        }

        // Останавливаем WS (стоп блокирующий)
        if (wsServer != null) {
            try { wsServer.stop(1000); } catch (Exception ignored) {}
            wsServer = null;
        }

        activity = null;
        friendTags = null;
        discordNews = null;
        // friends/messages/screenshots оставляем — они переинициализируются в onEnable
    }

    // ---------- WS helpers ----------
    void broadcastWs(JSONObject json) { if (wsServer != null) wsServer.broadcast(json); }
    void wsSendTo(String nick, JSONObject json) { if (wsServer != null) wsServer.sendTo(nick, json); }

    static JSONObject wsMessageEvent(MessageManager.Message m) {
        return new JSONObject().put("type", "message").put("message", m.toJson());
    }

    // =========================================================
    //                    HTTP-ХЕНДЛЕРЫ
    // =========================================================

    private void handleStatus(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;

        JSONObject json = new JSONObject();
        json.put("online", true);
        json.put("version", "1.21.4");
        json.put("ping", 25);

        JSONObject players = new JSONObject();
        players.put("online", getServer().getOnlinePlayers().size());
        players.put("max", getServer().getMaxPlayers());

        List<JSONObject> playerList = new ArrayList<>();
        for (Player p : getServer().getOnlinePlayers()) {
            JSONObject pl = new JSONObject();
            pl.put("name", p.getName());
            pl.put("playtime", getPlayTime(p.getUniqueId()));
            pl.put("status", activity != null ? ActivityTracker.statusLabel(activity.getStatus(p)) : "playing");
            playerList.add(pl);
        }
        players.put("list", playerList);
        json.put("players", players);
        json.put("motd", getServer().getMotd() != null ? getServer().getMotd() : "");

        sendJson(exchange, 200, json);
    }

    /** GET /api/purple/friends?player=Nick → {friends:[{name,online,playtime}], incoming:[{name,sentAt}]} */
    private void handleFriendsList(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;

        Map<String, String> q = parseQuery(exchange.getRequestURI());
        String player = q.get("player");
        if (player == null || player.isEmpty()) { sendError(exchange, 400, "player required"); return; }
        friends.rememberDisplay(player);

        JSONArray fr = new JSONArray();
        for (String fKey : friends.getFriends(player)) {
            JSONObject o = new JSONObject();
            String displayName = friends.display(fKey);
            o.put("name", displayName);
            Player online = Bukkit.getPlayerExact(displayName);
            o.put("online", online != null);
            if (online != null) {
                o.put("playtime", getPlayTime(online.getUniqueId()));
                o.put("status", activity != null ? ActivityTracker.statusLabel(activity.getStatus(online)) : "playing");
            } else {
                o.put("playtime", 0);
                o.put("status", "offline");
            }
            fr.put(o);
        }

        JSONArray inc = new JSONArray();
        for (Map.Entry<String, Long> e : friends.getIncoming(player).entrySet()) {
            JSONObject o = new JSONObject();
            o.put("name", friends.display(e.getKey()));
            o.put("sentAt", e.getValue());
            inc.put(o);
        }

        JSONObject out = new JSONObject();
        out.put("friends", fr);
        out.put("incoming", inc);
        sendJson(exchange, 200, out);
    }

    /** POST /api/purple/friends/request {from, to} */
    private void handleFriendsRequest(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String from = body.optString("from", "");
        String to   = body.optString("to", "");
        if (from.isEmpty() || to.isEmpty()) { sendError(exchange, 400, "from/to required"); return; }
        if (!requireAuth(exchange, body, from)) return;

        FriendsManager.Result r = friends.request(from, to);
        JSONObject resp = new JSONObject().put("result", r.name().toLowerCase());

        if (r == FriendsManager.Result.OK) {
            // Если получатель онлайн — сразу шлём ему сообщение в чат
            Bukkit.getScheduler().runTask(this, () -> {
                Player target = Bukkit.getPlayerExact(to);
                if (target != null) FriendCommand.sendRequestPrompt(target, from);
                // Уведомим самого отправителя, если он тоже на сервере
                Player sender = Bukkit.getPlayerExact(from);
                if (sender != null) sender.sendMessage("§aЗаявка в друзья отправлена §f" + to);
            });
            resp.put("delivered", Bukkit.getPlayerExact(to) != null);
            wsSendTo(to, new JSONObject().put("type", "friend_request").put("from", from));
        }
        sendJson(exchange, 200, resp);
    }

    private void handleFriendsAccept(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String player = body.optString("player", "");
        String from   = body.optString("from", "");
        FriendsManager.Result r = friends.accept(player, from);
        if (r == FriendsManager.Result.OK) {
            Bukkit.getScheduler().runTask(this, () -> {
                Player other = Bukkit.getPlayerExact(from);
                if (other != null) other.sendMessage("§a" + player + " принял твою заявку в друзья!");
                if (glow != null) glow.refreshAll(); if (friendTags != null) friendTags.refreshAll();
            });
            wsSendTo(from, new JSONObject().put("type", "friend_accept").put("from", player));
            wsSendTo(player, new JSONObject().put("type", "friend_accept").put("from", from));
        }
        sendJson(exchange, 200, new JSONObject().put("result", r.name().toLowerCase()));
    }

    private void handleFriendsDeny(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        FriendsManager.Result r = friends.deny(body.optString("player",""), body.optString("from",""));
        sendJson(exchange, 200, new JSONObject().put("result", r.name().toLowerCase()));
    }

    private void handleFriendsRemove(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        FriendsManager.Result r = friends.remove(body.optString("player",""), body.optString("other",""));
        if (r == FriendsManager.Result.OK) {
            Bukkit.getScheduler().runTask(this, () -> { if (glow != null) glow.refreshAll(); if (friendTags != null) friendTags.refreshAll(); });
        }
        sendJson(exchange, 200, new JSONObject().put("result", r.name().toLowerCase()));
    }

    private void handleFriendsIgnore(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        FriendsManager.Result r = friends.ignore(body.optString("player",""), body.optString("other",""));
        if (r == FriendsManager.Result.OK) {
            Bukkit.getScheduler().runTask(this, () -> { if (glow != null) glow.refreshAll(); if (friendTags != null) friendTags.refreshAll(); });
        }
        sendJson(exchange, 200, new JSONObject().put("result", r.name().toLowerCase()));
    }

    private void handleFriendsUnignore(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        FriendsManager.Result r = friends.unignore(body.optString("player",""), body.optString("other",""));
        sendJson(exchange, 200, new JSONObject().put("result", r.name().toLowerCase()));
    }

    private void handleFriendsIgnored(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        Map<String, String> q = parseQuery(exchange.getRequestURI());
        String player = q.get("player");
        if (player == null || player.isEmpty()) { sendError(exchange, 400, "player required"); return; }
        JSONArray arr = new JSONArray();
        for (String k : friends.getIgnored(player)) arr.put(friends.display(k));
        sendJson(exchange, 200, new JSONObject().put("ignored", arr));
    }

    // =========================================================
    //                    СООБЩЕНИЯ
    // =========================================================

    /** GET /api/purple/messages?player=Nick&with=Other&after=0 */
    private void handleMessagesList(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        Map<String, String> q = parseQuery(exchange.getRequestURI());
        String player = q.get("player");
        String with   = q.get("with");
        long after = 0;
        try { after = Long.parseLong(q.getOrDefault("after", "0")); } catch (Exception ignored) {}
        if (player == null || with == null || player.isEmpty() || with.isEmpty()) {
            sendError(exchange, 400, "player and with required"); return;
        }
        JSONArray arr = new JSONArray();
        for (MessageManager.Message m : messages.getConversation(player, with, after)) arr.put(m.toJson());
        sendJson(exchange, 200, new JSONObject().put("messages", arr));
    }

    /** POST /api/purple/messages/send {from, to, text} */
    private void handleMessagesSend(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String from = body.optString("from", "");
        String to   = body.optString("to", "");
        String text = body.optString("text", "").trim();
        if (from.isEmpty() || to.isEmpty() || text.isEmpty()) { sendError(exchange, 400, "from/to/text required"); return; }
        if (!requireAuth(exchange, body, from)) return;

        if (friends.isIgnored(from, to)) { sendError(exchange, 403, "you_ignored_him"); return; }
        if (!friends.areFriends(from, to)) { sendError(exchange, 403, "not_friends"); return; }
        if (text.length() > 500) text = text.substring(0, 500);

        // если получатель ИГНОРИТ отправителя — сохраняем, но НЕ доставляем в чат
        boolean blocked = friends.isIgnored(to, from);

        MessageManager.Message m = messages.send(from, to, text);

        final String finalText = text;
        if (!blocked) {
            Bukkit.getScheduler().runTask(this, () -> {
                Player target = Bukkit.getPlayerExact(to);
                if (target != null) MsgCommand.sendIncoming(target, from, finalText);
            });
            // WS-пуш — получателю и отправителю (эхо)
            JSONObject ev = wsMessageEvent(m);
            wsSendTo(to, ev);
            wsSendTo(from, ev);
        }

        JSONObject resp = new JSONObject().put("result", "ok").put("message", m.toJson());
        resp.put("delivered", Bukkit.getPlayerExact(to) != null);
        sendJson(exchange, 200, resp);
    }

    /** POST /api/purple/messages/read {player, with} */
    private void handleMessagesRead(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String player = body.optString("player", "");
        String with   = body.optString("with", "");
        if (player.isEmpty() || with.isEmpty()) { sendError(exchange, 400, "player/with required"); return; }
        messages.markRead(player, with);
        sendJson(exchange, 200, new JSONObject().put("result", "ok"));
    }

    /** GET /api/purple/messages/unread?player=Nick → {unread:{peer:count}, total:N} */
    private void handleMessagesUnread(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        Map<String, String> q = parseQuery(exchange.getRequestURI());
        String player = q.get("player");
        if (player == null || player.isEmpty()) { sendError(exchange, 400, "player required"); return; }
        Map<String, Integer> map = messages.unreadByPeer(player);
        JSONObject byPeer = new JSONObject();
        int total = 0;
        for (Map.Entry<String, Integer> e : map.entrySet()) { byPeer.put(e.getKey(), e.getValue()); total += e.getValue(); }
        sendJson(exchange, 200, new JSONObject().put("unread", byPeer).put("total", total));
    }

    // =========================================================
    //                     СКРИНШОТЫ
    // =========================================================

    /** GET /api/purple/screenshots?player=Nick           — всё видимое игроку
     *  GET /api/purple/screenshots?public=1[&limit=50]   — публичная галерея
     *  GET /api/purple/screenshots?player=A&with=B       — личные между A и B
     */
    private void handleScreenshotsList(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        Map<String, String> q = parseQuery(exchange.getRequestURI());
        JSONArray arr = new JSONArray();
        if ("1".equals(q.get("public")) || "true".equalsIgnoreCase(q.get("public"))) {
            int limit = 100;
            try { limit = Integer.parseInt(q.getOrDefault("limit", "100")); } catch (Exception ignored) {}
            for (ScreenshotManager.Screenshot s : screenshots.publicGallery(limit)) arr.put(s.toJson());
        } else if (q.get("player") != null && q.get("with") != null) {
            for (ScreenshotManager.Screenshot s : screenshots.betweenUsers(q.get("player"), q.get("with"))) arr.put(s.toJson());
        } else if (q.get("player") != null) {
            for (ScreenshotManager.Screenshot s : screenshots.visibleTo(q.get("player"))) arr.put(s.toJson());
        } else {
            sendError(exchange, 400, "player or public required"); return;
        }
        sendJson(exchange, 200, new JSONObject().put("screenshots", arr));
    }

    /** POST /api/purple/screenshots/upload
     *  body: { owner, to?, public?, caption?, width?, height?, data (base64) }
     */
    private void handleScreenshotUpload(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) { sendError(exchange, 405, "method"); return; }
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String owner = body.optString("owner", "").trim();
        String to    = body.optString("to", "").trim();
        boolean isPublic = body.optBoolean("public", false);
        String caption = body.optString("caption", "");
        int width  = body.optInt("width", 0);
        int height = body.optInt("height", 0);
        String dataB64 = body.optString("data", "");

        if (owner.isEmpty()) { sendError(exchange, 400, "owner required"); return; }
        if (dataB64.isEmpty()) { sendError(exchange, 400, "data required"); return; }
        if (!isPublic && to.isEmpty()) { sendError(exchange, 400, "to or public required"); return; }
        if (!isPublic && !friends.areFriends(owner, to)) { sendError(exchange, 403, "not_friends"); return; }
        if (!isPublic && friends.isIgnored(to, owner)) { sendError(exchange, 403, "ignored"); return; }

        byte[] png;
        try {
            // удаляем data:image/png;base64, если есть
            int comma = dataB64.indexOf(',');
            if (comma >= 0 && comma < 64) dataB64 = dataB64.substring(comma + 1);
            png = Base64.getDecoder().decode(dataB64.replaceAll("\\s", ""));
        } catch (Exception e) { sendError(exchange, 400, "invalid base64"); return; }

        try {
            ScreenshotManager.Screenshot s = screenshots.save(owner, isPublic ? null : to, isPublic, png, caption, width, height);
            if (s == null) { sendError(exchange, 500, "save_failed"); return; }

            // Уведомления через WS и в чат
            if (!isPublic && to != null && !to.isEmpty()) {
                wsSendTo(to, new JSONObject().put("type", "screenshot").put("screenshot", s.toJson()));
                wsSendTo(owner, new JSONObject().put("type", "screenshot").put("screenshot", s.toJson()));
                Bukkit.getScheduler().runTask(this, () -> {
                    Player target = Bukkit.getPlayerExact(to);
                    if (target != null) target.sendMessage("§d📷 §f" + owner + " §dприслал тебе скриншот. Открой лаунчер чтобы посмотреть.");
                });
            } else if (isPublic) {
                JSONObject ev = new JSONObject().put("type", "screenshot").put("screenshot", s.toJson());
                if (wsServer != null) wsServer.broadcast(ev);
            }

            sendJson(exchange, 200, new JSONObject().put("result", "ok").put("screenshot", s.toJson()));
        } catch (IOException ioe) {
            sendError(exchange, 413, ioe.getMessage()); // too_large / not_png
        }
    }

    /** GET /api/purple/screenshots/file/<id> — отдаёт PNG. */
    private void handleScreenshotFile(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        String path = exchange.getRequestURI().getPath();
        int idx = path.lastIndexOf('/');
        String id = idx >= 0 ? path.substring(idx + 1) : "";
        if (id.isEmpty()) { sendError(exchange, 400, "id required"); return; }
        byte[] data = screenshots.readFile(id);
        if (data == null) { sendError(exchange, 404, "not_found"); return; }
        exchange.getResponseHeaders().set("Content-Type", "image/png");
        exchange.getResponseHeaders().set("Cache-Control", "public, max-age=86400");
        exchange.sendResponseHeaders(200, data.length);
        try (OutputStream os = exchange.getResponseBody()) { os.write(data); }
    }

    /** POST /api/purple/screenshots/delete  { id, requester } */
    private void handleScreenshotDelete(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String id = body.optString("id", "");
        String requester = body.optString("requester", "");
        boolean ok = screenshots.delete(id, requester);
        sendJson(exchange, ok ? 200 : 403, new JSONObject().put("result", ok ? "ok" : "forbidden"));
    }

    // =========================================================
    //                       АККАУНТЫ
    // =========================================================

    private void handleAuthRegister(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String nick = body.optString("nick", "").trim();
        String pw   = body.optString("password", "");
        Object[] r = accounts.register(nick, pw);
        AccountManager.Result code = (AccountManager.Result) r[0];
        JSONObject out = new JSONObject().put("result", code.name().toLowerCase());
        if (code == AccountManager.Result.OK) out.put("token", (String) r[1]);
        sendJson(exchange, 200, out);
    }

    private void handleAuthLogin(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String nick = body.optString("nick", "").trim();
        String pw   = body.optString("password", "");
        Object[] r = accounts.login(nick, pw);
        AccountManager.Result code = (AccountManager.Result) r[0];
        JSONObject out = new JSONObject().put("result", code.name().toLowerCase());
        if (code == AccountManager.Result.OK) out.put("token", (String) r[1]);
        sendJson(exchange, 200, out);
    }

    private void handleAuthCheck(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String nick = body.optString("nick", "");
        String tok  = body.optString("token", "");
        boolean ok = accounts.validateToken(nick, tok);
        sendJson(exchange, 200, new JSONObject().put("valid", ok));
    }

    private void handleAuthLogout(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        accounts.logout(body.optString("token", ""));
        sendJson(exchange, 200, new JSONObject().put("result", "ok"));
    }

    private void handleAuthExists(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        Map<String, String> q = parseQuery(exchange.getRequestURI());
        String nick = q.get("nick");
        sendJson(exchange, 200, new JSONObject()
                .put("exists", nick != null && accounts.isRegistered(nick)));
    }

    /**
     * POST /api/purple/auth/prelogin {nick, token}
     * Лаунчер шлёт перед запуском игры. Если token валидный — сервер запомнит маркер,
     * и при заходе игрока в Minecraft AuthListener авто-авторизует его.
     */
    private void handleAuthPrelogin(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject body = readJsonBody(exchange);
        if (body == null) { sendError(exchange, 400, "invalid body"); return; }
        String nick = body.optString("nick", "").trim();
        String tok  = body.optString("token", "");
        if (nick.isEmpty()) { sendError(exchange, 400, "nick required"); return; }
        if (!accounts.isRegistered(nick)) {
            getLogger().info("[Prelogin] " + nick + " ещё не зарегистрирован — игра попросит /am reg");
            sendJson(exchange, 200, new JSONObject().put("result", "not_registered"));
            return;
        }
        if (!accounts.validateToken(nick, tok)) {
            getLogger().warning("[Prelogin] " + nick + " — НЕВЕРНЫЙ ТОКЕН (token=" + (tok.isEmpty() ? "<empty>" : tok.substring(0, Math.min(8, tok.length())) + "...") + ")");
            sendError(exchange, 401, "invalid token");
            return;
        }
        prelogin.mark(nick);
        getLogger().info("[Prelogin] ✓ маркер для " + nick + " (действует 5 мин)");
        sendJson(exchange, 200, new JSONObject().put("result", "ok"));
    }

    // =========================================================
    //                     РЕСУРСПАК
    // =========================================================

    /** GET /api/purple/pack.zip — отдаёт кэшированный ZIP клиентам Minecraft. */
    private void handlePackDownload(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        if (resourcePack == null || !resourcePack.isReady()) {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
            return;
        }
        java.io.File file = resourcePack.getCacheFile();
        if (!file.exists()) {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "application/zip");
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"pack.zip\"");
        exchange.getResponseHeaders().set("Cache-Control", "public, max-age=3600");
        if (resourcePack.getSha1() != null) {
            exchange.getResponseHeaders().set("ETag", "\"" + resourcePack.getSha1() + "\"");
        }
        exchange.sendResponseHeaders(200, file.length());
        try (OutputStream os = exchange.getResponseBody();
             java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = fis.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    // =========================================================
    //                       НОВОСТИ
    // =========================================================

    /** GET /api/purple/news → {enabled, messages:[...]} */
    private void handleNews(HttpExchange exchange) throws IOException {
        if (handleCors(exchange)) return;
        JSONObject out = new JSONObject();
        if (discordNews == null) {
            out.put("enabled", false);
            out.put("messages", new JSONArray());
        } else {
            out.put("enabled", discordNews.isEnabled());
            out.put("messages", discordNews.getCache());
        }
        sendJson(exchange, 200, out);
    }

    // =========================================================
    //                       УТИЛИТЫ
    // =========================================================

    /**
     * Проверяет что в body есть валидный token для указанного ника.
     * Если ник НЕ зарегистрирован — пропускает (для обратной совместимости со старыми клиентами).
     * Если зарегистрирован — требует валидный token. При невалидном шлёт 401 и возвращает false.
     */
    private boolean requireAuth(HttpExchange ex, JSONObject body, String nick) throws IOException {
        if (accounts == null) return true;
        if (!accounts.isRegistered(nick)) return true; // незарегистрированный — без проверки
        String token = body.optString("token", "");
        if (accounts.validateToken(nick, token)) return true;
        sendError(ex, 401, "unauthorized");
        return false;
    }

    /** Возвращает true, если запрос был OPTIONS (preflight) и уже обработан. */
    private boolean handleCors(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().add("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        ex.getResponseHeaders().add("Access-Control-Allow-Headers", "Content-Type");
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return true;
        }
        return false;
    }

    private JSONObject readJsonBody(HttpExchange ex) {
        try (InputStream is = ex.getRequestBody()) {
            byte[] buf = is.readAllBytes();
            if (buf.length == 0) return new JSONObject();
            return new JSONObject(new String(buf, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, String> parseQuery(URI uri) {
        Map<String, String> map = new HashMap<>();
        String q = uri.getRawQuery();
        if (q == null || q.isEmpty()) return map;
        for (String pair : q.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                try {
                    String k = java.net.URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                    String v = java.net.URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                    map.put(k, v);
                } catch (Exception ignored) {}
            }
        }
        return map;
    }

    private void sendJson(HttpExchange ex, int code, JSONObject json) throws IOException {
        byte[] resp = json.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.sendResponseHeaders(code, resp.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(resp); }
    }

    private void sendError(HttpExchange ex, int code, String msg) throws IOException {
        sendJson(ex, code, new JSONObject().put("error", msg));
    }
}
