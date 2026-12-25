# LiveChat

Real-time multi-room chat with presence, built with **Java 21, Spring Boot 4, WebSocket/STOMP, JPA, Flyway and JWT**.

Open it in two browser tabs, join the same room, and watch messages, "is typing" and the online list update instantly.

## Features

- Rooms (create and switch), with live online counts
- Real-time messages delivered only to the room's members
- Presence: join/leave notices and an online-users list per room
- "Someone is typing..." indicator
- Private messages (click a name, or type `/w name text`)
- Last 50 messages loaded when you join a room (persisted)
- JWT login (username only, demo style) checked on every WebSocket connection
- Server-side validation, per-user rate limit (5 messages per 3 s), unique usernames
- Auto-reconnect with heartbeats on the client

## Architecture

```mermaid
flowchart LR
  B1[Browser A] -- "wss /ws (STOMP)" --> S
  B2[Browser B] -- "wss /ws (STOMP)" --> S
  B1 -- "REST /api/*" --> S
  subgraph S[Spring Boot]
    I[AuthChannelInterceptor<br/>JWT check on CONNECT] --> C[ChatController<br/>@MessageMapping]
    C --> MS[MessageService<br/>validate, rate limit, save]
    C --> P[PresenceService<br/>in-memory]
    R[RoomController / AuthController<br/>REST]
    MS --> DB[(H2 / PostgreSQL<br/>Flyway)]
    C -- "convertAndSend" --> BR[Simple broker<br/>/topic /queue]
  end
```

STOMP destinations:

| Direction | Destination | Payload |
|---|---|---|
| client to server | `/app/room.join/{roomId}`, `/app/room.leave/{roomId}` | none |
| client to server | `/app/chat.send/{roomId}` | `{"text":"hello"}` |
| client to server | `/app/chat.typing/{roomId}` | none |
| client to server | `/app/chat.private` | `{"to":"bob","text":"hi"}` |
| server to room | `/topic/room.{id}.messages` | message |
| server to room | `/topic/room.{id}.presence` | `{type, user, onlineUsers}` |
| server to room | `/topic/room.{id}.typing` | `{user}` |
| server to one user | `/user/queue/private`, `/user/queue/errors` | private message / error |

REST: `POST /api/login`, `GET /api/rooms`, `POST /api/rooms` (needs token), `GET /api/rooms/{id}/messages?limit=50`, `GET /actuator/health`.

## Run locally

Requires JDK 21. No database setup is needed (it uses in-memory H2).

```bash
./mvnw spring-boot:run        # Windows: mvnw.cmd spring-boot:run
```

Then open http://localhost:8080 in two tabs.

Run the tests (unit tests plus a real two-client WebSocket integration test):

```bash
./mvnw verify
```

## Configuration

| Setting (env var) | Purpose | Default |
|---|---|---|
| `PORT` | HTTP port | 8080 |
| `SPRING_PROFILES_ACTIVE=prod` | Use PostgreSQL and stricter settings | dev (H2) |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | PostgreSQL JDBC URL and credentials (prod) | none |
| `LIVECHAT_JWT_SECRET` | JWT signing secret, at least 32 bytes (**required in prod**) | dev-only value |
| `ALLOWED_ORIGINS` | Extra WebSocket origins, comma separated | same origin only |

## Deploy for free (Render + Neon)

Free-tier terms change, so check each provider's current limits first.

1. **Database:** create a free Postgres project on Neon. Copy the host, database, user and password.
2. **Push the repo to GitHub** (public).
3. **Render:** New > Web Service > connect the repo > runtime **Docker** > plan **Free**.
4. Set environment variables on Render:
   - `DB_URL` = `jdbc:postgresql://<host>/<db>?sslmode=require`
   - `DB_USER`, `DB_PASSWORD`
   - `LIVECHAT_JWT_SECRET` = a long random string (for example `openssl rand -base64 48`)
5. Set the health check path to `/actuator/health`.
6. Open the Render URL. The page connects over `wss://` automatically.

Notes for free tiers: the service sleeps after about 15 minutes without traffic, so the first load can take a minute or two. The Dockerfile already uses memory-friendly JVM flags and lazy initialisation for small instances.

## Design decisions and trade-offs

- **STOMP over raw WebSocket:** gives topics, subscriptions and per-user destinations without hand-written routing.
- **In-memory presence and simple broker:** simplest correct choice for one instance. To scale out, move presence to Redis and use a broker relay (RabbitMQ).
- **JWT in the STOMP CONNECT frame:** browsers cannot set headers on the WebSocket handshake. The token is checked once per connection.
- **No Spring Security:** the demo login has no passwords, so a small interceptor and a JWT library are enough. Adding real accounts would be the point to bring Spring Security in.
- **Flyway owns the schema,** Hibernate only validates it.
- **Plain JavaScript front-end:** no build step, and user text is rendered with `textContent` so it cannot inject HTML.

## Known limitations

- Demo login: anyone can take any free username.
- Presence and rate limits are per instance (not shared across servers).
- No message edit or delete, no read receipts, no file sharing.
- The STOMP client library is loaded from a CDN.

## Project layout

```
src/main/java/com/vishal/livechat
  config/   WebSocketConfig, AuthChannelInterceptor, StompPrincipal
  web/      AuthController, RoomController, ChatController, RestExceptionHandler
  service/  MessageService, RoomService, PresenceService, TokenService, RateLimiter, ChatException
  event/    WebSocketEventListener (disconnects)
  domain/   Room, ChatMessage (JPA entities)
  repo/     RoomRepository, MessageRepository
  dto/      Dtos (request/response records)
src/main/resources
  static/   index.html, app.js, style.css
  db/migration/V1__init.sql
```

See [docs/WALKTHROUGH.md](docs/WALKTHROUGH.md) for a guided tour written for .NET developers.
