package ru.purple;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * История сообщений между парами игроков.
 * Хранится в plugins/PurpleStatus/messages.json.
 * Ключ диалога — отсортированные ники "a|b" (lowercase).
 */
public class MessageManager {

    public static class Message {
        public final long id;
        public final long ts;
        public final String from;   // оригинальный регистр
        public final String to;
        public final String text;

        public Message(long id, long ts, String from, String to, String text) {
            this.id = id; this.ts = ts; this.from = from; this.to = to; this.text = text;
        }

        public JSONObject toJson() {
            return new JSONObject()
                    .put("id", id).put("ts", ts)
                    .put("from", from).put("to", to)
                    .put("text", text);
        }

        static Message fromJson(JSONObject o) {
            return new Message(o.getLong("id"), o.getLong("ts"),
                    o.getString("from"), o.getString("to"), o.getString("text"));
        }
    }

    private final File dataFile;
    // pairKey -> отсортированный по ts список
    private final Map<String, List<Message>> conversations = new ConcurrentHashMap<>();
    // нику (lower) -> id последнего прочитанного сообщения
    private final Map<String, Map<String, Long>> lastRead = new ConcurrentHashMap<>();
    private long nextId = 1;

    private static final int MAX_PER_CONVERSATION = 500;

    public MessageManager(File dataFolder) {
        if (!dataFolder.exists()) dataFolder.mkdirs();
        this.dataFile = new File(dataFolder, "messages.json");
        load();
    }

    private static String key(String a, String b) {
        String x = a.toLowerCase(Locale.ROOT), y = b.toLowerCase(Locale.ROOT);
        return x.compareTo(y) <= 0 ? x + "|" + y : y + "|" + x;
    }

    public synchronized Message send(String from, String to, String text) {
        if (text == null) text = "";
        if (text.length() > 500) text = text.substring(0, 500);
        Message m = new Message(nextId++, System.currentTimeMillis(), from, to, text);
        conversations.computeIfAbsent(key(from, to), k -> new ArrayList<>()).add(m);
        List<Message> list = conversations.get(key(from, to));
        if (list.size() > MAX_PER_CONVERSATION) list.subList(0, list.size() - MAX_PER_CONVERSATION).clear();
        save();
        return m;
    }

    /** Все сообщения диалога с {peer} для {self}, опционально начиная с afterId. */
    public List<Message> getConversation(String self, String peer, long afterId) {
        List<Message> list = conversations.get(key(self, peer));
        if (list == null) return Collections.emptyList();
        if (afterId <= 0) return new ArrayList<>(list);
        return list.stream().filter(m -> m.id > afterId).collect(Collectors.toList());
    }

    /** Помечает все сообщения от peer→self прочитанными. */
    public synchronized void markRead(String self, String peer) {
        List<Message> list = conversations.get(key(self, peer));
        if (list == null || list.isEmpty()) return;
        long maxId = list.stream().filter(m -> m.to.equalsIgnoreCase(self)).mapToLong(m -> m.id).max().orElse(0);
        if (maxId == 0) return;
        lastRead.computeIfAbsent(self.toLowerCase(Locale.ROOT), k -> new HashMap<>())
                .put(peer.toLowerCase(Locale.ROOT), maxId);
        save();
    }

    /** Для {self}: сколько непрочитанных по каждому пиру. */
    public Map<String, Integer> unreadByPeer(String self) {
        Map<String, Integer> out = new HashMap<>();
        String selfKey = self.toLowerCase(Locale.ROOT);
        Map<String, Long> reads = lastRead.getOrDefault(selfKey, Collections.emptyMap());
        for (Map.Entry<String, List<Message>> e : conversations.entrySet()) {
            String[] parts = e.getKey().split("\\|");
            if (!parts[0].equals(selfKey) && !parts[1].equals(selfKey)) continue;
            String peerKey = parts[0].equals(selfKey) ? parts[1] : parts[0];
            long after = reads.getOrDefault(peerKey, 0L);
            int count = 0;
            String peerDisplay = peerKey;
            for (Message m : e.getValue()) {
                if (m.to.equalsIgnoreCase(self) && m.id > after) { count++; peerDisplay = m.from; }
            }
            if (count > 0) out.put(peerDisplay, count);
        }
        return out;
    }

    // -------- persistence --------

    public synchronized void save() {
        try {
            JSONObject root = new JSONObject();
            root.put("nextId", nextId);

            JSONObject conv = new JSONObject();
            for (Map.Entry<String, List<Message>> e : conversations.entrySet()) {
                JSONArray arr = new JSONArray();
                for (Message m : e.getValue()) arr.put(m.toJson());
                conv.put(e.getKey(), arr);
            }
            root.put("conversations", conv);

            JSONObject reads = new JSONObject();
            for (Map.Entry<String, Map<String, Long>> e : lastRead.entrySet()) {
                JSONObject o = new JSONObject();
                for (Map.Entry<String, Long> r : e.getValue().entrySet()) o.put(r.getKey(), r.getValue());
                reads.put(e.getKey(), o);
            }
            root.put("lastRead", reads);

            Path tmp = dataFile.toPath().resolveSibling(dataFile.getName() + ".tmp");
            Files.write(tmp, root.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) { ex.printStackTrace(); }
    }

    public synchronized void load() {
        if (!dataFile.exists()) return;
        try {
            String text = new String(Files.readAllBytes(dataFile.toPath()), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return;
            JSONObject root = new JSONObject(text);
            nextId = root.optLong("nextId", 1);

            JSONObject conv = root.optJSONObject("conversations");
            if (conv != null) for (String k : conv.keySet()) {
                List<Message> list = new ArrayList<>();
                JSONArray arr = conv.getJSONArray(k);
                for (int i = 0; i < arr.length(); i++) list.add(Message.fromJson(arr.getJSONObject(i)));
                conversations.put(k, list);
            }

            JSONObject reads = root.optJSONObject("lastRead");
            if (reads != null) for (String k : reads.keySet()) {
                Map<String, Long> sub = new HashMap<>();
                JSONObject o = reads.getJSONObject(k);
                for (String s : o.keySet()) sub.put(s, o.getLong(s));
                lastRead.put(k, sub);
            }
        } catch (IOException ex) { ex.printStackTrace(); }
    }
}
