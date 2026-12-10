# CSEN 503 — Real-Time Messaging System
## Design and performance report

**Winter 2026 · Current implementation · Team report source**

### 1. System design

- **Topology:** A Java 17+ laptop hosts HTTP on port 8080 and a Java-WebSocket endpoint on port 8081. Phone and laptop browsers connect over the same Wi-Fi using WebSocket over TCP.
- **Concurrency and connection health:** Each browser owns an independent server session. The client sends a `PING` every two seconds; if no `PONG` arrives for eight seconds, it marks itself offline and closes the stale socket so the existing reconnect loop can retry. Heartbeat frames are excluded from traffic counters. A closed socket is removed without stopping other sessions.
- **Message model:** Every frame contains `type`, `id`, `from`, `to`, `ts`, and `text`. The server validates message type and destination, replaces the sender and timestamp with server values, stores accepted messages, and then routes them.
- **Reliability:** A client-generated ID identifies each message. The server persists a new ID before acknowledging it; duplicate IDs are acknowledged but not stored or routed twice. Clients retain unacknowledged messages and resend them after re-authenticating on reconnect.
- **Persistence:** SQLite stores accounts, salted password hashes, group membership, and message history. On login the server restores private history plus only the history of groups the account belongs to.

### 2. Application-layer protocols

| Protocol | Wire format | Encoding and trade-offs |
|---|---|---|
| JSON | JSON object with `type`, `id`, `from`, `to`, `ts`, `text` | Readable and naturally supports Unicode, quotes, delimiters, and newlines; field names add overhead. |
| Custom | `TYPE\|ID\|FROM\|TO\|TS\|BASE64(TEXT)` | Compact field structure; Base64 prevents message text from colliding with `\|`, but expands text and is not encryption. |

- Both protocols support the complete chat. The client chooses one when opening its WebSocket.
- Control types include `REGISTER`, `LOGIN`, `AUTH_OK`, `USERS`, `GROUPS`, `GROUP_CREATE`, `GROUP_CREATED`, `PING`, `PONG`, and `ERR`; chat data uses `MSG` and `ACK`.
- `id` is a client-generated deduplication key; `from` is the authenticated account; `to` is a username or `#group`; `ts` is the server timestamp in milliseconds; `text` is the message body or control data.
- Username syntax is 2–20 ASCII letters, digits, or underscores. Group names are 1–20 letters, digits, or underscores, with single spaces permitted between words.

### 3. Selected additional features

- **Registration and persistent history**
  - Users choose a unique username and an 8–128 character password.
  - The server stores a per-account random salt and a PBKDF2-HMAC-SHA-256 hash (210,000 iterations); it does not store plaintext passwords.
  - Authentication completes before a connection is counted as active or can send messages.
  - History survives server restarts and is synchronized after a user reconnects. Existing pre-authentication accounts can claim their name once by registering a password.
  - **Limit:** This is a local-network course project, not a production identity provider. `ws://` does not encrypt credentials or messages in transit.
- **Group chat**
  - The creator chooses a name and at least two other registered members. Group names and memberships persist in SQLite.
  - The server accepts group messages only from members and sends/stores them for group members. A member who was offline receives stored group messages on the next login; the client deduplicates by ID.
  - `#general` is intentionally shared with all registered accounts.
  - **Limit:** Membership is fixed at creation; there is no later add/remove-member or invitation-acceptance flow.
- **End-to-end encryption:** AES-256-GCM is an optional browser bonus feature. Participants enter the same shared passphrase out-of-band; the browser derives a 256-bit key with PBKDF2-SHA-256 and unique random 96-bit IVs. The Java server stores and relays the ciphertext. It never receives or logs the passphrase or plaintext. A wrong passphrase produces an explicit decryption warning.
- UDP transport, peer-to-peer transport, and a native client are alternative rubric features and are not claimed as implemented.

### 4. Performance evaluation

- **Environment:** Windows 11 laptop; OpenJDK 25; server and browser client on the same laptop using `localhost`; one authenticated browser WebSocket client; direct messages to that same test account; no Wi-Fi distance or multi-phone load.
- **Payload:** 200 ASCII bytes. RTT is measured from client send to server `ACK`. Each protocol used 20 sequential RTT samples. Throughput used three separate bursts of 100 messages; the reported rate is the median burst rate after all ACKs arrived. Frame size used 20 fixed-length message IDs per protocol; byte counts are UTF-8 application-frame bytes and exclude WebSocket/TCP/IP headers.
- **Results from this run:**

| Metric | JSON | Custom | Interpretation |
|---|---:|---:|---|
| Mean RTT (20 samples) | 3.16 ms | 3.16 ms | Similar local round-trip latency in this run. |
| RTT p95 (20 samples) | 4.1 ms | 3.9 ms | Both remained below 5 ms on loopback; not a Wi-Fi estimate. |
| Median throughput (3 × 100-message bursts) | 560.9 msg/s | 524.7 msg/s | Custom was about 6.5% slower in this sample; this small localhost run is sensitive to scheduling and storage noise. |
| Mean encoded frame size (20 frames, 200-byte body) | 283 B | 303 B | All 20 frames per protocol had the same size; Custom used 20 B (about 7.1%) more because of Base64. |

- **Conclusion:** Latency was effectively the same at this scale. The custom format did not reduce bytes for a 200-byte body, and its measured throughput was slightly lower. Repeat with at least 10 samples per condition on the intended phones and hotspot; include client count, Wi-Fi distance, and protocol in the new results.

### 5. Additional-feature comparison: group chat

- **Method:** With the server on the same Windows 11 laptop, three authenticated Node.js 24.18 WebSocket clients used JSON and sent 200-byte ASCII messages. For each mode, 30 sequential sends were timed from sender `send()` until the last intended remote recipient received the message. Direct messages had one remote recipient; group messages went to two remote members in the same three-member group. These are localhost server-delivery timings, not phone rendering or Wi-Fi measurements.
- **Results from this run:**

| Delivery mode | Remote recipients | Median delivery time (30 samples) | p95 delivery time |
|---|---:|---:|---:|
| Direct message | 1 | 3.560 ms | 5.022 ms |
| Group message | 2 | 3.725 ms | 4.870 ms |

- **Interpretation:** Group delivery's median was 0.165 ms (4.6%) higher while delivering to one additional recipient. Its p95 was 0.152 ms lower in this small localhost run; the small sample does not establish performance over Wi-Fi.
- **Reproducibility:** Run `mvn test`, start the server with `mvn compile exec:java`, then run `node tests/group-chat-benchmark.mjs`. The benchmark creates temporary accounts and group data and removes them afterward. Use `/metrics.html` for live server counters. Before assessment, measure the real phone/hotspot setup; localhost results must not be presented as Wi-Fi results.
