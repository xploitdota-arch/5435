package ru.purple;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.UUID;

/**
 * Регистрация/логин/сессии. Использует AccountStorage (JSON или MySQL).
 *
 * Пароль = SHA-256(salt + password), соль уникальна для каждого аккаунта.
 * Токен сессии = UUID без дефисов.
 */
public class AccountManager {

    public enum Result {
        OK, INVALID_NICK, NICK_TAKEN, NICK_NOT_FOUND, WRONG_PASSWORD,
        WEAK_PASSWORD, INVALID_SESSION
    }

    private final AccountStorage storage;
    private static final SecureRandom RNG = new SecureRandom();

    public AccountManager(AccountStorage storage) { this.storage = storage; }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
    public static String sha256(String s) {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new RuntimeException(e); }
    }
    private static String newSalt() {
        byte[] b = new byte[16]; RNG.nextBytes(b); return hex(b);
    }
    private static String newToken() { return UUID.randomUUID().toString().replace("-", ""); }

    public static boolean isValidNick(String nick) {
        if (nick == null) return false;
        if (nick.length() < 3 || nick.length() > 16) return false;
        return nick.matches("[A-Za-z0-9_]+");
    }
    public static boolean isValidPassword(String pw) {
        return pw != null && pw.length() >= 4 && pw.length() <= 100;
    }

    public boolean isRegistered(String nick) { return storage.exists(nick); }

    /** Возвращает {Result, token} */
    public synchronized Object[] register(String nick, String password) {
        if (!isValidNick(nick)) return new Object[]{ Result.INVALID_NICK, null };
        if (!isValidPassword(password)) return new Object[]{ Result.WEAK_PASSWORD, null };
        if (storage.exists(nick)) return new Object[]{ Result.NICK_TAKEN, null };

        String salt = newSalt();
        String hash = sha256(salt + password);
        long now = System.currentTimeMillis();
        storage.insert(new AccountStorage.StoredAccount(nick, hash, salt, now));

        String token = newToken();
        storage.saveToken(nick, token);
        return new Object[]{ Result.OK, token };
    }

    public synchronized Object[] login(String nick, String password) {
        AccountStorage.StoredAccount a = storage.findByNick(nick);
        if (a == null) return new Object[]{ Result.NICK_NOT_FOUND, null };
        String h = sha256(a.salt + (password == null ? "" : password));
        if (!h.equals(a.passwordHash)) return new Object[]{ Result.WRONG_PASSWORD, null };
        String token = newToken();
        storage.saveToken(nick, token);
        return new Object[]{ Result.OK, token };
    }

    public synchronized boolean checkPassword(String nick, String password) {
        AccountStorage.StoredAccount a = storage.findByNick(nick);
        if (a == null) return false;
        return sha256(a.salt + (password == null ? "" : password)).equals(a.passwordHash);
    }

    public boolean validateToken(String nick, String token) {
        if (nick == null || token == null) return false;
        String n = storage.nickByToken(token);
        return n != null && n.equalsIgnoreCase(nick);
    }
    public String nickByToken(String token) { return storage.nickByToken(token); }
    public synchronized void logout(String token) { storage.deleteToken(token); }
    public void shutdown() { storage.close(); }
}
