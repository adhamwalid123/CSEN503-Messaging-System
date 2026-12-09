package protocol;

import com.google.gson.Gson;

/** Protocol 1: JSON, e.g. {"type":"MSG","id":"x","to":"bob","text":"hi"}. */
public class JsonProtocol implements Protocol {
    private static final Gson GSON = new Gson();
    public String name() { return "json"; }
    public Message decode(String raw) { return GSON.fromJson(raw, Message.class); }
    public String encode(Message m) { return GSON.toJson(m); }
}
