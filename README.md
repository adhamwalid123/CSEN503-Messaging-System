# CSEN503 Real-Time Messaging System

A Java client-server chat for phones and laptops on the same Wi-Fi network. The browser client connects to the Java server over WebSocket/TCP.

## Run

Requires JDK 17+ and Maven 3. From the repository root:

```powershell
java -version
mvn -version
mvn test
mvn compile exec:java
```

With the server running, reproduce the localhost group-versus-direct delivery comparison using Node.js 24:

```powershell
node tests/group-chat-benchmark.mjs
```

The benchmark creates temporary accounts and group data, then removes them. Its localhost results are not Wi-Fi measurements.

The server prints its local network URL. Open it on each phone or browser on the same Wi-Fi. Allow inbound ports **8080** (web client and metrics) and **8081** (WebSocket) through the laptop firewall.

If PowerShell says `mvn` is not recognized, install the **Binary zip archive** from the [Apache Maven download page](https://maven.apache.org/download.cgi), extract it, and add its `bin` folder to the current session's path. For an installation under `$HOME\tools\apache-maven-3.10.2`, run:

```powershell
$env:Path += ";$HOME\tools\apache-maven-3.10.2\bin"
```

Live server dashboard: `http://<laptop-ip>:8080/metrics.html`

## First use

- Choose **Create account** and use a 2-20 character username (letters, digits, underscores) and an 8-128 character password.
- On other devices, log in with the same account or create accounts for each participant. Passwords are salted and hashed before storage.
- Select JSON or Custom protocol at login. Either protocol works for the complete chat.
- Create a group with a 1-20 character name and at least two other registered usernames. Group members only receive that group's messages; `#general` is shared with all registered users.
- Messages and account data are stored in `database/chat.db`. Offline messages are synced after the client reconnects and authenticates.

## Features and design

- **Transport:** One independent WebSocket/TCP connection per client. A PING/PONG heartbeat detects stale connections; the client marks itself offline after eight seconds without a response and reconnects. Heartbeats are excluded from traffic counters. Closing one socket does not stop the server or other clients.
- **Reliable delivery:** Each client message has a unique ID. The server persists it before ACKing; unacknowledged client messages are retried after reconnect. The ID prevents duplicate storage and display.
- **Offline history:** SQLite stores messages. Login sends private history for that user and group history only for their memberships.
- **Registration:** New accounts use PBKDF2-HMAC-SHA-256 with a per-account random salt. Passwords are not stored in plaintext. Accounts created by older versions can set a password once through registration.
- **Group chat:** Group names and memberships are stored in SQLite. A creator and at least two registered invitees form a group. The server routes and restores group messages only for members.
- **JSON protocol:** JSON message objects use `type`, `id`, `from`, `to`, `ts`, and `text` fields.
- **Custom protocol:** `TYPE|ID|FROM|TO|TS|BASE64(TEXT)`. Base64 protects the text field from the pipe delimiter; it is encoding, not encryption.
- **Metrics:** `/metrics` serves live counters and rates; `/metrics.html` presents connections, message throughput, data volume, errors, duplicates, and protocol counts.
- **Bonus - end-to-end encryption:** Optional AES-256-GCM encryption uses a shared passphrase entered on each phone. The passphrase is derived locally with PBKDF2 and is never sent to the Java server; the server stores and relays ciphertext.
- **Performance results and detailed design:** See [the two-page design and performance report](docs/design-and-performance.pdf) and its [editable source](docs/design-and-performance.md).

## Repository layout

| Path | Role |
|---|---|
| `src/main/java/protocol` | Message model and the JSON and custom wire protocols |
| `src/main/java/server` | HTTP static-file server and WebSocket endpoint |
| `src/main/java/service` | Authentication, validation, message routing, and session lifecycle |
| `src/main/java/database` | SQLite accounts, group membership, and message history |
| `src/main/java/monitoring` | Server counters and per-second rates |
| `src/test/java` | Focused persistence, password, and group-membership tests |
| `frontend` | Responsive chat and live metrics clients |
| `docs` | Design and performance report |

## Demo checklist

- Use the same laptop, phones, and Wi-Fi/hotspot planned for the assessment; confirm client isolation is disabled.
- Register each test user, connect multiple devices, then verify the active-connection count at `/metrics.html`.
- Test direct conversations, a group with three members, and `#general`.
- Send messages containing Arabic, quotes, braces, pipe characters, backslashes, literal `\n`/`\t`, and multiple lines over both protocols.
- Put a recipient offline, send private and group messages, then reconnect without refreshing; verify each missed message appears once and in the correct chat.
- Close a client unexpectedly and confirm other clients can continue chatting.
- The report's performance figures are a localhost baseline, not a substitute for repeating the measurements on the assessment Wi-Fi and phones.

## Known limits

- The app uses `ws://` and does not provide TLS or end-to-end encryption; passwords are hashed at rest but are not encrypted in transit. Use only a trusted local network.
- The benchmark in the report is a one-client localhost microbenchmark. Real Wi-Fi latency, distance, multiple simultaneous phones, and hotspot behavior must be measured by the team.
- Team formation, appointment booking, attendance, GitHub contribution history, and the oral defense are course logistics and must be completed by the team.
