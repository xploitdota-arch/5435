package ru.purple;

import com.sun.net.httpserver.HttpServer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

public class PurpleStatusPlugin extends JavaPlugin implements Listener {

    private HttpServer server;
    private final Map<UUID, Long> joinTimes = new HashMap<>();
    private final Map<UUID, Long> totalPlayTime = new HashMap<>();

    @Override
    public void onEnable() {
        int port = 30795;

        getServer().getPluginManager().registerEvents(this, this);

        try {
            server = HttpServer.create(new InetSocketAddress(port), 0);
            server.createContext("/api/purple/status", exchange -> {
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
                    long time = getPlayTime(p.getUniqueId());
                    pl.put("playtime", time);
                    playerList.add(pl);
                }
                players.put("list", playerList);

                json.put("players", players);
                json.put("motd", getServer().getMotd() != null ? getServer().getMotd() : "");

                byte[] response = json.toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                exchange.sendResponseHeaders(200, response.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(response);
                }
            });
            server.start();

            // Сохраняем статистику каждые 5 минут
            new BukkitRunnable() {
                @Override
                public void run() {
                    savePlayTime();
                }
            }.runTaskTimer(this, 6000L, 6000L);

            getLogger().info("Purple Status API запущен на порту " + port);
        } catch (IOException e) {
            getLogger().severe("Не удалось запустить HTTP-сервер: " + e.getMessage());
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        joinTimes.put(p.getUniqueId(), System.currentTimeMillis());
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
    }

    private long getPlayTime(UUID uuid) {
        long total = totalPlayTime.getOrDefault(uuid, 0L);
        if (joinTimes.containsKey(uuid)) {
            total += System.currentTimeMillis() - joinTimes.get(uuid);
        }
        return total / (1000 * 60); // в минутах
    }

    private void savePlayTime() {
        // Здесь можно сохранять в файл, если нужно
    }

    @Override
    public void onDisable() {
        if (server != null) {
            server.stop(0);
        }
    }
}
