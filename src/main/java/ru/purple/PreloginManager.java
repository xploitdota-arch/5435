package ru.purple;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Хранит маркеры "юзер с лаунчера X собирается войти под ником Y".
 * Лаунчер шлёт prelogin POST с (nick, token) при нажатии ИГРАТЬ.
 *
 * Маркер живёт TTL_MS после ПОСЛЕДНЕГО использования.
 * Каждый успешный consume() продлевает время жизни.
 *
 * Таким образом: пока игрок периодически заходит на сервер с этого ника
 * (например, перезаходит в меню) — авто-вход продолжает работать.
 * Если не заходил TTL минут — придётся снова нажать ИГРАТЬ в лаунчере.
 */
public class PreloginManager {

    private static final long TTL_MS = 30 * 60_000; // 30 минут после последнего входа

    private final Map<String, Long> marks = new ConcurrentHashMap<>();

    public void mark(String nick) {
        if (nick == null || nick.isEmpty()) return;
        marks.put(nick.toLowerCase(), System.currentTimeMillis() + TTL_MS);
    }

    /**
     * Проверяет валидность маркера. Если валиден — продлевает TTL и возвращает true.
     * Маркер НЕ удаляется (можно перезаходить много раз подряд).
     */
    public boolean consume(String nick) {
        if (nick == null) return false;
        String key = nick.toLowerCase();
        Long until = marks.get(key);
        if (until == null) return false;
        if (until < System.currentTimeMillis()) {
            marks.remove(key);
            return false;
        }
        // Продлеваем TTL на новые 30 минут от текущего момента
        marks.put(key, System.currentTimeMillis() + TTL_MS);
        return true;
    }

    /** Принудительно удалить маркер (например, при logout из лаунчера). */
    public void revoke(String nick) {
        if (nick == null) return;
        marks.remove(nick.toLowerCase());
    }

    public void cleanup() {
        long now = System.currentTimeMillis();
        marks.entrySet().removeIf(e -> e.getValue() < now);
    }
}
