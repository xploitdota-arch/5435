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

/**
 * Хранилище скриншотов:
 *   plugins/PurpleStatus/screenshots/<id>.png   — сами файлы
 *   plugins/PurpleStatus/screenshots.json       — метаданные
 *
 * Тип шарингов:
 *   - друг (личное превью в чате)
 *   - публично (галерея сервера)
 */
public class ScreenshotManager {

    public static class Screenshot {
        public final String id;
        public final long ts;
        public final String owner;     // ник автора
        public final String to;        // ник адресата или null если public
        public final boolean isPublic;
        public final long size;        // байты
        public final String caption;   // подпись (опционально)
        public final int width;
        public final int height;

        public Screenshot(String id, long ts, String owner, String to, boolean isPublic, long size, String caption, int width, int height) {
            this.id = id; this.ts = ts; this.owner = owner; this.to = to;
            this.isPublic = isPublic; this.size = size; this.caption = caption;
            this.width = width; this.height = height;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject()
                .put("id", id).put("ts", ts)
                .put("owner", owner)
                .put("public", isPublic)
                .put("size", size)
                .put("caption", caption == null ? "" : caption)
                .put("width", width).put("height", height)
                .put("url", "/api/purple/screenshots/file/" + id);
            if (to != null) o.put("to", to);
            return o;
        }

        static Screenshot fromJson(JSONObject o) {
            return new Screenshot(
                o.getString("id"),
                o.getLong("ts"),
                o.getString("owner"),
                o.optString("to", null).isEmpty() ? null : o.optString("to"),
                o.optBoolean("public", false),
                o.optLong("size", 0),
                o.optString("caption", ""),
                o.optInt("width", 0),
                o.optInt("height", 0)
            );
        }
    }

    private final File dataFile;
    private final File filesDir;
    private final Map<String, Screenshot> all = new ConcurrentHashMap<>();

    private static final int MAX_FILE_SIZE = 5 * 1024 * 1024;       // 5 МБ на скриншот
    private static final int MAX_PER_OWNER = 100;                   // макс. скринов от одного

    public ScreenshotManager(File dataFolder) {
        if (!dataFolder.exists()) dataFolder.mkdirs();
        this.dataFile = new File(dataFolder, "screenshots.json");
        this.filesDir = new File(dataFolder, "screenshots");
        if (!filesDir.exists()) filesDir.mkdirs();
        load();
    }

    public static int maxFileSize() { return MAX_FILE_SIZE; }

    /** Сохранить новый скриншот. Возвращает запись или null если лимит/ошибка. */
    public synchronized Screenshot save(String owner, String to, boolean isPublic, byte[] png, String caption, int width, int height) throws IOException {
        if (png == null || png.length == 0) return null;
        if (png.length > MAX_FILE_SIZE) throw new IOException("too_large");
        if (!isPng(png)) throw new IOException("not_png");

        // лимит на пользователя — удалим самые старые
        long mine = all.values().stream().filter(s -> s.owner.equalsIgnoreCase(owner)).count();
        if (mine >= MAX_PER_OWNER) {
            all.values().stream()
                    .filter(s -> s.owner.equalsIgnoreCase(owner))
                    .sorted(Comparator.comparingLong(s -> s.ts))
                    .limit(Math.max(1, mine - MAX_PER_OWNER + 1))
                    .forEach(s -> deleteInternal(s.id));
        }

        String id = newId();
        File f = new File(filesDir, id + ".png");
        Path tmp = f.toPath().resolveSibling(id + ".png.tmp");
        Files.write(tmp, png);
        Files.move(tmp, f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

        Screenshot s = new Screenshot(id, System.currentTimeMillis(), owner, to, isPublic, png.length,
                caption == null ? "" : (caption.length() > 200 ? caption.substring(0, 200) : caption),
                width, height);
        all.put(id, s);
        saveMeta();
        return s;
    }

    public Screenshot get(String id) { return all.get(id); }

    public synchronized boolean delete(String id, String requester) {
        Screenshot s = all.get(id);
        if (s == null) return false;
        if (!s.owner.equalsIgnoreCase(requester)) return false;
        deleteInternal(id);
        saveMeta();
        return true;
    }

    private void deleteInternal(String id) {
        Screenshot s = all.remove(id);
        if (s == null) return;
        File f = new File(filesDir, id + ".png");
        if (f.exists()) f.delete();
    }

    public byte[] readFile(String id) throws IOException {
        File f = new File(filesDir, id + ".png");
        if (!f.exists()) return null;
        return Files.readAllBytes(f.toPath());
    }

    /** Скриншоты, видимые игроку: его собственные + публичные + адресованные ему. */
    public List<Screenshot> visibleTo(String player) {
        String lp = player.toLowerCase(Locale.ROOT);
        return all.values().stream()
                .filter(s -> s.isPublic
                        || s.owner.toLowerCase(Locale.ROOT).equals(lp)
                        || (s.to != null && s.to.toLowerCase(Locale.ROOT).equals(lp)))
                .sorted((a, b) -> Long.compare(b.ts, a.ts))
                .collect(java.util.stream.Collectors.toList());
    }

    /** Публичная галерея. */
    public List<Screenshot> publicGallery(int limit) {
        return all.values().stream()
                .filter(s -> s.isPublic)
                .sorted((a, b) -> Long.compare(b.ts, a.ts))
                .limit(Math.max(1, limit))
                .collect(java.util.stream.Collectors.toList());
    }

    /** Личные скрины между двумя ник'ами (любого направления). */
    public List<Screenshot> betweenUsers(String a, String b) {
        String la = a.toLowerCase(Locale.ROOT), lb = b.toLowerCase(Locale.ROOT);
        return all.values().stream()
                .filter(s -> !s.isPublic
                        && ((s.owner.toLowerCase(Locale.ROOT).equals(la) && s.to != null && s.to.toLowerCase(Locale.ROOT).equals(lb))
                         || (s.owner.toLowerCase(Locale.ROOT).equals(lb) && s.to != null && s.to.toLowerCase(Locale.ROOT).equals(la))))
                .sorted((x, y) -> Long.compare(y.ts, x.ts))
                .collect(java.util.stream.Collectors.toList());
    }

    private static boolean isPng(byte[] b) {
        return b.length > 8 &&
                (b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47 &&
                b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A;
    }

    private static String newId() {
        return Long.toHexString(System.currentTimeMillis()) + "-" + Long.toHexString(new Random().nextLong()).replace("-", "");
    }

    public synchronized void saveMeta() {
        try {
            JSONArray arr = new JSONArray();
            for (Screenshot s : all.values()) arr.put(s.toJson());
            JSONObject root = new JSONObject().put("screenshots", arr);
            Path tmp = dataFile.toPath().resolveSibling(dataFile.getName() + ".tmp");
            Files.write(tmp, root.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) { ex.printStackTrace(); }
    }

    public synchronized void load() {
        if (!dataFile.exists()) return;
        try {
            String t = new String(Files.readAllBytes(dataFile.toPath()), StandardCharsets.UTF_8);
            if (t.trim().isEmpty()) return;
            JSONObject root = new JSONObject(t);
            JSONArray arr = root.optJSONArray("screenshots");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                Screenshot s = Screenshot.fromJson(arr.getJSONObject(i));
                all.put(s.id, s);
            }
        } catch (IOException ex) { ex.printStackTrace(); }
    }
}
