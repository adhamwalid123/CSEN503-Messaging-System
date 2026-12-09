package service;

import database.Database;
import monitoring.Metrics;
import org.java_websocket.WebSocket;
import protocol.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

/** Core logic: authentication, sessions, persistence, routing, and metrics. */
public class ChatService {
    private static final Pattern USER = Pattern.compile("[A-Za-z0-9_]{2,20}");
    private static final Pattern TARGET =
            Pattern.compile("#(?=.{1,20}$)[A-Za-z0-9_]+(?: [A-Za-z0-9_]+)*|[A-Za-z0-9_]{2,20}");
    private static final int MIN_PASSWORD_LENGTH = 8;
    private static final int MAX_PASSWORD_LENGTH = 128;
    private static final int MAX_GROUP_MEMBERS = 100;

    private record Session(String user, Protocol proto, boolean authenticated) {}

    private final Map<WebSocket, Session> sessions = new ConcurrentHashMap<>();
    private final Database db;
    private final Metrics metrics;

    public ChatService(Database db, Metrics metrics) {
        this.db = db;
        this.metrics = metrics;
    }

    /** A socket is not counted as active until its account has authenticated. */
    public void onOpen(WebSocket ws, String user, Protocol proto) {
        if (user == null || !USER.matcher(user).matches()) {
            try {
                ws.send(proto.encode(err("Invalid username (2-20 letters, digits, or underscores).")));
            } catch (Exception e) {
                metrics.errors.incrementAndGet();
            }
            ws.close(1008, "invalid username");
            return;
        }
        sessions.put(ws, new Session(user, proto, false));
    }

    /** A socket closed. Only an authenticated session affects the active count. */
    public void onClose(WebSocket ws) {
        Session session = sessions.remove(ws);
        if (session != null && session.authenticated()) metrics.active.decrementAndGet();
    }

    public void onRaw(WebSocket ws, String raw) {
        Session session = sessions.get(ws);
        if (session == null) return;

        Message message;
        try {
            message = session.proto().decode(raw);
            if (message == null || message.type == null) throw new IllegalArgumentException("empty frame");
        } catch (Exception e) {
            recordIncoming(session, raw);
            metrics.errors.incrementAndGet();
            send(ws, err("Malformed frame."));
            return;
        }

        if (!"PING".equals(message.type)) recordIncoming(session, raw);
        if (!session.authenticated()) {
            authenticate(ws, session, message);
            return;
        }
        if ("PING".equals(message.type)) {
            send(ws, new Message("PONG", message.id, "server", session.user(),
                    System.currentTimeMillis(), ""), false);
            return;
        }
        if ("GROUP_CREATE".equals(message.type)) {
            createGroup(ws, session, message);
            return;
        }
        if (!"MSG".equals(message.type)) return;
        acceptMessage(ws, session, message);
    }

    private void authenticate(WebSocket ws, Session session, Message message) {
        boolean register = "REGISTER".equals(message.type);
        if (!register && !"LOGIN".equals(message.type)) {
            reject(ws, "Please log in or create an account first.");
            return;
        }
        if (message.text == null || message.text.length() < MIN_PASSWORD_LENGTH
                || message.text.length() > MAX_PASSWORD_LENGTH) {
            reject(ws, "Password must be 8-128 characters.");
            return;
        }

        boolean accepted = register
                ? db.registerUser(session.user(), message.text)
                : db.authenticateUser(session.user(), message.text);
        if (!accepted) {
            metrics.errors.incrementAndGet();
            send(ws, err(register
                    ? "That username is already registered. Please log in instead."
                    : "Username or password is incorrect."));
            return;
        }

        Session authenticated = new Session(session.user(), session.proto(), true);
        sessions.put(ws, authenticated);
        metrics.active.incrementAndGet();
        metrics.totalConnections.incrementAndGet();
        send(ws, new Message("AUTH_OK", null, "server", session.user(), System.currentTimeMillis(), ""));

        for (Message previous : db.historyFor(session.user())) send(ws, previous);
        sendGroups(ws, session.user());
        broadcastUsers();
    }

