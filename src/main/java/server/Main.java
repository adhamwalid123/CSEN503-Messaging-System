package server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import database.Database;
import monitoring.Metrics;
import service.ChatService;

import java.io.IOException;
import java.io.OutputStream;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Collections;

/** Starts: HTTP :8080 (serves ./frontend and /metrics) and WebSocket :8081 (chat). Run from the repo root. */
public class Main {
    static final Path ROOT = Paths.get("frontend").toAbsolutePath().normalize();

    public static void main(String[] args) throws Exception {
        Metrics metrics = new Metrics();
        Database db = new Database("database/chat.db");
        ChatService service = new ChatService(db, metrics);

        new ChatServer(8081, service).start();

        HttpServer http = HttpServer.create(new InetSocketAddress(8080), 0);
        http.createContext("/metrics", ex -> reply(ex, 200, "application/json", metrics.toJson().getBytes(StandardCharsets.UTF_8)));
        http.createContext("/", Main::serveStatic);
        http.start();

        System.out.println("Open on the phones:");
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
            for (InetAddress a : Collections.list(ni.getInetAddresses()))
                if (a instanceof Inet4Address && !a.isLoopbackAddress())
                    System.out.println("  http://" + a.getHostAddress() + ":8080   (metrics: /metrics.html)");
    }

    private static void serveStatic(HttpExchange ex) throws IOException {
        String p = ex.getRequestURI().getPath();
        if (p.equals("/")) p = "/index.html";
        Path f = ROOT.resolve(p.substring(1)).normalize();
        if (!f.startsWith(ROOT) || !Files.isRegularFile(f)) { reply(ex, 404, "text/plain", "Not found".getBytes()); return; }
        String type = p.endsWith(".html") ? "text/html; charset=utf-8" : p.endsWith(".js") ? "text/javascript"
                    : p.endsWith(".css") ? "text/css" : "application/octet-stream";
        reply(ex, 200, type, Files.readAllBytes(f));
    }

    private static void reply(HttpExchange ex, int code, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(code, body.length);
        try (OutputStream o = ex.getResponseBody()) { o.write(body); }
    }
}
