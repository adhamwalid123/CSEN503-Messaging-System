package monitoring;

import com.google.gson.Gson;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Real-time server statistics, exposed as JSON at /metrics. */
public class Metrics {
    public final AtomicInteger active = new AtomicInteger();
    public final AtomicLong totalConnections = new AtomicLong(), messagesIn = new AtomicLong(),
            messagesOut = new AtomicLong(), bytesIn = new AtomicLong(), bytesOut = new AtomicLong(),
            duplicates = new AtomicLong(), errors = new AtomicLong();
    public final ConcurrentHashMap<String, LongAdder> byProtocol = new ConcurrentHashMap<>();

    private final long start = System.currentTimeMillis();
    private volatile double inPerSec, outPerSec, bytesInPerSec, bytesOutPerSec;   // last-second rates

    public Metrics() {
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "metrics-sampler"); t.setDaemon(true); return t; });
        long[] last = new long[4];
        ex.scheduleAtFixedRate(() -> {
            long a = messagesIn.get(), b = messagesOut.get(), c = bytesIn.get(), d = bytesOut.get();
            inPerSec = a - last[0]; outPerSec = b - last[1]; bytesInPerSec = c - last[2]; bytesOutPerSec = d - last[3];
            last[0] = a; last[1] = b; last[2] = c; last[3] = d;
        }, 1, 1, TimeUnit.SECONDS);
    }

    public String toJson() {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("uptimeSec", (System.currentTimeMillis() - start) / 1000);
        o.put("activeConnections", active.get());
        o.put("totalConnections", totalConnections.get());
        o.put("messagesIn", messagesIn.get());
        o.put("messagesOut", messagesOut.get());
        o.put("messagesInPerSec", inPerSec);
        o.put("messagesOutPerSec", outPerSec);
        o.put("bytesIn", bytesIn.get());
        o.put("bytesOut", bytesOut.get());
        o.put("bytesInPerSec", bytesInPerSec);
        o.put("bytesOutPerSec", bytesOutPerSec);
        o.put("duplicatesDropped", duplicates.get());
        o.put("errors", errors.get());
        Map<String, Long> p = new LinkedHashMap<>();
        byProtocol.forEach((k, v) -> p.put(k, v.sum()));
        o.put("framesByProtocol", p);
        return new Gson().toJson(o);
    }
}
