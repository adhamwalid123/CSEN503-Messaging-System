package database;

import protocol.Message;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** SQLite persistence: accounts, group membership, and message history. */
public class Database {
    private static final int PASSWORD_ITERATIONS = 210_000;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Connection conn;

    public Database(String file) {
        try {
            conn = DriverManager.getConnection("jdbc:sqlite:" + file);
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS users(name TEXT PRIMARY KEY, password_salt TEXT, password_hash TEXT)");
                s.execute("CREATE TABLE IF NOT EXISTS messages(" +
                        "id TEXT PRIMARY KEY, sender TEXT, recipient TEXT, ts INTEGER, body TEXT)");
            }
            ensureUserColumn("password_salt");
            ensureUserColumn("password_hash");

            boolean migrateLegacyGroups = !tableExists("group_members");
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TABLE IF NOT EXISTS chat_groups(name TEXT PRIMARY KEY, created_by TEXT NOT NULL)");
                s.execute("CREATE TABLE IF NOT EXISTS group_members(" +
                        "group_name TEXT NOT NULL, user_name TEXT NOT NULL, PRIMARY KEY(group_name, user_name))");
                if (migrateLegacyGroups) {
                    s.execute("INSERT OR IGNORE INTO chat_groups(name, created_by) " +
                            "SELECT DISTINCT recipient, 'legacy' FROM messages " +
                            "WHERE recipient LIKE '#%' AND recipient <> '#general'");
                    s.execute("INSERT OR IGNORE INTO group_members(group_name, user_name) " +
                            "SELECT g.name, u.name FROM chat_groups g CROSS JOIN users u WHERE g.created_by = 'legacy'");
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized boolean registerUser(String name, String password) {
        char[] chars = password.toCharArray();
        try {
            byte[] salt = new byte[SALT_BYTES];
            RANDOM.nextBytes(salt);
            String encodedSalt = Base64.getEncoder().encodeToString(salt);
            String encodedHash = Base64.getEncoder().encodeToString(derive(chars, salt));

            try (PreparedStatement query = conn.prepareStatement(
                    "SELECT password_hash FROM users WHERE name = ?")) {
                query.setString(1, name);
                try (ResultSet result = query.executeQuery()) {
                    if (result.next()) {
                        if (result.getString(1) != null) return false;
                        try (PreparedStatement claim = conn.prepareStatement(
                                "UPDATE users SET password_salt = ?, password_hash = ? " +
                                        "WHERE name = ? AND password_hash IS NULL")) {
                            claim.setString(1, encodedSalt);
                            claim.setString(2, encodedHash);
                            claim.setString(3, name);
                            return claim.executeUpdate() == 1;
                        }
                    }
                }
            }

            try (PreparedStatement insert = conn.prepareStatement(
                    "INSERT INTO users(name, password_salt, password_hash) VALUES(?,?,?)")) {
                insert.setString(1, name);
                insert.setString(2, encodedSalt);
                insert.setString(3, encodedHash);
                insert.executeUpdate();
                return true;
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    public synchronized boolean authenticateUser(String name, String password) {
        char[] chars = password.toCharArray();
        try (PreparedStatement query = conn.prepareStatement(
                "SELECT password_salt, password_hash FROM users WHERE name = ?")) {
            query.setString(1, name);
            try (ResultSet result = query.executeQuery()) {
                if (!result.next()) return false;
                String encodedSalt = result.getString(1);
                String encodedHash = result.getString(2);
                if (encodedSalt == null || encodedHash == null) return false;
                byte[] salt = Base64.getDecoder().decode(encodedSalt);
                byte[] expected = Base64.getDecoder().decode(encodedHash);
                return MessageDigest.isEqual(expected, derive(chars, salt));
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        } finally {
            Arrays.fill(chars, '\0');
        }
    }

    public synchronized List<String> users() {
        List<String> out = new ArrayList<>();
        try (Statement s = conn.createStatement();
             ResultSet r = s.executeQuery("SELECT name FROM users WHERE password_hash IS NOT NULL ORDER BY name")) {
            while (r.next()) out.add(r.getString(1));
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return out;
    }

    public synchronized boolean createGroup(String name, String creator, List<String> invitees) {
        Set<String> members = new LinkedHashSet<>(invitees);
        members.add(creator);
        try {
            conn.setAutoCommit(false);
            try (PreparedStatement groupCheck = conn.prepareStatement(
                    "SELECT 1 FROM chat_groups WHERE name = ?")) {
                groupCheck.setString(1, name);
                try (ResultSet result = groupCheck.executeQuery()) {
                    if (result.next()) {
                        conn.rollback();
                        return false;
                    }
                }
            }

            try (PreparedStatement userCheck = conn.prepareStatement(
                    "SELECT 1 FROM users WHERE name = ? AND password_hash IS NOT NULL");
                 PreparedStatement insertGroup = conn.prepareStatement(
                         "INSERT INTO chat_groups(name, created_by) VALUES(?,?)");
                 PreparedStatement insertMember = conn.prepareStatement(
                         "INSERT INTO group_members(group_name, user_name) VALUES(?,?)")) {
                for (String member : members) {
                    userCheck.setString(1, member);
                    try (ResultSet result = userCheck.executeQuery()) {
                        if (!result.next()) {
                            conn.rollback();
                            return false;
                        }
                    }
                }
                insertGroup.setString(1, name);
                insertGroup.setString(2, creator);
                insertGroup.executeUpdate();
                for (String member : members) {
                    insertMember.setString(1, name);
                    insertMember.setString(2, member);
                    insertMember.executeUpdate();
                }
                conn.commit();
                return true;
            }
        } catch (SQLException e) {
            try {
                conn.rollback();
            } catch (SQLException rollbackError) {
                e.addSuppressed(rollbackError);
            }
            throw new RuntimeException(e);
        } finally {
            try {
                conn.setAutoCommit(true);
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }
    }

    public synchronized boolean isGroupMember(String group, String user) {
        if ("#general".equals(group)) return true;
        try (PreparedStatement query = conn.prepareStatement(
                "SELECT 1 FROM group_members WHERE group_name = ? AND user_name = ?")) {
            query.setString(1, group);
            query.setString(2, user);
            try (ResultSet result = query.executeQuery()) {
                return result.next();
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    public synchronized List<String> groupsFor(String user) {
        List<String> out = new ArrayList<>();
        try (PreparedStatement query = conn.prepareStatement(
                "SELECT group_name FROM group_members WHERE user_name = ? ORDER BY group_name")) {
            query.setString(1, user);
            try (ResultSet result = query.executeQuery()) {
                while (result.next()) out.add(result.getString(1));
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return out;
    }

    public synchronized List<String> groupMembers(String group) {
        if ("#general".equals(group)) return users();
        List<String> out = new ArrayList<>();
        try (PreparedStatement query = conn.prepareStatement(
                "SELECT user_name FROM group_members WHERE group_name = ? ORDER BY user_name")) {
            query.setString(1, group);
            try (ResultSet result = query.executeQuery()) {
                while (result.next()) out.add(result.getString(1));
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return out;
    }

    /** @return true if stored, false if a message with this id already exists (duplicate -> no duplication). */
    public synchronized boolean saveMessage(Message m) {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT OR IGNORE INTO messages(id,sender,recipient,ts,body) VALUES(?,?,?,?,?)")) {
            ps.setString(1, m.id);
            ps.setString(2, m.from);
            ps.setString(3, m.to);
            ps.setLong(4, m.ts);
            ps.setString(5, m.text);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
    }

    /** Everything this user sent or received, plus history for groups they belong to. */
    public synchronized List<Message> historyFor(String user) {
        List<Message> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id,sender,recipient,ts,body FROM messages " +
                        "WHERE sender = ? OR recipient = ? OR recipient = '#general' OR recipient IN " +
                        "(SELECT group_name FROM group_members WHERE user_name = ?) ORDER BY ts")) {
            ps.setString(1, user);
            ps.setString(2, user);
            ps.setString(3, user);
            try (ResultSet r = ps.executeQuery()) {
                while (r.next()) out.add(new Message(
                        "MSG", r.getString(1), r.getString(2), r.getString(3), r.getLong(4), r.getString(5)));
            }
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        return out;
    }

    private void ensureUserColumn(String column) throws SQLException {
        boolean found = false;
        try (Statement s = conn.createStatement(); ResultSet result = s.executeQuery("PRAGMA table_info(users)")) {
            while (result.next()) {
                if (column.equals(result.getString("name"))) found = true;
            }
        }
        if (!found) {
            try (Statement s = conn.createStatement()) {
                s.execute("ALTER TABLE users ADD COLUMN " + column + " TEXT");
            }
        }
    }

    private boolean tableExists(String table) throws SQLException {
        try (PreparedStatement query = conn.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?")) {
            query.setString(1, table);
            try (ResultSet result = query.executeQuery()) {
                return result.next();
            }
        }
    }

    private static byte[] derive(char[] password, byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, PASSWORD_ITERATIONS, HASH_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Password hashing is unavailable", e);
        } finally {
            spec.clearPassword();
        }
    }
}
