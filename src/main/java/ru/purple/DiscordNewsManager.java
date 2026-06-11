package ru.purple;

import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;
import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Тянет последние сообщения из Discord-канала через REST API раз в N секунд.
 * Кэширует, отдаёт через /api/purple/news, пушит новые через WebSocket.
 *
 * Настройки берутся из config.yml:
 *   discord:
 *     token: "BOT_TOKEN"
 *     news-channel-id: "1234567890"
 *     poll-interval-seconds: 60
 *     message-limit: 20
 */
public class DiscordNewsManager {

    private final PurpleStatusPlugin plugin;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private String token;
    private String channelId;
    private int intervalSec;
    private int limit;
    private boolean enabled;

    /** Последние сообщения, отсортированы от новых к старым. */
    private volatile JSONArray cache = new JSONArray();
    private volatile String lastSeenId = null;

    private BukkitTask task;

    public DiscordNewsManager(PurpleStatusPlugin plugin) { this.plugin = plugin; }

    public void start() {
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
        token        = plugin.getConfig().getString("discord.token", "");
        channelId    = plugin.getConfig().getString("discord.news-channel-id", "");
        intervalSec  = plugin.getConfig().getInt("discord.poll-interval-seconds", 60);
        limit        = plugin.getConfig().getInt("discord.message-limit", 20);
        enabled      = token != null && !token.isEmpty() && !token.startsWith("PUT_")
                    && channelId != null && !channelId.isEmpty() && !channelId.startsWith("PUT_");

        if (!enabled) {
            plugin.getLogger().info("Discord News отключён (нет token/channel-id в config.yml)");
            return;
        }
        plugin.getLogger().info("Discord News включён, канал " + channelId + ", опрос каждые " + intervalSec + " сек");

        // Первый запрос сразу + периодический
        task = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::poll, 40L, intervalSec * 20L);
    }

    public void stop() {
        if (task != null) { try { task.cancel(); } catch (Exception ignored) {} task = null; }
    }

    public JSONArray getCache() { return cache; }
    public boolean isEnabled()  { return enabled; }

    private void poll() {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(new URI("https://discord.com/api/v10/channels/" + channelId + "/messages?limit=" + Math.min(100, limit)))
                    .header("Authorization", "Bot " + token)
                    .header("User-Agent", "PurpleStatusBot/1.1")
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 401) {
                plugin.getLogger().warning("Discord: неверный токен (401). Проверь discord.token в config.yml");
                return;
            }
            if (res.statusCode() == 403) {
                plugin.getLogger().warning("Discord: нет прав на канал " + channelId + ". Дай боту View Channel + Read Message History.");
                return;
            }
            if (res.statusCode() == 404) {
                plugin.getLogger().warning("Discord: канал " + channelId + " не найден.");
                return;
            }
            if (res.statusCode() != 200) {
                plugin.getLogger().warning("Discord API HTTP " + res.statusCode() + ": " + (res.body().length() > 200 ? res.body().substring(0,200) : res.body()));
                return;
            }
            JSONArray raw = new JSONArray(res.body());
            JSONArray parsed = new JSONArray();
            List<JSONObject> sorted = new ArrayList<>();
            for (int i = 0; i < raw.length(); i++) {
                JSONObject simplified = simplify(raw.getJSONObject(i));
                if (simplified != null) sorted.add(simplified);
            }
            // Discord уже отдаёт от новых к старым — на всякий случай отсортируем по id (snowflake)
            sorted.sort((a, b) -> b.getString("id").compareTo(a.getString("id")));
            for (JSONObject o : sorted) parsed.put(o);

            // Определим новые сообщения относительно lastSeenId — пушим в WS
            String newTopId = sorted.isEmpty() ? lastSeenId : sorted.get(0).getString("id");
            if (lastSeenId != null && newTopId != null && !newTopId.equals(lastSeenId)) {
                // соберём все, что новее lastSeenId
                JSONArray fresh = new JSONArray();
                for (JSONObject o : sorted) {
                    if (o.getString("id").compareTo(lastSeenId) > 0) fresh.put(o);
                }
                if (fresh.length() > 0) {
                    final JSONArray freshFinal = fresh;
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        plugin.broadcastWs(new JSONObject().put("type", "news").put("messages", freshFinal));
                    });
                }
            }
            lastSeenId = newTopId;
            cache = parsed;
        } catch (Exception e) {
            plugin.getLogger().warning("Discord poll failed: " + e.getMessage());
        }
    }

    /** Приводим Discord-message к компактному виду для лаунчера. */
    private JSONObject simplify(JSONObject msg) {
        try {
            JSONObject out = new JSONObject();
            out.put("id", msg.getString("id"));
            out.put("ts", msg.optString("timestamp", ""));
            out.put("content", msg.optString("content", ""));

            JSONObject author = msg.optJSONObject("author");
            if (author != null) {
                JSONObject a = new JSONObject();
                String username = author.optString("global_name", "");
                if (username.isEmpty()) username = author.optString("username", "Discord");
                a.put("name", username);
                a.put("id", author.optString("id", ""));
                String avatarHash = author.optString("avatar", "");
                if (!avatarHash.isEmpty()) {
                    a.put("avatar", "https://cdn.discordapp.com/avatars/" + author.optString("id") + "/" + avatarHash + ".png?size=64");
                } else {
                    // Дефолтный аватар Discord
                    try {
                        long uid = Long.parseLong(author.optString("id", "0"));
                        a.put("avatar", "https://cdn.discordapp.com/embed/avatars/" + ((uid >> 22) % 6) + ".png");
                    } catch (Exception ignored) {
                        a.put("avatar", "https://cdn.discordapp.com/embed/avatars/0.png");
                    }
                }
                out.put("author", a);
            }

            // Прикрепления (картинки + видео)
            JSONArray atts = msg.optJSONArray("attachments");
            JSONArray imgs = new JSONArray();
            JSONArray vids = new JSONArray();
            if (atts != null) {
                for (int i = 0; i < atts.length(); i++) {
                    JSONObject att = atts.getJSONObject(i);
                    String ct = att.optString("content_type", "");
                    String url = att.optString("url", "");
                    if (url.isEmpty()) continue;
                    if (ct.startsWith("image/") || url.matches("(?i).*\\.(png|jpe?g|gif|webp)(\\?.*)?$")) {
                        imgs.put(new JSONObject()
                                .put("url", url)
                                .put("width", att.optInt("width", 0))
                                .put("height", att.optInt("height", 0)));
                    } else if (ct.startsWith("video/") || url.matches("(?i).*\\.(mp4|webm|mov|m4v)(\\?.*)?$")) {
                        vids.put(new JSONObject()
                                .put("url", url)
                                .put("contentType", ct.isEmpty() ? "video/mp4" : ct)
                                .put("width", att.optInt("width", 0))
                                .put("height", att.optInt("height", 0)));
                    }
                }
            }
            // Embed-картинки и embed-видео (YouTube/Twitch и т.п.)
            JSONArray embeds = msg.optJSONArray("embeds");
            if (embeds != null) {
                for (int i = 0; i < embeds.length(); i++) {
                    JSONObject emb = embeds.getJSONObject(i);
                    JSONObject image = emb.optJSONObject("image");
                    JSONObject thumb = emb.optJSONObject("thumbnail");
                    JSONObject video = emb.optJSONObject("video");
                    String embType = emb.optString("type", "");
                    String embUrl  = emb.optString("url", "");

                    if (image != null && image.has("url")) imgs.put(new JSONObject().put("url", image.optString("url")));
                    else if (thumb != null && thumb.has("url")) imgs.put(new JSONObject().put("url", thumb.optString("url")));

                    if (video != null && video.has("url")) {
                        JSONObject v = new JSONObject().put("url", video.optString("url"));
                        // embed.video.proxy_url нет в стандартных embeds; для YouTube/Twitch — это iframe URL
                        if (embType.equals("video") || embType.equals("gifv")) {
                            v.put("contentType", "video/mp4");
                        } else {
                            v.put("contentType", "embed");
                            v.put("source", embUrl);
                        }
                        if (thumb != null && thumb.has("url")) v.put("poster", thumb.optString("url"));
                        vids.put(v);
                    }
                }
            }
            out.put("images", imgs);
            out.put("videos", vids);
            return out;
        } catch (Exception e) {
            return null;
        }
    }
}
