package ru.purple;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.json.JSONObject;

import java.net.InetSocketAddress;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WebSocket-сервер для пушей лаунчеру.
 * Порт: 30796.
 *
 * Клиент после подключения шлёт:  { "type": "auth", "player": "Ame" }
 *
 * Сервер пушит события вида:
 *   { "type": "message",     "message": {...} }            — новое сообщение
 *   { "type": "friend_online", "name": "Vasya" }
 *   { "type": "friend_offline","name": "Vasya" }
 *   { "type": "friend_request","from": "Vasya" }
 *   { "type": "friend_accept", "from": "Vasya" }
 *   { "type": "ping" }                                     — keepalive
 */
public class PurpleWebSocket extends WebSocketServer {

    /** nick(lower) -> set of connections */
    private final Map<String, Set<WebSocket>> connections = new ConcurrentHashMap<>();
    /** обратный индекс */
    private final Map<WebSocket, String> connToNick = new ConcurrentHashMap<>();

    public PurpleWebSocket(int port) {
        super(new InetSocketAddress(port));
        setReuseAddr(true);
    }

    @Override
    public void onOpen(WebSocket conn, ClientHandshake handshake) {
        // ждём auth
    }

    @Override
    public void onClose(WebSocket conn, int code, String reason, boolean remote) {
        String nick = connToNick.remove(conn);
        if (nick != null) {
            Set<WebSocket> set = connections.get(nick);
            if (set != null) {
                set.remove(conn);
                if (set.isEmpty()) connections.remove(nick);
            }
        }
    }

    @Override
    public void onMessage(WebSocket conn, String message) {
        try {
            JSONObject o = new JSONObject(message);
            String type = o.optString("type", "");
            if ("auth".equals(type)) {
                String player = o.optString("player", "").trim();
                if (player.isEmpty()) { conn.close(4001, "no player"); return; }
                String key = player.toLowerCase(Locale.ROOT);
                connections.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet()).add(conn);
                connToNick.put(conn, key);
                conn.send(new JSONObject().put("type", "auth_ok").put("player", player).toString());
            } else if ("ping".equals(type)) {
                conn.send(new JSONObject().put("type", "pong").toString());
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onError(WebSocket conn, Exception ex) {
        // молча
    }

    @Override
    public void onStart() {
        setConnectionLostTimeout(60);
    }

    /** Послать событие конкретному игроку (всем его открытым клиентам). */
    public void sendTo(String nick, JSONObject json) {
        if (nick == null) return;
        Set<WebSocket> set = connections.get(nick.toLowerCase(Locale.ROOT));
        if (set == null) return;
        String text = json.toString();
        for (WebSocket ws : set) {
            try { if (ws.isOpen()) ws.send(text); } catch (Exception ignored) {}
        }
    }

    /** Послать всем подключённым (например о статусе сервера). */
    public void broadcast(JSONObject json) {
        String text = json.toString();
        for (WebSocket ws : getConnections()) {
            try { if (ws.isOpen()) ws.send(text); } catch (Exception ignored) {}
        }
    }

    public boolean isOnline(String nick) {
        Set<WebSocket> s = connections.get(nick.toLowerCase(Locale.ROOT));
        return s != null && !s.isEmpty();
    }
}
