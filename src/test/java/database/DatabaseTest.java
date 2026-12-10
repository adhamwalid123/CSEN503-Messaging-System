package database;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import protocol.Message;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class DatabaseTest {
    private static final String PASSWORD = "correct horse battery staple";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void registrationStoresAHashAndRejectsWrongPassword() throws Exception {
        Path file = temporaryFolder.newFile("accounts.db").toPath();
        Database database = new Database(file.toString());

        assertTrue(database.registerUser("alice", PASSWORD));
        assertFalse(database.registerUser("alice", "another password"));
        assertTrue(database.authenticateUser("alice", PASSWORD));
        assertFalse(database.authenticateUser("alice", "wrong password"));
        assertEquals(List.of("alice"), database.users());

        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT password_salt, password_hash FROM users WHERE name = 'alice'")) {
            assertTrue(result.next());
            assertNotEquals(PASSWORD, result.getString("password_hash"));
            assertNotEquals(PASSWORD, result.getString("password_salt"));
        }
    }

    @Test
    public void groupHistoryIsVisibleOnlyToMembersAndDirectChatStaysSeparate() throws Exception {
        Database database = new Database(temporaryFolder.newFile("groups.db").getAbsolutePath());
        database.registerUser("alice", PASSWORD);
        database.registerUser("bob", PASSWORD);
        database.registerUser("carol", PASSWORD);
        database.registerUser("dave", PASSWORD);

        assertTrue(database.createGroup("#the boys", "alice", List.of("bob", "carol")));
        assertFalse(database.createGroup("#the boys", "alice", List.of("bob", "carol")));
        assertFalse(database.createGroup("#other", "alice", List.of("missing")));
        assertTrue(database.isGroupMember("#the boys", "bob"));
        assertFalse(database.isGroupMember("#the boys", "dave"));

        Message groupMessage = new Message("MSG", "group-1", "alice", "#the boys", 1, "hello group");
        assertTrue(database.saveMessage(groupMessage));
        assertFalse(database.saveMessage(groupMessage));
        database.saveMessage(new Message("MSG", "private-1", "alice", "bob", 2, "hello bob"));
        database.saveMessage(new Message("MSG", "public-1", "carol", "#general", 3, "hello everyone"));

        Database restored = new Database(temporaryFolder.getRoot().toPath().resolve("groups.db").toString());
        assertTrue(restored.isGroupMember("#the boys", "bob"));
        Set<String> bobHistory = restored.historyFor("bob").stream().map(m -> m.id).collect(Collectors.toSet());
        Set<String> daveHistory = restored.historyFor("dave").stream().map(m -> m.id).collect(Collectors.toSet());
        assertTrue(bobHistory.containsAll(Set.of("group-1", "private-1", "public-1")));
        assertFalse(daveHistory.contains("group-1"));
        assertFalse(daveHistory.contains("private-1"));
        assertTrue(daveHistory.contains("public-1"));
    }

    @Test
    public void firstRegistrationCanClaimALegacyAccountWithoutLosingHistory() throws Exception {
        Path file = temporaryFolder.newFile("legacy.db").toPath();
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE users(name TEXT PRIMARY KEY)");
            statement.execute("INSERT INTO users(name) VALUES('alice')");
            statement.execute("CREATE TABLE messages(id TEXT PRIMARY KEY, sender TEXT, recipient TEXT, ts INTEGER, body TEXT)");
            statement.execute("INSERT INTO messages VALUES('old-1','alice','bob',1,'saved before auth')");
        }

        Database database = new Database(file.toString());
        assertTrue(database.registerUser("alice", PASSWORD));
        assertTrue(database.authenticateUser("alice", PASSWORD));
        assertEquals("old-1", database.historyFor("alice").get(0).id);
    }
}
