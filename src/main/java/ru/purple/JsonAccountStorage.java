package ru.purple;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class JsonAccountStorage implements AccountStorage {

    private final File dataFile;
    private final Map<String, StoredAccount> accounts = new ConcurrentHashMap<>();   // key=lower
    private final Map<String, Set<String>>   nickTokens = new ConcurrentHashMap<>(); // lower -> tokens
    private final Map<String, String>        tokenIndex = new ConcurrentHashMap<>(); // token -> nick(lower)

    public JsonAccountStorage(File dataFolder) {
        if (!dataFolder.exists()) dataFolder.mkdirs();
        this.dataFile = new File(dataFolder, "accounts.json");
        load();
    }

    private static String key(String n) { return n == null ? "" : n.toLowerCase(Locale.ROOT); }

    @Override public synchronized StoredAccount findByNick(String nick) {
        return accounts.get(key(nick));
    }
    @Override public boolean exists(String nick) { return accounts.containsKey(key(nick)); }

    @Override public synchronized void insert(StoredAccount a) {
        accounts.put(key(a.nick), a);
        save();
    }
    @Override public synchronized void updatePassword(String nick, String hash, String salt) {
        StoredAccount a = accounts.get(key(nick));
        if (a == null) return;
        a.passwordHash = hash; a.salt = salt;
        save();
    }
    @Override public synchronized void saveToken(String nick, String token) {
        nickTokens.computeIfAbsent(key(nick), k -> ConcurrentHashMap.newKeySet()).add(token);
        tokenIndex.put(token, key(nick));
        save();
    }
    @Override public synchronized void deleteToken(String token) {
        String n = tokenIndex.remove(token);
        if (n != null) {
            Set<String> set = nickTokens.get(n);
            if (set != null) set.remove(token);
        }
        save();
    }
    @Override public String nickByToken(String token) {
        String k = tokenIndex.get(token);
        if (k == null) return null;
        StoredAccount a = accounts.get(k);
        return a == null ? null : a.nick;
    }
    @Override public List<String> allTokensFor(String nick) {
        Set<String> set = nickTokens.get(key(nick));
        return set == null ? Collections.emptyList() : new ArrayList<>(set);
    }
    @Override public void close() { save(); }

    public synchronized void save() {
        try {
            JSONArray arr = new JSONArray();
            for (StoredAccount a : accounts.values()) {
                JSONObject o = new JSONObject();
                o.put("nick", a.nick);
                o.put("hash", a.passwordHash);
                o.put("salt", a.salt);
                o.put("createdAt", a.createdAt);
                JSONArray tk = new JSONArray();
                Set<String> ts = nickTokens.get(key(a.nick));
                if (ts != null) for (String t : ts) tk.put(t);
                o.put("tokens", tk);
                arr.put(o);
            }
            JSONObject root = new JSONObject().put("accounts", arr);
            java.nio.file.Path tmp = dataFile.toPath().resolveSibling(dataFile.getName() + ".tmp");
            Files.write(tmp, root.toString(2).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {}
    }

    public synchronized void load() {
        accounts.clear(); nickTokens.clear(); tokenIndex.clear();
        if (!dataFile.exists()) return;
        try {
            String t = new String(Files.readAllBytes(dataFile.toPath()), StandardCharsets.UTF_8);
            if (t.trim().isEmpty()) return;
            JSONArray arr = new JSONObject(t).optJSONArray("accounts");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                StoredAccount a = new StoredAccount(
                        o.getString("nick"), o.getString("hash"), o.getString("salt"),
                        o.optLong("createdAt", 0));
                accounts.put(key(a.nick), a);
                JSONArray tk = o.optJSONArray("tokens");
                if (tk != null) {
                    Set<String> set = ConcurrentHashMap.newKeySet();
                    for (int j = 0; j < tk.length(); j++) {
                        String tok = tk.getString(j);
                        set.add(tok);
                        tokenIndex.put(tok, key(a.nick));
                    }
                    nickTokens.put(key(a.nick), set);
                }
            }
        } catch (IOException ignored) {}
    }
}
