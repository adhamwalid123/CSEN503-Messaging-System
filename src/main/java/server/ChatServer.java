package server;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import protocol.*;
import service.ChatService;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** WebSocket (TCP) endpoint. Client URL: ws://HOST:8081/?user=alice&protocol=json|custom */
public class ChatServer extends WebSocketServer {
    private final ChatService service;
    private final Map<String, Protocol> protocols =
            Map.of("json", new JsonProtocol(), "custom", new CustomProtocol());

    public ChatServer(int port, ChatService service) {
        super(new InetSocketAddress(port));
        this.service = service;
        setReuseAddr(true);
    }

    @Override public void onOpen(WebSocket conn, ClientHandshake hs) {
        Map<String, String> q = query(hs.getResourceDescriptor());
        Protocol p = protocols.getOrDefault(q.getOrDefault("protocol", "json"), protocols.get("json"));
        service.onOpen(conn, q.get("user"), p);
    }
    @Override public void onClose(WebSocket conn, int code, String reason, boolean remote) { service.onClose(conn); }
    @Override public void onMessage(WebSocket conn, String message) { service.onRaw(conn, message); }
    @Override public void onError(WebSocket conn, Exception ex) { System.err.println("WebSocket error: " + ex); }
    @Override public void onStart() { System.out.println("WebSocket server listening on port " + getPort()); }

    private static Map<String, String> query(String resource) {
        Map<String, String> out = new HashMap<>();
        int i = resource.indexOf('?');
        if (i < 0) return out;
        for (String kv : resource.substring(i + 1).split("&")) {
            String[] p = kv.split("=", 2);
            if (p.length == 2) out.put(p[0], URLDecoder.decode(p[1], StandardCharsets.UTF_8));
        }
        return out;
    }
}
