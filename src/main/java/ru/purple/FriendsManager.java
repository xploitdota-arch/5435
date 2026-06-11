package ru.purple;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Хранение друзей и входящих запросов.
 * Идентификация — по нику (case-insensitive).
 * Данные сохраняются в plugins/PurpleStatus/friends.json.
 */
public class FriendsManager {

    private final File dataFile;

    // ник(lower) -> множество ников(lower) друзей
    private final Map<String, Set<String>> friends = new ConcurrentHashMap<>();

    // получатель(lower) -> { отправитель(lower) -> timestamp }
    private final Map<String, Map<String, Long>> incoming = new ConcurrentHashMap<>();

    // оригинальные ники для красивого отображения
    private final Map<String, String> displayNames = new ConcurrentHashMap<>();

    // ник(lower) -> множество игнорируемых (lower)
    private final Map<String, Set<String>> ignored = new ConcurrentHashMap<>();

    public FriendsManager(File dataFolder) {
        if (!dataFolder.exists()) dataFolder.mkdirs();
        this.dataFile = new File(dataFolder, "friends.json");
        load();
    }

    private String key(String nick) { return nick == null ? "" : nick.toLowerCase(Locale.ROOT); }

    public void rememberDisplay(String nick) {
        if (nick == null || nick.isEmpty()) return;
        displayNames.put(key(nick), nick);
    }

    public String display(String nickKey) {
        return displayNames.getOrDefault(nickKey, nickKey);
    }

    /** Результат-коды для UI/HTTP. */
    public enum Result {
        OK, ALREADY_FRIENDS, ALREADY_REQUESTED, SELF, INVALID_NAME, NO_REQUEST, NOT_FRIENDS,
        IGNORED, ALREADY_IGNORED, NOT_IGNORED
    }

    public synchronized Result request(String fromNick, String toNick) {
        if (fromNick == null || toNick == null || fromNick.isEmpty() || toNick.isEmpty()) return Result.INVALID_NAME;
        rememberDisplay(fromNick); rememberDisplay(toNick);
        String from = key(fromNick), to = key(toNick);
        if (from.equals(to)) return Result.SELF;

        // если получатель игнорит отправителя — молча "успех" чтобы не палить
        if (isIgnored(toNick, fromNick)) return Result.IGNORED;
        // если отправитель сам игнорит получателя — нелогично слать заявку
        if (isIgnored(fromNick, toNick)) return Result.IGNORED;

        // уже друзья?
        if (friends.getOrDefault(from, Collections.emptySet()).contains(to)) return Result.ALREADY_FRIENDS;

        // если получатель сам ранее слал заявку отправителю — автоматически подружим
        Map<String, Long> fromsIncoming = incoming.get(from);
        if (fromsIncoming != null && fromsIncoming.containsKey(to)) {
            fromsIncoming.remove(to);
            addMutual(from, to);
            save();
            return Result.OK;
        }

        Map<String, Long> bucket = incoming.computeIfAbsent(to, k -> new ConcurrentHashMap<>());
        if (bucket.containsKey(from)) return Result.ALREADY_REQUESTED;
        bucket.put(from, System.currentTimeMillis());
        save();
        return Result.OK;
    }

    public synchronized Result accept(String selfNick, String fromNick) {
        String self = key(selfNick), from = key(fromNick);
        Map<String, Long> bucket = incoming.get(self);
        if (bucket == null || !bucket.containsKey(from)) return Result.NO_REQUEST;
        bucket.remove(from);
        addMutual(self, from);
        save();
        return Result.OK;
    }

    public synchronized Result deny(String selfNick, String fromNick) {
        String self = key(selfNick), from = key(fromNick);
        Map<String, Long> bucket = incoming.get(self);
        if (bucket == null || !bucket.containsKey(from)) return Result.NO_REQUEST;
        bucket.remove(from);
        save();
        return Result.OK;
    }

    public synchronized Result remove(String selfNick, String otherNick) {
        String self = key(selfNick), other = key(otherNick);
        Set<String> a = friends.get(self);
        Set<String> b = friends.get(other);
        if (a == null || !a.contains(other)) return Result.NOT_FRIENDS;
        a.remove(other);
        if (b != null) b.remove(self);
        save();
        return Result.OK;
    }

    private void addMutual(String a, String b) {
        friends.computeIfAbsent(a, k -> ConcurrentHashMap.newKeySet()).add(b);
        friends.computeIfAbsent(b, k -> ConcurrentHashMap.newKeySet()).add(a);
    }

    public Set<String> getFriends(String nick) {
        return new HashSet<>(friends.getOrDefault(key(nick), Collections.emptySet()));
    }

    public Map<String, Long> getIncoming(String nick) {
        return new HashMap<>(incoming.getOrDefault(key(nick), Collections.emptyMap()));
    }

