package ru.purple;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * При FAILED_DOWNLOAD даём ещё 2 попытки с задержкой.
 * При DECLINED — сразу кикаем.
 * При SUCCESSFULLY_LOADED — отмечаем как загружен.
 */
public class ResourcePackListener implements Listener {

    private static final TextColor C_GOLD_BR = TextColor.color(0xFFE066);
    private static final TextColor C_PURPLE  = TextColor.color(0xC4B5FD);
    private static final TextColor C_RED     = TextColor.color(0xEF4444);

    private static final int MAX_RETRIES = 3;

    private final PurpleStatusPlugin plugin;
    private final Set<UUID> loaded = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Integer> retries = new ConcurrentHashMap<>();

    public ResourcePackListener(PurpleStatusPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean packLoaded(Player p) {
        return p != null && loaded.contains(p.getUniqueId());
    }

    public void resetFor(UUID id) {
        loaded.remove(id);
        retries.remove(id);
    }

    @EventHandler
    public void onPack(PlayerResourcePackStatusEvent e) {
        Player p = e.getPlayer();
        switch (e.getStatus()) {
            case SUCCESSFULLY_LOADED: {
                loaded.add(p.getUniqueId());
                retries.remove(p.getUniqueId());
                plugin.getLogger().info("ResourcePack: " + p.getName() + " — загружен ✓");
                p.sendMessage(Component.text("✓ ", NamedTextColor.GREEN, TextDecoration.BOLD)
                    .append(Component.text("Ресурспак Amaterasu загружен", C_PURPLE)));
                break;
            }
            case ACCEPTED: {
                plugin.getLogger().info("ResourcePack: " + p.getName() + " — принял, скачивает...");
                p.sendMessage(Component.text("⌛ ", C_GOLD_BR)
                    .append(Component.text("Скачиваю ресурспак... ", NamedTextColor.GRAY))
                    .append(Component.text("(один раз, потом будет в кэше)", C_PURPLE, TextDecoration.ITALIC)));
                break;
            }
            case DECLINED: {
                plugin.getLogger().warning("ResourcePack: " + p.getName() + " — отказался");
                p.kick(Component.text("✘ Ресурспак Amaterasu обязателен.\n", C_RED, TextDecoration.BOLD)
                    .append(Component.text("В настройках сервера в Minecraft включи: ", NamedTextColor.GRAY))
                    .append(Component.text("«Использовать ресурспак: Принять»", C_GOLD_BR, TextDecoration.BOLD)));
                break;
            }
            case FAILED_DOWNLOAD:
            case FAILED_RELOAD: {
                UUID id = p.getUniqueId();
                int attempt = retries.getOrDefault(id, 0) + 1;
                retries.put(id, attempt);
                plugin.getLogger().warning("ResourcePack: " + p.getName() + " — попытка " + attempt + "/" + MAX_RETRIES + " не удалась (" + e.getStatus() + ")");

                if (attempt >= MAX_RETRIES) {
                    p.kick(Component.text("✘ Не удалось загрузить ресурспак за " + MAX_RETRIES + " попыток\n", C_RED, TextDecoration.BOLD)
                        .append(Component.text("Проверь интернет и зайди заново", NamedTextColor.GRAY))
                        .append(Component.text("\nЕсли не помогает — в настройках Minecraft\n", NamedTextColor.GRAY))
                        .append(Component.text("очисти кэш серверов и перезайди", C_PURPLE)));
                    retries.remove(id);
                    return;
                }

                // Сообщаем и пробуем снова через 2 секунды
                p.sendMessage(Component.text("⚠ ", C_GOLD_BR, TextDecoration.BOLD)
                    .append(Component.text("Не удалось загрузить ресурспак, ", NamedTextColor.GRAY))
                    .append(Component.text("попытка " + (attempt + 1) + "/" + MAX_RETRIES + "...", C_PURPLE, TextDecoration.BOLD)));

                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (p.isOnline() && plugin.getResourcePack() != null && plugin.getResourcePack().isReady()) {
                        plugin.getResourcePack().applyTo(p);
                    }
                }, 40L); // 2 сек
                break;
            }
            case DISCARDED:
                plugin.getLogger().info("ResourcePack: " + p.getName() + " — DISCARDED (получит новую версию)");
                break;
            default:
                break;
        }
    }

    public void clear(UUID uuid) {
        loaded.remove(uuid);
        retries.remove(uuid);
    }
}
