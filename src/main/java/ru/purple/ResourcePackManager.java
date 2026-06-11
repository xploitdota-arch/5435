package ru.purple;

import org.bukkit.entity.Player;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Скачивает ресурспак в локальный файл /plugins/PurpleStatus/cache/pack.zip,
 * считает SHA-1, потом раздаёт всем игрокам.
 *
 * При неудачной загрузке игроком — даём ещё 2 попытки (см. ResourcePackListener).
 */
public class ResourcePackManager {

    private final PurpleStatusPlugin plugin;
    private final String url;          // оригинальный URL (для скачивания на сервере)
    private final String serveUrl;     // URL, который выдаём клиентам (раздаёт сам плагин)
    private final Logger log;
    private final File cacheFile;

    private volatile String sha1;
    private volatile UUID packUuid;

    public ResourcePackManager(PurpleStatusPlugin plugin, String url, String serveUrl) {
        this.plugin = plugin;
        this.url = url;
        this.serveUrl = serveUrl;
        this.log = plugin.getLogger();
        // UUID стабильный — на основе SERVE-URL (по нему клиент будет кэшировать)
        this.packUuid = UUID.nameUUIDFromBytes(serveUrl.getBytes());

        File cacheDir = new File(plugin.getDataFolder(), "cache");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        this.cacheFile = new File(cacheDir, "pack.zip");
    }

    public String  getUrl()       { return url; }
    public String  getServeUrl()  { return serveUrl; }
    public File    getCacheFile() { return cacheFile; }
    public String  getSha1()      { return sha1; }
    public UUID    getUuid()      { return packUuid; }
    public boolean isReady()      { return sha1 != null && cacheFile.exists(); }

    /** Скачивает с GitHub в кэш и считает SHA-1. Если кэш свежий — переиспользует. */
    public CompletableFuture<Void> prepareAsync() {
        return CompletableFuture.runAsync(this::prepareSync);
    }

    private void prepareSync() {
        // Если файл уже скачан и не старее 24 часов — переиспользуем
        if (cacheFile.exists() && cacheFile.length() > 1024) {
            long age = System.currentTimeMillis() - cacheFile.lastModified();
            if (age < 24L * 60 * 60 * 1000) {
                try {
                    sha1 = computeSha1(cacheFile);
                    log.info("ResourcePack: использую кэш (" + cacheFile.length() / 1024 + " КБ, SHA-1=" + sha1 + ")");
                    return;
                } catch (Exception ignored) {}
            }
        }

        File tmp = new File(cacheFile.getParentFile(), "pack.zip.tmp");
        try {
            log.info("ResourcePack: скачиваю " + url);
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(20_000);
            conn.setReadTimeout(120_000);
            conn.setRequestProperty("User-Agent", "PurpleStatusPlugin/1.1");
            conn.setInstanceFollowRedirects(true);

            int code = conn.getResponseCode();
            if (code != 200) {
                log.severe("ResourcePack: HTTP " + code + " — скачивание провалилось");
                return;
            }

            long total = 0;
            try (InputStream is = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = is.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    total += n;
                }
            }
            if (total < 1024) {
                log.severe("ResourcePack: скачано всего " + total + " байт — похоже на ошибку, отмена");
                tmp.delete();
                return;
            }

            Files.move(tmp.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            sha1 = computeSha1(cacheFile);
            log.info("ResourcePack: скачано " + (total / 1024) + " КБ, SHA-1=" + sha1);
        } catch (Exception e) {
            log.severe("ResourcePack: не удалось скачать: " + e.getMessage());
            tmp.delete();
        }
    }

    private String computeSha1(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        try (InputStream is = Files.newInputStream(f.toPath())) {
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = is.read(buf)) > 0) md.update(buf, 0, n);
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder(40);
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** Полная пересборка: удалить кэш и скачать заново. Возвращает future. */
    public CompletableFuture<Void> forceReprepareAsync() {
        return CompletableFuture.runAsync(() -> {
            sha1 = null;
            if (cacheFile.exists()) cacheFile.delete();
            prepareSync();
        });
    }

    /** Отправляет пак игроку. Может вызываться несколько раз (retry). */
    public boolean applyTo(Player p) {
        if (!isReady()) {
            log.warning("ResourcePack: ещё не готов, пропуск для " + p.getName());
            return false;
        }
        try {
            p.setResourcePack(packUuid, serveUrl, hexToBytes(sha1),
                net.kyori.adventure.text.Component.text("Установи ресурспак сервера, чтобы играть"),
                true);
            return true;
        } catch (Throwable t1) {
            try {
                p.setResourcePack(serveUrl, hexToBytes(sha1),
                    net.kyori.adventure.text.Component.text("Установи ресурспак сервера"), true);
                return true;
            } catch (Throwable t2) {
                try { p.setResourcePack(serveUrl, sha1); return true; }
                catch (Throwable t3) {
                    log.warning("ResourcePack apply failed for " + p.getName() + ": " + t3.getMessage());
                    return false;
                }
            }
        }
    }

    private static byte[] hexToBytes(String hex) {
        if (hex == null) return new byte[0];
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2)
            data[i / 2] = (byte) ((Character.digit(hex.charAt(i), 16) << 4) + Character.digit(hex.charAt(i + 1), 16));
        return data;
    }
}