    public boolean areFriends(String a, String b) {
        return friends.getOrDefault(key(a), Collections.emptySet()).contains(key(b));
    }

    public boolean hasIncoming(String self, String from) {
        Map<String, Long> bucket = incoming.get(key(self));
        return bucket != null && bucket.containsKey(key(from));
    }

    // ---------- IGNORE ----------

    public synchronized Result ignore(String selfNick, String otherNick) {
        if (selfNick == null || otherNick == null || selfNick.isEmpty() || otherNick.isEmpty()) return Result.INVALID_NAME;
        rememberDisplay(selfNick); rememberDisplay(otherNick);
        String self = key(selfNick), other = key(otherNick);
        if (self.equals(other)) return Result.SELF;
        Set<String> set = ignored.computeIfAbsent(self, k -> ConcurrentHashMap.newKeySet());
        if (!set.add(other)) return Result.ALREADY_IGNORED;
        // Если они были друзьями — больше не друзья
        Set<String> a = friends.get(self), b = friends.get(other);
        if (a != null) a.remove(other);
        if (b != null) b.remove(self);
        // Удалить входящие заявки от него
        Map<String, Long> bucket = incoming.get(self);
        if (bucket != null) bucket.remove(other);
        save();
        return Result.OK;
    }

    public synchronized Result unignore(String selfNick, String otherNick) {
        String self = key(selfNick), other = key(otherNick);
        Set<String> set = ignored.get(self);
        if (set == null || !set.remove(other)) return Result.NOT_IGNORED;
        save();
        return Result.OK;
    }

    public boolean isIgnored(String selfNick, String otherNick) {
        return ignored.getOrDefault(key(selfNick), Collections.emptySet()).contains(key(otherNick));
    }

    public Set<String> getIgnored(String selfNick) {
        return new HashSet<>(ignored.getOrDefault(key(selfNick), Collections.emptySet()));
    }

    // ---------- Сохранение / загрузка ----------

    public synchronized void save() {
        try {
            JSONObject root = new JSONObject();

            JSONObject fr = new JSONObject();
            for (Map.Entry<String, Set<String>> e : friends.entrySet()) {
                fr.put(e.getKey(), new JSONArray(e.getValue()));
            }
            root.put("friends", fr);

            JSONObject inc = new JSONObject();
            for (Map.Entry<String, Map<String, Long>> e : incoming.entrySet()) {
                JSONObject sub = new JSONObject();
                for (Map.Entry<String, Long> r : e.getValue().entrySet()) sub.put(r.getKey(), r.getValue());
                inc.put(e.getKey(), sub);
            }
            root.put("incoming", inc);

            JSONObject dn = new JSONObject();
            for (Map.Entry<String, String> e : displayNames.entrySet()) dn.put(e.getKey(), e.getValue());
            root.put("display", dn);

            JSONObject ig = new JSONObject();
            for (Map.Entry<String, Set<String>> e : ignored.entrySet()) {
                ig.put(e.getKey(), new JSONArray(e.getValue()));
            }
            root.put("ignored", ig);

            Path tmp = dataFile.toPath().resolveSibling(dataFile.getName() + ".tmp");
            Files.write(tmp, root.toString(2).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            ex.printStackTrace();
        }
    }

    public synchronized void load() {
        friends.clear(); incoming.clear(); displayNames.clear(); ignored.clear();
        if (!dataFile.exists()) return;
        try {
            String text = new String(Files.readAllBytes(dataFile.toPath()), StandardCharsets.UTF_8);
            if (text.trim().isEmpty()) return;
            JSONObject root = new JSONObject(text);

            JSONObject fr = root.optJSONObject("friends");
            if (fr != null) for (String k : fr.keySet()) {
                Set<String> set = ConcurrentHashMap.newKeySet();
                JSONArray arr = fr.getJSONArray(k);
                for (int i = 0; i < arr.length(); i++) set.add(arr.getString(i));
                friends.put(k, set);
            }

            JSONObject inc = root.optJSONObject("incoming");
            if (inc != null) for (String k : inc.keySet()) {
                Map<String, Long> sub = new ConcurrentHashMap<>();
                JSONObject o = inc.getJSONObject(k);
                for (String s : o.keySet()) sub.put(s, o.getLong(s));
                incoming.put(k, sub);
            }

            JSONObject dn = root.optJSONObject("display");
            if (dn != null) for (String k : dn.keySet()) displayNames.put(k, dn.getString(k));

            JSONObject ig = root.optJSONObject("ignored");
            if (ig != null) for (String k : ig.keySet()) {
                Set<String> set = ConcurrentHashMap.newKeySet();
                JSONArray arr = ig.getJSONArray(k);
                for (int i = 0; i < arr.length(); i++) set.add(arr.getString(i));
                ignored.put(k, set);
            }
        } catch (IOException ex) {
            ex.printStackTrace();
        }
    }
}