    private void createGroup(WebSocket ws, Session session, Message message) {
        if (message.to == null || !message.to.startsWith("#")
                || !TARGET.matcher(message.to).matches() || "#general".equals(message.to)
                || message.text == null || message.text.length() > MAX_GROUP_MEMBERS * 21) {
            reject(ws, "Invalid group name or member list.");
            return;
        }

        String[] names = message.text.split(",", -1);
        if (names.length < 2 || names.length > MAX_GROUP_MEMBERS - 1) {
            reject(ws, "A group needs at least two other members.");
            return;
        }
        List<String> invitees = new ArrayList<>();
        Set<String> unique = new HashSet<>();
        for (String name : names) {
            String member = name.trim();
            if (!USER.matcher(member).matches() || member.equals(session.user()) || !unique.add(member)) {
                reject(ws, "Choose distinct registered usernames other than your own.");
                return;
            }
            invitees.add(member);
        }

        if (!db.createGroup(message.to, session.user(), invitees)) {
            reject(ws, "That group name is already in use, or a member is not registered.");
            return;
        }

        send(ws, new Message("GROUP_CREATED", message.id, "server", message.to,
                System.currentTimeMillis(), ""));
        for (Map.Entry<WebSocket, Session> entry : sessions.entrySet()) {
            Session recipient = entry.getValue();
            if (recipient.authenticated() && db.isGroupMember(message.to, recipient.user())) {
                sendGroups(entry.getKey(), recipient.user());
            }
        }
    }

    private void acceptMessage(WebSocket ws, Session session, Message message) {
        if (message.id == null || message.id.isBlank() || message.id.length() > 64
                || message.text == null || message.text.isBlank() || message.text.length() > 2000
                || message.to == null || !TARGET.matcher(message.to).matches()) {
            metrics.errors.incrementAndGet();
            send(ws, err("Invalid message."));
            return;
        }
        if (message.to.startsWith("#") && !db.isGroupMember(message.to, session.user())) {
            reject(ws, "You are not a member of that group.");
            return;
        }
        if (!message.to.startsWith("#") && !db.users().contains(message.to)) {
            reject(ws, "That user is not registered.");
            return;
        }

        message.from = session.user();
        message.ts = System.currentTimeMillis();
        boolean fresh = db.saveMessage(message);
        send(ws, new Message("ACK", message.id, "server", message.from, message.ts, ""));
        if (!fresh) {
            metrics.duplicates.incrementAndGet();
            return;
        }

        List<String> recipients = message.to.startsWith("#")
                ? db.groupMembers(message.to)
                : List.of(message.from, message.to);
        Set<String> recipientSet = new HashSet<>(recipients);
        for (Map.Entry<WebSocket, Session> entry : sessions.entrySet()) {
            Session connected = entry.getValue();
            if (connected.authenticated() && recipientSet.contains(connected.user())) {
                send(entry.getKey(), message);
            }
        }
    }

    private void reject(WebSocket ws, String text) {
        metrics.errors.incrementAndGet();
        send(ws, err(text));
    }

    private void sendGroups(WebSocket ws, String user) {
        send(ws, new Message("GROUPS", null, "server", user, System.currentTimeMillis(),
                String.join(",", db.groupsFor(user))));
    }

    private void broadcastUsers() {
        Message users = new Message("USERS", null, "server", null, System.currentTimeMillis(),
                String.join(",", db.users()));
        for (Map.Entry<WebSocket, Session> entry : sessions.entrySet()) {
            if (entry.getValue().authenticated()) send(entry.getKey(), users);
        }
    }

    private void send(WebSocket ws, Message message) {
        send(ws, message, true);
    }

    private void send(WebSocket ws, Message message, boolean countMetrics) {
        Session session = sessions.get(ws);
        if (session == null || !ws.isOpen()) return;
        try {
            String out = session.proto().encode(message);
            ws.send(out);
            if (countMetrics) {
                metrics.messagesOut.incrementAndGet();
                metrics.bytesOut.addAndGet(out.length());
            }
        } catch (Exception e) {
            metrics.errors.incrementAndGet();
        }
    }

    private void recordIncoming(Session session, String raw) {
        metrics.messagesIn.incrementAndGet();
        metrics.bytesIn.addAndGet(raw.length());
        metrics.byProtocol.computeIfAbsent(session.proto().name(), k -> new LongAdder()).increment();
    }

    private static Message err(String text) {
        return new Message("ERR", null, "server", null, System.currentTimeMillis(), text);
    }
}
