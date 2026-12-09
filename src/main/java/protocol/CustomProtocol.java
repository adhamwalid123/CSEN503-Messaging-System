package protocol;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Protocol 2: custom compact text protocol (our own design).
 * Frame:  TYPE|ID|FROM|TO|TS|BASE64(TEXT)
 * The text is Base64-encoded so it can never contain the '|' delimiter.
 */
public class CustomProtocol implements Protocol {
    public String name() { return "custom"; }

    public Message decode(String raw) {
        String[] p = raw.split("\\|", -1);          // -1 keeps empty trailing fields
        if (p.length != 6) throw new IllegalArgumentException("expected 6 fields, got " + p.length);
        String text = new String(Base64.getDecoder().decode(p[5]), StandardCharsets.UTF_8);
        return new Message(p[0], p[1], p[2], p[3], Long.parseLong(p[4].isEmpty() ? "0" : p[4]), text);
    }

    public String encode(Message m) {
        String text = Base64.getEncoder().encodeToString(nz(m.text).getBytes(StandardCharsets.UTF_8));
        return String.join("|", nz(m.type), nz(m.id), nz(m.from), nz(m.to), String.valueOf(m.ts), text);
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
