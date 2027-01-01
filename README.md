# LiveChat

Real-time multi-room chat with presence, built with **Java 21, Spring Boot 4, WebSocket/STOMP, JPA, Flyway and JWT**.

Open it in two browser tabs, join the same room, and watch messages, "is typing" and the online list update instantly.

## Features

- **Channels you join:** the sidebar shows only the channels you have joined. A **Browse public channels** dropdown lists the public ones you have not joined; picking one joins it. Public channels can be left again.
- **Public and private channels,** chosen from a dropdown when you create one. A private channel is invisible to non-members; admins invite people by username
- **Channel roles** (like a WhatsApp group): the creator is the **owner**, admins can promote and demote other admins (never the owner), delete anyone's messages, invite to private channels and delete the channel. A **Members** panel lists everyone with role badges
- **Edit and delete messages:** edit your own within 15 minutes ("(edited)" shows for everyone); delete your own any time; admins can delete anyone's ("Removed by ..."). The text is erased from the database
- **Delete a channel** (admins, after typing its name): removes its messages, receipts and memberships and tells members live. The built-in channels can never be deleted
- **Leave** any channel you did not create. Leaving a private channel needs a new invitation to return
- **Site admins** (configured usernames) can moderate every *public* channel, including the built-in ones, but have no access to private channels
- New users start in the default `general` channel; new public channels appear in everyone's Browse list instantly
- Live online counts per channel
- **Works on phones:** the channel list is a slide-in drawer over the chat (it opens on login, closes when you pick a channel, tap outside or press Esc). On desktop the ☰ button collapses the sidebar and remembers your choice
- Custom app icon (`favicon.svg`: a chat bubble with typing dots and a green "seen" badge) and a signature footer
- **Message ticks** on your own messages: ✓ sent, grey ✓✓ delivered (at least one other person's browser received it), green ✓✓ seen (at least one other person viewed it; hover to see who). Saved in the database, so they survive a refresh, and messages sent while someone is offline turn green when they next open the channel. Only the author learns who saw a message
- Real-time messages delivered only to the room's members
- Presence: join/leave notices and an online-users list per room
- "Someone is typing..." for everyone in the room: "A is typing", "A and B are typing", "A, B and 2 others are typing", plus a tag next to the name in the online list
- Private messages (click a name, or type `/w name text`)
- Last 50 messages loaded when you join a room (persisted)
- **Real accounts:** register with a username and password (BCrypt-hashed), log in, log out. Usernames are unique ignoring case, and some names (`admin`, `system`, ...) are reserved
- JWT issued at login (2 hours) and checked on every REST call and WebSocket connection. The page keeps it in the browser, so a **refresh keeps you logged in**, and so does **closing the tab for up to 10 minutes** (open the site again within 10 minutes and you are straight back in; after that you log in again). It swaps the token for a fresh one every 25 minutes, up to 24 hours after the original login. Logging out in one tab logs out the others
- **Several tabs or devices per account** (up to 5 at once), all receiving your private messages
- **Landing page and login:** an animated landing page, an eye button to show or hide the password, and **Forgot password**. You get a one-time **recovery code** when you create an account (save it!). Forgot password = username + recovery code + new password; the old code is then used up and a new one is shown. Existing accounts get a code from the sidebar link "Recovery code" (it asks for your password first). Only a BCrypt hash of the code is stored, and wrong guesses are rate-limited and locked out like failed logins. There is no email, so **a lost code means a lost account**.
- **Locked-out users:** a site admin (`SITE_ADMINS`) sees **Admin: reset a password** in the sidebar. It creates a random temporary password, shown once, to pass on privately; the person then logs in and uses **Change password**. Site admins cannot reset each other.
- **Invite box suggestions:** admins of a private channel get a dropdown of matching usernames as they type (people already inside are left out), and clear messages when a name does not exist or is already a member.
- **Undo delete:** after you delete a message a toast offers **Undo** for about 55 seconds. The server keeps the text for 60 seconds only (`livechat.limits.undo-window-seconds`), then a background job erases it for good. Only the person who deleted it can undo it.
- **Remove members:** channel admins can remove members from the Members dialog; the owner can never be removed. The removed person is told live. In a private channel they need a new invitation, in a public one they can join again.
- **Unread counts and notifications:** each channel in the sidebar shows a red badge with the number of unread messages, the tab title shows the total, e.g. `(3) LiveChat`, and you can turn on browser pop-ups (button in the sidebar, only works while the page is open). The server only tells your page *that* someone posted (channel id and sender), never the message text. Unread state is stored per member (`room_member.last_read_message_id`, migration V6).
- **Automatic clean-up:** messages older than **90 days** are deleted automatically (the newest 50 of every channel always stay; accounts and channels are never deleted). It runs one minute after startup and every 6 hours. Tune with `livechat.retention.*`. Deleted messages cannot be recovered.
- Abuse protection: per-network limits on creating accounts (10 per hour) and logging in (60 attempts per 10 minutes); 5 wrong passwords lock that username *for that network* for 15 minutes, so a stranger cannot lock you out; wrong username and wrong password give the same error
- No third-party scripts: the STOMP client is bundled in `static/vendor/` (version pinned, checksum recorded)
- Server-side validation, per-user rate limit (5 messages per 3 s), unique usernames
- Auto-reconnect with heartbeats on the client

## Architecture (HLD and LLD)

> **Full design document:** [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): system context, containers, deployment, request journeys, decision log, failure modes, scaling path (HLD), and class diagrams, ER diagram, sequence diagrams, state machines, permission flow, API contract and algorithms (LLD).
> **Interactive explorer:** run the app and open **`/architecture.html`**. Click any component for its files and facts, then pick a journey (login, send a message, delete and undo, forgot password) and press **Play** to watch the request travel through the system.

### The system in one picture

```mermaid
flowchart TB
  subgraph browser["Browser (static HTML, CSS, JS)"]
    ui["UI + session manager"]
    restc["REST client<br/>fetch + Bearer token"]
    stompc["STOMP client<br/>auto-reconnect"]
  end
  subgraph server["Spring Boot server (one JVM)"]
    rest["REST controllers"]
    gw["AuthChannelInterceptor<br/>JWT on CONNECT"]
    ws["ChatController"]
    svc["Services: rules, permissions, transactions"]
    broker["In-memory broker<br/>/topic and /user"]
    mem["Presence + rate limits (RAM)"]
    jobs["Schedulers<br/>retention, undo cleanup"]
    repo["Spring Data repositories"]
  end
  db[("PostgreSQL<br/>Flyway V1 to V7")]
  ui --> restc --> rest --> svc
  ui --> stompc --> gw --> ws --> svc
  svc --> repo --> db
  svc --> mem
  ws --> broker --> stompc
  jobs --> repo
```

### The building analogy (every part has a familiar job)

| In a building | In LiveChat | Code |
|---|---|---|
| The wristband you get at the entrance | Login token (JWT) | `TokenService` |
| The security desk | Checks your wristband on connect and on every request | `AuthChannelInterceptor` |
| Reception desks | REST and live (STOMP) controllers | `AuthController`, `RoomController`, `ChatController` |
| Departments with rulebooks | Business rules | `AccountService`, `RoomService`, `MessageService`, `ChannelAdminService` |
| The one rulebook for who may do what | Permissions | `RoomPermissions` |
| The intercom | In-memory message broker | `/topic`, `/user/queue` |
| The visitor log | Who is online | `PresenceService` |
| The night cleaning crew | Background jobs | `RetentionService`, `UndoBackupService` |
| Versioned blueprints | Database migrations | `db/migration/V1..V7` |

<details>
<summary><b>Layers and rules (click to expand)</b></summary>

```mermaid
flowchart TB
  p["PRESENTATION: static/app.js<br/>draws the UI, holds no secrets"] --> w["WEB: controllers + interceptor<br/>translate requests, verify the token"]
  w --> s["SERVICE: business rules, permissions, transactions"]
  s --> d["PERSISTENCE: repositories + entities"]
  d --> x[("DATABASE")]
```

- Calls only go downward; there are no cycles.
- Controllers never touch repositories; services never know about HTTP or STOMP.
- The page never decides permissions: the server re-checks everything.
- Entities hold ids, not object links, so there are no lazy-loading surprises or N+1 queries.

</details>

<details>
<summary><b>Follow one message (click to expand)</b></summary>

```mermaid
sequenceDiagram
  autonumber
  participant A as Browser A
  participant C as ChatController
  participant M as MessageService
  participant D as Database
  participant B as Broker
  participant X as Browser B
  A->>C: SEND /app/chat.send/7
  C->>M: post (validate, rate limit)
  M->>D: INSERT, commit
  C->>B: publish /topic/room.7.messages
  B-->>A: MESSAGE (echo)
  B-->>X: MESSAGE (instantly)
  C->>B: activity event (no text) to other members
```

</details>

### Wire protocol: STOMP and REST

STOMP destinations:

| Direction | Destination | Payload |
|---|---|---|
| client to server | `/app/room.join/{roomId}`, `/app/room.leave/{roomId}` | none |
| client to server | `/app/chat.send/{roomId}` | `{"text":"hello"}` |
| client to server | `/app/chat.typing/{roomId}` | none |
| client to server | `/app/chat.private` | `{"to":"bob","text":"hi"}` |
| client to server | `/app/chat.delivered/{roomId}` | `{"messageIds":[12,13]}` (my browser received these) |
| client to server | `/app/chat.seen/{roomId}` | `{"upToMessageId":13}` (I have viewed everything up to here) |
| server to the author only | `/user/queue/receipts` | `{roomId, updates:[{messageId, status, seenBy}]}` |
| server to room | `/topic/room.{id}.messages` | message |
| server to room | `/topic/room.{id}.presence` | `{type, user, onlineUsers}` |
| server to room | `/topic/room.{id}.typing` | `{user}` |
| server to room | `/topic/room.{id}.roles` | `{roomId, username, role}` (someone was promoted or demoted) |
| server to one user | `/user/queue/activity` | `{roomId, messageId, sender}` (no text; drives unread badges) |
| server to one user | `/user/queue/rooms` | invited, `DELETED` or `REMOVED` events |
| server to one user | `/user/queue/private`, `/user/queue/errors` | private message / error |

Edits and deletions of messages are published on `/topic/room.{id}.messages` too (the same message with `edited` or `deleted` set).
Also: `/topic/rooms` and `/user/queue/rooms` carry channel events: a public channel was created, you were invited to one, or a channel was deleted (`{"type":"DELETED",...}`).

REST (all take a `Bearer` token except register, login and reading public data):

| Endpoint | Purpose |
|---|---|
| `POST /api/register`, `POST /api/login` | body `{"username","password"}`, returns a JWT |
| `POST /api/session/refresh` | swaps a valid token for a fresh one (limited to 24 h after the original login) |
| `GET /api/rooms` | channels you can see; each has `member`, `role` and `admin` for you |
| `POST /api/rooms` | create `{"name","visibility":"PUBLIC\|PRIVATE"}` |
| `POST /api/rooms/{id}/join`, `DELETE /api/rooms/{id}/membership` | join / leave (owners cannot leave) |
| `DELETE /api/rooms/{id}?confirmName=NAME` | delete a channel (admins; built-ins refused) |
| `GET /api/rooms/{id}/members` | members with roles |
| `POST /api/rooms/{id}/members` | invite to a private channel (admins) |
| `POST /api/rooms/{id}/admins`, `DELETE /api/rooms/{id}/admins/{username}` | promote / demote (admins; the owner is protected) |
| `GET /api/me` | who am I, and am I a site admin |
| `POST /api/password/reset` | forgot password: username + recovery code + new password (open) |
| `POST /api/account/password`, `POST /api/account/recovery-code` | change password / new recovery code (both need your password) |
| `POST /api/admin/reset-password` | site admins: temporary password for a locked-out user |
| `DELETE /api/rooms/{id}/members/{username}` | remove a member (admins; the owner is protected) |
| `GET /api/rooms/{id}/user-suggestions?q=` | invite box suggestions (admins) |
| `POST /api/rooms/{id}/messages/{messageId}/restore` | undo your delete within 60 seconds |
| `GET /api/rooms/{id}/messages?limit=50` | history |
| `PATCH /api/rooms/{id}/messages/{messageId}` | edit your own message |
| `DELETE /api/rooms/{id}/messages/{messageId}` | delete your own, or any as an admin |
| `GET /actuator/health` | health check |

## Room access rules (enforced on the server)

| Action | Public room | Private room |
|---|---|---|
| Appears in the room list | everyone | members only |
| Read history (REST) | anyone | members only |
| Subscribe to its topics (STOMP) | any logged-in user | members only (checked on every SUBSCRIBE frame) |
| Join and send | any logged-in user | members only |
| Join (adds it to your sidebar) | anyone logged in, via the Browse dropdown | by invitation only |
| Leave | yes (not the owner) | yes (not the owner); needs a new invitation to return |
| Invite people | not applicable | admins |

A non-member gets the same "not found" as for a room that does not exist, so private room ids are not revealed. Only the destinations listed above can be subscribed to; anything else is refused.

### Roles

| Action | Member | Admin | Owner | Site admin (public channels only) |
|---|---|---|---|---|
| Send, edit own (15 min), delete own messages | yes | yes | yes | yes |
| Delete anyone's message | no | yes | yes | yes |
| Invite to a private channel | no | yes | yes | no (no access to private channels) |
| Promote a member to admin | no | yes | yes | yes |
| Demote an admin | no | yes | yes (never themselves) | yes |
| Demote the owner | never | never | never | never |
| Delete the channel (name typed to confirm) | no | yes | yes | yes, but never the built-in channels |
| Leave | yes | yes | no (delete instead) | not applicable |

The owner is the person who created the channel. Built-in channels (`general`, `java-help`, `random`) have no owner, so only site admins moderate them.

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
| `livechat.auth.register-per-ip-per-hour`, `login-per-ip-per-10min` | Per-network limits on creating accounts and on login attempts | 10 and 60 |
| `livechat.jwt.ttl-hours`, `max-session-hours` | Token lifetime, and the longest a session can be refreshed after the original login | 2 and 24 |
| `SITE_ADMINS` | Comma-separated usernames that moderate every public channel, for example `vishalcr7` | none |
| `PROXY_HOPS` | Number of trusted proxies in front of the app, used to find the real client IP for the per-network limits (0 = ignore `X-Forwarded-For`) | 1 in `prod`, 0 locally |
| `livechat.limits.edit-window-minutes` | How long a message can be edited | 15 |
| `livechat.limits.max-sessions-per-user` | Tabs or devices one account may have open | 5 |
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
   - optional: `SITE_ADMINS` = your username, so you can moderate the built-in channels
   - optional: `PROXY_HOPS` (default 1). The per-network limits use the `X-Forwarded-For` header written by Render's proxy. If everyone seems to share one limit, or the limits never trigger, check this value
5. Set the health check path to `/actuator/health`.
6. Open the Render URL. The page connects over `wss://` automatically.

Notes for free tiers: the service sleeps after about 15 minutes without traffic, so the first load can take a minute or two. If you are already in the chat when it falls asleep, the page shows "waking up..." and reconnects by itself (no keep-alive pinger is used on purpose). The Dockerfile already uses memory-friendly JVM flags and lazy initialisation for small instances.

## Design decisions and trade-offs

- **STOMP over raw WebSocket:** gives topics, subscriptions and per-user destinations without hand-written routing.
- **In-memory presence and simple broker:** simplest correct choice for one instance. To scale out, move presence to Redis and use a broker relay (RabbitMQ).
- **JWT in the STOMP CONNECT frame:** browsers cannot set headers on the WebSocket handshake. The token is checked once per connection.
- **Only `spring-security-crypto` (BCrypt), not the full Spring Security framework:** registration, login and the JWT checks are small and explicit, which keeps the code easy to read and learn from. The full framework (filter chain, `@PreAuthorize`, OAuth2 resource server) is the natural next step and is a good Week 7 exercise.
- **Passwords:** stored only as salted BCrypt hashes. Login never says whether the username or the password was wrong, still does one BCrypt comparison for unknown users (so timing does not reveal them), and locks a username after repeated failures.
- **Flyway owns the schema,** Hibernate only validates it.
- **Plain JavaScript front-end:** no build step, and user text is rendered with `textContent` so it cannot inject HTML.

## Known limitations

- Resetting a password does not log out sessions that are already open; they end when their token expires (at most 2 hours).
- A removed or departed member's browser is told to unsubscribe, but the simple in-memory message broker cannot force it; a modified client could keep receiving a private channel's live messages until it reconnects. History and sending are blocked on the server.

- Browser notifications only work while the page is open (real background push would need a service worker and a push service).

- No password reset, email verification or "change password" yet, so a forgotten password cannot be recovered. Anyone can register (no email check); the per-network limit slows mass sign-ups but a CAPTCHA would be needed to stop determined abuse.
- Logging out only clears the token in the browser. A copied token stays valid until it expires (2 hours, or up to 24 hours if it is kept refreshed); there is no server-side revocation list.
- The per-network limits and lockouts are held in memory (per instance) and depend on `PROXY_HOPS` being right. Guessing the same account from many different networks is capped by a per-account ceiling (30 failures per hour), which also means a very determined attacker with many addresses could still lock an account for a while.
- The login (token, username and a "last seen" time, never the password) is kept in the browser's `localStorage` so it survives a refresh and a closed tab for 10 minutes. Any script injected into the page could read it, so user text is always rendered with `textContent`. The 10-minute rule is enforced by the page; the token itself stays valid on the server for up to 2 hours, so a copied token is not cut off at 10 minutes.
- All tabs of one browser share the same login, so you cannot be two different users in two tabs of the same browser (use a private window or another browser, which is what the manual test checklist assumes).
- Admins cannot remove other members from a channel, and a person who leaves a private channel keeps any subscription their browser already has open until it reconnects. (Cutting a live subscription needs a broker that supports it.)
- Deleted messages leave a tombstone ("This message was deleted") so ordering and replies stay readable. Deleting a channel is permanent: there is no undo.
- Ownership cannot be transferred; the owner cannot leave, only delete the channel.
- Room names are unique across public and private rooms, so a duplicate-name error can reveal that a private room with that name exists.
- Typing and presence are per instance; there is no unread count per room.
- Ticks follow the "any recipient" rule: one other person is enough for grey or green, unlike WhatsApp groups where everyone must receive or see it. "Delivered" means the browser received it live; people who are in another channel only get it when they open this one. Private (`/w`) messages are not stored and have no ticks.
- Receipt reports from the browser are not rate limited; a modified client could send many of them (each is a small bounded database query).
- Presence and rate limits are per instance (not shared across servers).
- No file sharing, reactions or message threads.

## Project layout

```
src/main/java/com/vishal/livechat
  config/   WebSocketConfig, AuthChannelInterceptor, PasswordConfig, ProductionConfigCheck, StompPrincipal
  web/      AuthController, RoomController, ChatController, ClientIpResolver, RestExceptionHandler
  service/  RoomService, ChannelAdminService, RoomPermissions, MessageService, ReceiptService, AccountService,
            AuthThrottle, TokenService, PresenceService, RateLimiter, RetentionService, UndoBackupService, ChatException
  event/    WebSocketEventListener (disconnects)
  domain/   Room, RoomMember, ChatMessage, MessageReceipt, UserAccount (JPA entities)
  repo/     Spring Data repositories
  dto/      Dtos (request/response records)
src/main/resources
  static/   index.html, app.js, style.css, favicon.svg, architecture.html (interactive explorer), vendor/ (bundled STOMP library)
  db/migration/  V1 rooms and messages, V2 access, V3 accounts, V4 receipts, V5 roles and message edits,
                 V6 unread tracking, V7 undo copy and recovery codes
docs/
  ARCHITECTURE.md (HLD and LLD with diagrams), WALKTHROUGH.md (guided tour for .NET developers)
```

See [docs/WALKTHROUGH.md](docs/WALKTHROUGH.md) for a guided tour written for .NET developers.
