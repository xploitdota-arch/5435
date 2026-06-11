package ru.purple;

import java.sql.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Logger;

/**
 * MySQL-хранилище аккаунтов. Использует встроенный JDBC-драйвер MySQL.
 *
 * Схема:
 *   purple_accounts(nick PK, hash, salt, created_at)
 *   purple_tokens(token PK, nick FK, created_at)
 */
public class MysqlAccountStorage implements AccountStorage {

    private final String url;
    private final String user;
    private final String password;
    private final Logger log;

    private Connection conn;

    public MysqlAccountStorage(String url, String user, String password, Logger log) throws SQLException {
        this.url = url; this.user = user; this.password = password; this.log = log;
        connect();
        createTablesIfNeeded();
    }

    private synchronized void connect() throws SQLException {
        try {
            // MySQL Connector/J 8+
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (Throwable t) {
            try { Class.forName("com.mysql.jdbc.Driver"); } catch (Throwable ignored) {}
        }
        conn = DriverManager.getConnection(url, user, password);
        conn.setAutoCommit(true);
        log.info("MySQL: подключение установлено");
    }

    private synchronized Connection conn() throws SQLException {
        if (conn == null || !conn.isValid(2)) connect();
        return conn;
    }

    private void createTablesIfNeeded() throws SQLException {
        try (Statement st = conn().createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS purple_accounts (" +
                    " nick VARCHAR(32) PRIMARY KEY," +
                    " hash VARCHAR(128) NOT NULL," +
                    " salt VARCHAR(64) NOT NULL," +
                    " created_at BIGINT NOT NULL" +
                    ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
            st.executeUpdate("CREATE TABLE IF NOT EXISTS purple_tokens (" +
                    " token VARCHAR(64) PRIMARY KEY," +
                    " nick  VARCHAR(32) NOT NULL," +
                    " created_at BIGINT NOT NULL," +
                    " INDEX idx_nick (nick)," +
                    " FOREIGN KEY (nick) REFERENCES purple_accounts(nick) ON DELETE CASCADE" +
                    ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        }
    }

    @Override public synchronized StoredAccount findByNick(String nick) {
        if (nick == null) return null;
        try (PreparedStatement ps = conn().prepareStatement(
                "SELECT nick, hash, salt, created_at FROM purple_accounts WHERE LOWER(nick)=LOWER(?)")) {
            ps.setString(1, nick);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new StoredAccount(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4));
                }
            }
        } catch (SQLException e) { log.warning("MySQL findByNick: " + e.getMessage()); }
        return null;
    }
    @Override public boolean exists(String nick) { return findByNick(nick) != null; }

    @Override public synchronized void insert(StoredAccount a) {
        try (PreparedStatement ps = conn().prepareStatement(
                "INSERT INTO purple_accounts (nick, hash, salt, created_at) VALUES (?,?,?,?)")) {
            ps.setString(1, a.nick); ps.setString(2, a.passwordHash); ps.setString(3, a.salt); ps.setLong(4, a.createdAt);
            ps.executeUpdate();
        } catch (SQLException e) { log.warning("MySQL insert: " + e.getMessage()); }
    }

    @Override public synchronized void updatePassword(String nick, String hash, String salt) {
        try (PreparedStatement ps = conn().prepareStatement(
                "UPDATE purple_accounts SET hash=?, salt=? WHERE LOWER(nick)=LOWER(?)")) {
            ps.setString(1, hash); ps.setString(2, salt); ps.setString(3, nick);
            ps.executeUpdate();
        } catch (SQLException e) { log.warning("MySQL updatePassword: " + e.getMessage()); }
    }

    @Override public synchronized void saveToken(String nick, String token) {
        try (PreparedStatement ps = conn().prepareStatement(
                "INSERT INTO purple_tokens (token, nick, created_at) VALUES (?, " +
                "(SELECT nick FROM purple_accounts WHERE LOWER(nick)=LOWER(?)), ?)")) {
            ps.setString(1, token); ps.setString(2, nick); ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
        } catch (SQLException e) { log.warning("MySQL saveToken: " + e.getMessage()); }
    }
    @Override public synchronized void deleteToken(String token) {
        try (PreparedStatement ps = conn().prepareStatement("DELETE FROM purple_tokens WHERE token=?")) {
            ps.setString(1, token); ps.executeUpdate();
        } catch (SQLException e) { log.warning("MySQL deleteToken: " + e.getMessage()); }
    }
    @Override public synchronized String nickByToken(String token) {
        if (token == null) return null;
        try (PreparedStatement ps = conn().prepareStatement("SELECT nick FROM purple_tokens WHERE token=?")) {
            ps.setString(1, token);
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) return rs.getString(1); }
        } catch (SQLException e) { log.warning("MySQL nickByToken: " + e.getMessage()); }
        return null;
    }
    @Override public synchronized List<String> allTokensFor(String nick) {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = conn().prepareStatement("SELECT token FROM purple_tokens WHERE LOWER(nick)=LOWER(?)")) {
            ps.setString(1, nick);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getString(1)); }
        } catch (SQLException e) { log.warning("MySQL allTokensFor: " + e.getMessage()); }
        return out;
    }
    @Override public synchronized void close() {
        try { if (conn != null) conn.close(); } catch (SQLException ignored) {}
        conn = null;
    }
}
