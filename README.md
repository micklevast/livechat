# LiveChat

Real-time multi-room chat with presence, built with **Java 21, Spring Boot 4, WebSocket/STOMP, JPA, Flyway and JWT**.

Open it in two browser tabs, join the same room, and watch messages, "is typing" and the online list update instantly.

## Features

- **Channels you join:** the sidebar shows only the channels you have joined. A **Browse public channels** dropdown lists the public ones you have not joined; picking one joins it. Public channels can be left again.
- **Public and private channels,** chosen from a dropdown when you create one. A private channel is invisible to non-members; the owner invites people by username
- New users start in the default `general` channel; new public channels appear in everyone's Browse list instantly
- Live online counts per channel
- Real-time messages delivered only to the room's members
- Presence: join/leave notices and an online-users list per room
- "Someone is typing..." for everyone in the room: "A is typing", "A and B are typing", "A, B and 2 others are typing", plus a tag next to the name in the online list
- Private messages (click a name, or type `/w name text`)
- Last 50 messages loaded when you join a room (persisted)
- **Real accounts:** register with a username and password (BCrypt-hashed), log in, log out. Usernames are unique ignoring case, and some names (`admin`, `system`, ...) are reserved
- JWT issued at login and checked on every REST call and WebSocket connection
- Brute-force protection: 5 wrong passwords lock that username for 15 minutes; wrong username and wrong password give the same error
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

Also: `/topic/rooms` (a public room was created) and `/user/queue/rooms` (you were invited to a room, or your private room was created).

REST: `POST /api/register`, `POST /api/login` (both take `{"username","password"}` and return a JWT), `GET /api/rooms` (each room has a `member` flag), `POST /api/rooms` (needs token; body `{"name":"x","visibility":"PUBLIC|PRIVATE"}`), `POST /api/rooms/{id}/join`, `DELETE /api/rooms/{id}/membership` (public only), `GET /api/rooms/{id}/messages?limit=50`, `GET /api/rooms/{id}/members`, `POST /api/rooms/{id}/members` (owner only), `GET /actuator/health`.

## Room access rules (enforced on the server)

| Action | Public room | Private room |
|---|---|---|
| Appears in the room list | everyone | members only |
| Read history (REST) | anyone | members only |
| Subscribe to its topics (STOMP) | any logged-in user | members only (checked on every SUBSCRIBE frame) |
| Join and send | any logged-in user | members only |
| Join (adds it to your sidebar) | anyone logged in, via the Browse dropdown | by invitation only |
| Leave | yes | not supported yet |
| Invite people | not applicable | owner only |

A non-member gets the same "not found" as for a room that does not exist, so private room ids are not revealed. Only the destinations listed above can be subscribed to; anything else is refused.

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
| `livechat.auth.bcrypt-strength` | BCrypt cost factor (each +1 doubles hashing time) | 10 |
| `livechat.auth.max-failed-logins`, `lockout-minutes` | Failed logins per username before a lockout, and its length | 5 and 15 |
| `livechat.auth.reserved-usernames` | Comma-separated names nobody can register | admin, system, ... |
| `ALLOWED_ORIGINS` | Extra WebSocket origins, comma separated | same origin only |

## Docker

```bash
docker build -t livechat .
docker run -p 8080:8080 -e SPRING_PROFILES_ACTIVE=default livechat      # dev settings, in-memory H2
```

Verified: the image builds, runs as a non-root user, starts in about 30-40 seconds with 512 MB and half a CPU (about 230 MB used), applies all migrations on PostgreSQL 16, and keeps accounts and channels across a restart. In the `prod` profile (the image default) the app refuses to start and says exactly which environment variable is missing or malformed.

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
- **Only `spring-security-crypto` (BCrypt), not the full Spring Security framework:** registration, login and the JWT checks are small and explicit, which keeps the code easy to read and learn from. The full framework (filter chain, `@PreAuthorize`, OAuth2 resource server) is the natural next step and is a good Week 7 exercise.
- **Passwords:** stored only as salted BCrypt hashes. Login never says whether the username or the password was wrong, still does one BCrypt comparison for unknown users (so timing does not reveal them), and locks a username after repeated failures.
- **Flyway owns the schema,** Hibernate only validates it.
- **Plain JavaScript front-end:** no build step, and user text is rendered with `textContent` so it cannot inject HTML.

## Known limitations

- No password reset, email verification or "change password" yet, so a forgotten password cannot be recovered. Anyone can register (no email check), so a public deployment should add a registration limit or CAPTCHA.
- Logging out only clears the token in the browser. A copied token stays valid until it expires (12 hours); there is no server-side revocation or refresh token yet.
- The failed-login lockout is per username and held in memory (per instance). It can be used to lock someone else out of their account for 15 minutes; a per-IP limit would help.
- One connection per account at a time (a second tab or device is refused).
- The token lives in page memory, so refreshing the page logs you out.
- Members cannot be removed from, or leave, a private room yet. (Removing someone would also need the server to cut their existing subscriptions, which the simple broker cannot do without closing their connection.)
- Room names are unique across public and private rooms, so a duplicate-name error can reveal that a private room with that name exists.
- Typing and presence are per instance; there is no unread count per room.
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
