package protocol;

/** Protocol-independent message. Both wire formats encode/decode to this one class. */
public class Message {
    public String type;   // MSG | ACK | USERS | ERR
    public String id;     // client-generated unique id (used for de-duplication)
    public String from;   // sender (always overwritten by the server)
    public String to;     // username, or "#group" for group chat
    public long ts;       // server timestamp (ms) - defines ordering
    public String text;

    public Message() {}

    public Message(String type, String id, String from, String to, long ts, String text) {
        this.type = type; this.id = id; this.from = from; this.to = to; this.ts = ts; this.text = text;
    }
}
