package protocol;

/** An application-layer protocol: defines how a Message is written to / read from a text frame. */
public interface Protocol {
    String name();
    Message decode(String raw);          // throws on malformed input
    String encode(Message m);
}
