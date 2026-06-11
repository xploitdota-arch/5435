package ru.purple;

import java.util.List;

/**
 * Абстракция хранилища аккаунтов. Реализации:
 *   - JsonAccountStorage  (по умолчанию)
 *   - MysqlAccountStorage (если включён в config.yml)
 */
public interface AccountStorage {

    class StoredAccount {
        public String nick;
        public String passwordHash;
        public String salt;
        public long createdAt;
        public StoredAccount(String nick, String hash, String salt, long createdAt) {
            this.nick = nick; this.passwordHash = hash; this.salt = salt; this.createdAt = createdAt;
        }
    }

    StoredAccount findByNick(String nick);
    boolean exists(String nick);
    void insert(StoredAccount account);
    void updatePassword(String nick, String hash, String salt);
    void saveToken(String nick, String token);
    void deleteToken(String token);
    String nickByToken(String token);
    List<String> allTokensFor(String nick);
    void close();
}
