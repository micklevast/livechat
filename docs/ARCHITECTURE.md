# LiveChat: Architecture (HLD and LLD)

> How to read this page
> - **Everything is a picture first.** Diagrams are written in Mermaid, so GitHub draws them for you.
> - **Click to expand.** Sections marked with a triangle (`▶`) are collapsed; click them to open the details.
> - **Want it interactive?** Run the app and open **`/architecture.html`** (an explorer where you click a component, and press *Play* to watch a message travel through the system).

| I am a... | Start here |
|---|---|
| Product owner / recruiter | [1. Product view](#1-product-view) → [3. The system in one picture](#3-the-system-in-one-picture) |
| New developer | [2. The building analogy](#2-the-building-analogy) → [Part B: LLD](#part-b-low-level-design-lld) |
| Interviewer / reviewer | [8. Decisions](#8-key-decisions-and-trade-offs) → [9. Failure modes](#9-what-breaks-and-what-happens) → [10. Scaling path](#10-how-it-would-scale) |
| Someone adding a feature | [B12. Add a feature checklist](#b12-add-a-feature-checklist) |

---

# Part A: High-Level Design (HLD)

*The question HLD answers: what are the big pieces, how do they talk, and why is it built this way?*

## 1. Product view

**What it is:** a real-time, multi-channel chat for the web, with accounts, public and private channels, roles, read receipts, typing indicators, unread counts and message clean-up.

| Goal | How the design serves it |
|---|---|
| Messages appear instantly, with no refresh | WebSocket with STOMP, server pushes to subscribers |
| Costs **zero** to run | Fits Render free (512 MB, 0.1 CPU) and Neon free (1 GB) |
| Safe by default | JWT on every call, BCrypt passwords, server-side permission checks, rate limits |
| Easy to understand and extend | Plain layers, one rule per class, 200+ automated tests |
| Survives a sleeping host | Auto-reconnect, "waking up" message, jobs that run after startup |

**Not goals (on purpose):** email, push notifications while the page is closed, file uploads, multiple server instances, end-to-end encryption.

**Hard constraints that shaped everything**

| Constraint | Consequence |
|---|---|
| Free host sleeps after about 15 idle minutes (wake-up takes ~1 minute) | No "nightly" jobs; reconnect logic; stateless login so a restart logs nobody out |
| 512 MB RAM, 0.1 CPU | Small JVM flags, tiny DB pool (3), simple in-memory message broker |
| Free DB is 1 GB | 90-day message retention job |
| No email service | Password recovery uses a one-time recovery code |

## 2. The building analogy

If the system were an office building, every part has a familiar job. Keep this table in mind: the rest of the page uses the real names.

| In the building | In LiveChat | Real class or file |
|---|---|---|
| The lobby and the visitor's screen | The web page | `static/index.html`, `app.js`, `style.css` |
| The **wristband** you are given at the entrance | Login token (JWT) | `TokenService` |
| **Security desk** at the lobby | Checks your wristband when you connect and for every request | `AuthChannelInterceptor`, `requireUser` in controllers |
| **Reception desks** (one for requests, one for the live intercom) | REST controllers and STOMP controllers | `AuthController`, `RoomController`, `ChatController` |
| **Departments** with rulebooks | Business logic | `AccountService`, `RoomService`, `MessageService`, `ChannelAdminService`, `ReceiptService` |
| The **rulebook for who may do what** | One permission authority | `RoomPermissions` |
| The **filing room** | Database access | `repo/*Repository` |
| The **archive** (permanent) | PostgreSQL | tables `room`, `chat_message`, `room_member`, `user_account`, `message_receipt` |
| The **intercom system** | In-memory message broker | Spring's simple broker: `/topic`, `/queue` |
| The **visitor log** (who is inside right now) | Presence | `PresenceService` (memory only) |
| The **night cleaning crew** | Background jobs | `RetentionService`, `UndoBackupService` |
| **Bouncers with a clicker** | Rate limiters | `RateLimiter`, `AuthThrottle` |
| The **architect's blueprints**, versioned | Database migrations | `db/migration/V1..V7` (Flyway) |

## 3. The system in one picture

### 3.1 System context (who and what talks to the system)

```mermaid
flowchart LR
  user(["Chat user<br/>phone or laptop browser"])
  admin(["Site admin<br/>named in SITE_ADMINS"])

  subgraph lc["LiveChat"]
    web["Web app<br/>static HTML, CSS, JS"]
    api["Spring Boot server<br/>REST + WebSocket"]
  end

  db[("PostgreSQL<br/>on Neon")]
  render["Render<br/>runs the Docker image"]
  gh["GitHub<br/>source code + Actions CI"]

  user -->|"opens site, chats"| web
  admin -->|"moderates, resets passwords"| web
  web <-->|"HTTPS REST + wss WebSocket"| api
  api <-->|"JDBC over TLS"| db
  gh -->|"push to main"| render
  render -.->|"hosts"| api
```

### 3.2 Containers (what runs where)

```mermaid
flowchart TB
  subgraph browser["Browser"]
    ui["UI rendering<br/>sidebar, messages, dialogs"]
    sess["Session manager<br/>localStorage token, refresh timer"]
    restc["REST client<br/>fetch + Bearer token"]
    stompc["STOMP client<br/>auto-reconnect, heartbeats"]
  end

  subgraph server["Spring Boot server (one JVM)"]
    direction TB
    rest["REST controllers<br/>AuthController, RoomController"]
    ws["STOMP controller<br/>ChatController"]
    sec["AuthChannelInterceptor<br/>JWT on CONNECT, whitelist on SUBSCRIBE"]
    svc["Services<br/>rules and transactions"]
    broker["Simple broker (memory)<br/>/topic and /user queues"]
    mem["In-memory state<br/>presence, rate limits"]
    jobs["Schedulers<br/>retention, undo cleanup"]
    repo["Spring Data repositories"]
  end

  db[("PostgreSQL<br/>Flyway-managed schema")]

  ui --> restc
  ui --> stompc
  sess --> restc
  restc -->|"HTTPS"| rest
  stompc -->|"wss /ws"| sec
  sec --> ws
  rest --> svc
  ws --> svc
  svc --> repo
  svc --> mem
  svc --> broker
  ws --> broker
  broker -->|"push frames"| stompc
  jobs --> repo
  repo -->|"JDBC"| db
```

### 3.3 Layers (the strict rule: calls only go downward)

```mermaid
flowchart TB
  p["PRESENTATION  static/app.js<br/>draws the UI, holds no secrets, hides buttons for convenience only"]
  w["WEB  controllers + AuthChannelInterceptor<br/>translate requests, verify the token, call one service"]
  s["SERVICE  business rules, permissions, transactions"]
  d["PERSISTENCE  repositories + entities"]
  x[("DATABASE")]
  p --> w --> s --> d --> x
```

| Layer rule | Why |
|---|---|
| Controllers never touch repositories | All rules live in one place (services), so REST and WebSocket can't disagree |
| Services never know about HTTP or STOMP | They can be unit-tested with plain Mockito |
| The page never decides permissions | The server re-checks everything (`RoomPermissions`) |
| Entities hold ids, not object links | No lazy-loading surprises, no N+1 queries |

## 4. Deployment and delivery

```mermaid
flowchart LR
  dev["Developer<br/>IntelliJ"] -->|"git push main"| gh["GitHub"]
  gh -->|"Actions: mvn verify<br/>205 tests"| ci{"Green?"}
  gh -->|"webhook: new commit"| rd["Render"]
  rd -->|"docker build<br/>multi-stage, non-root"| img["Container<br/>512 MB, 0.1 CPU"]
  img -->|"Flyway migrates<br/>then app starts"| neon[("Neon PostgreSQL")]
  img -->|"health check<br/>/actuator/health"| rd
  user(["Users"]) -->|"https + wss"| img
```

**Configuration (environment variables on Render)**

| Variable | Purpose | If missing |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | PostgreSQL connection (`jdbc:postgresql://...`) | App refuses to start with a clear message (`ProductionConfigCheck`) |
| `LIVECHAT_JWT_SECRET` | Signs login tokens (32+ chars) | App refuses to start |
| `SITE_ADMINS` | Usernames who moderate public channels | No site admins |
| `PROXY_HOPS` (default 1 in prod) | How many proxies to trust for the client IP | Per-IP limits would see Render's proxy as the user |
| `ALLOWED_ORIGINS` | Extra allowed WebSocket origins | Same origin only |

**Start-up sequence** (this is why a bad deploy shows as a failed health check)

```mermaid
sequenceDiagram
  autonumber
  participant R as Render
  participant A as App (JVM)
  participant F as Flyway
  participant H as Hibernate
  participant N as Neon DB
  R->>A: start container
  A->>A: check env vars (fail fast)
  A->>N: connect (JDBC)
  A->>F: run pending migrations
  F->>N: apply V6, V7 ... record in flyway_schema_history
  A->>H: validate entities against tables
  H->>N: read schema
  A->>A: open port, start schedulers
  R->>A: GET /actuator/health
  A-->>R: UP
```

## 5. Request journeys (the three that explain the product)

### Journey 1: from login to live chat

```mermaid
sequenceDiagram
  autonumber
  actor U as User
  participant B as Browser
  participant AC as AuthController
  participant ACC as AccountService
  participant TS as TokenService
  participant GW as AuthChannelInterceptor
  participant PR as PresenceService
  participant CC as ChatController
  U->>B: username + password
  B->>AC: POST /api/login
  AC->>ACC: authenticate (rate limit + BCrypt)
  ACC-->>AC: account
  AC->>TS: issue token (2 h)
  AC-->>B: token
  B->>B: save token in localStorage
  B->>GW: STOMP CONNECT with Bearer token
  GW->>TS: verify signature + expiry
  GW->>PR: register session (max 5 tabs)
  GW-->>B: CONNECTED
  B->>GW: SUBSCRIBE topics (whitelist + membership check)
  B->>CC: SEND /app/room.join/{id}
  CC->>PR: join channel (online list updates)
```

### Journey 2: sending a message

```mermaid
sequenceDiagram
  autonumber
  participant A as Browser A (sender)
  participant C as ChatController
  participant M as MessageService
  participant D as Database
  participant BR as Broker
  participant Bb as Browser B (in the channel)
  participant Bc as Browser C (member, other channel open)
  A->>C: SEND /app/chat.send/7  {text}
  C->>C: is this session inside channel 7?
  C->>M: post(7, sender, text)
  M->>M: validate length + rate limit (5 per 3 s)
  M->>D: INSERT chat_message  (transaction commits)
  M-->>C: saved message
  C->>BR: publish /topic/room.7.messages
  BR-->>A: MESSAGE (own echo)
  BR-->>Bb: MESSAGE (appears instantly)
  C->>BR: /user/queue/activity {room, id, sender} to each other online member
  BR-->>Bc: activity (badge +1, tab title, notification)
```

*Design notes:* the message is **saved before** it is broadcast, so nobody sees a message that failed to save. The activity event carries **no text**.

### Journey 3: the ✓ ticks

```mermaid
sequenceDiagram
  autonumber
  participant A as Author's browser
  participant B as Reader's browser
  participant C as ChatController
  participant R as ReceiptService
  participant D as Database
  A->>C: SEND message
  Note over A: shows ✓ (sent)
  C-->>B: MESSAGE arrives
  B->>C: SEND /app/chat.delivered/7 {ids}
  C->>R: markDelivered
  R->>D: upsert message_receipt.delivered_at
  C-->>A: /user/queue/receipts  status DELIVERED
  Note over A: grey ✓✓
  B->>C: SEND /app/chat.seen/7 {upToMessageId}
  C->>R: markSeen
  Note over C: RoomService.markRead also moves the unread marker
  R->>D: set seen_at
  C-->>A: /user/queue/receipts  status SEEN, seenBy
  Note over A: green ✓✓
```

## 6. Cross-cutting concerns

<details>
<summary><b>Security</b> (click to expand)</summary>

| Concern | Mechanism | Where |
|---|---|---|
| Who are you? | Signed JWT (HS256), 2 h life, refreshed up to 24 h | `TokenService` |
| Passwords | BCrypt cost 10, salted; identical error and equal time for unknown users | `AccountService` |
| Password guessing | Lock after 5 failures per username + IP; ceiling 30/hour per name | `AccountService`, `RateLimiter` |
| Mass sign-ups | 10 accounts/hour/IP, 60 logins/10 min/IP | `AuthThrottle` |
| Real client IP | Read `X-Forwarded-For` from the right, `PROXY_HOPS` entries | `ClientIpResolver` |
| Reading other people's live data | Subscribe whitelist + membership check on every SUBSCRIBE | `AuthChannelInterceptor` |
| Permissions | One class decides owner / admin / site admin | `RoomPermissions` |
| Account recovery | One-time recovery code (hashed); site-admin temporary password | `AccountService` |
| XSS | All user text inserted with `textContent` | `app.js` |
| Supply chain | STOMP client bundled with a recorded checksum | `static/vendor/` |

</details>

<details>
<summary><b>Reliability and resilience</b></summary>

| Concern | Mechanism |
|---|---|
| Connection drops | STOMP auto-reconnect every 3 s, heartbeats every 10 s |
| Host asleep | After 10 s offline the badge says "waking up..." and keeps retrying |
| Server restart | Tokens still valid, browsers reconnect and re-join their channel |
| Bad configuration | Fail fast at startup with a readable message |
| Failed batch job | Caught and logged; each batch is its own transaction |
| Schema drift | `ddl-auto: validate` stops the app at startup |

</details>

<details>
<summary><b>Data lifecycle and privacy</b></summary>

| Data | Kept | Then |
|---|---|---|
| Message text | 90 days (newest 50 per channel always stay) | Deleted by `RetentionService` |
| Deleted message text | 60 s (undo window) | Erased by `UndoBackupService`; the row stays as "deleted" |
| Passwords | Forever, as BCrypt hash only | Replaced on change |
| Recovery code | As BCrypt hash only | Replaced on use |
| Activity events | Not stored | Contain only channel id + sender, never text |
| Presence, rate counters | In memory | Gone on restart |

</details>

<details>
<summary><b>Observability</b></summary>

- `GET /actuator/health` (liveness and readiness); only `health` and `info` are exposed.
- Structured log lines for: retention counts, site-admin password resets (never the password), startup validation.
- No passwords or tokens are ever logged.

</details>

## 7. Where state lives

| State | Lives in | Survives restart? | Shared across servers? |
|---|---|---|---|
| Accounts, channels, messages, receipts, members | PostgreSQL | Yes | Yes |
| Login (token) | The browser | Yes | Yes (stateless) |
| Who is online / in which channel | `PresenceService` (RAM) | No | **No** |
| Rate-limit counters, lockouts | `RateLimiter` (RAM) | No | **No** |
| Live subscriptions | The broker (RAM) | No (clients reconnect) | **No** |
| Unread, read marker | PostgreSQL (`room_member.last_read_message_id`) | Yes | Yes |

## 8. Key decisions and trade-offs

<details>
<summary><b>Click for the decision log (ADR style)</b></summary>

| # | Decision | Why | Cost / alternative |
|---|---|---|---|
| 1 | **STOMP over WebSocket with Spring's simple broker** | Zero extra infrastructure, ideal for one free instance | Does not scale to 2+ servers; alternative: RabbitMQ or Redis relay |
| 2 | **Stateless JWT** | No session table, survives restarts, easy REST + WebSocket sharing | Cannot revoke a token early, so it is short-lived and refresh is capped at 24 h |
| 3 | **Token in the STOMP CONNECT frame, not the URL** | Browsers cannot set headers on the WebSocket handshake; URLs get logged | Needs a channel interceptor |
| 4 | **Entities hold ids, not object links** | No lazy loading, no N+1 | A few joins are written by hand |
| 5 | **Flyway SQL migrations + `ddl-auto: validate`** | Schema history in git, same on H2 and PostgreSQL | Must write SQL that works on both |
| 6 | **Soft delete + short undo copy** | Keeps ordering and receipts; undo is possible | Text lives 60 s in `deleted_text` |
| 7 | **Recovery code instead of email** | No email provider, no stored emails | A lost code means a lost account |
| 8 | **Lockout per username + IP** | A stranger cannot lock the owner out | Slower defence against a distributed attack (second counter per name) |
| 9 | **One permission class** | REST and WebSocket cannot disagree | Every feature must go through it |
| 10 | **Jobs run soon after startup and every few hours** | Free host sleeps; a nightly job would be missed | Cleanup lags when nobody visits |
| 11 | **No frontend framework** | Nothing to build, tiny, easy to read | Manual DOM updates |
| 12 | **BCrypt cost 10** | About 55 ms per hash; fine on a small CPU | Higher cost is safer but loads the free server |

</details>

## 9. What breaks, and what happens

| Failure | What the user sees | What the system does |
|---|---|---|
| Server asleep | "waking up..." after 10 s, then back online | Render starts the container; clients reconnect |
| Database down | Requests fail; health check goes DOWN | Hikari pool errors; Render restarts if the health check keeps failing |
| Wrong `DB_URL` | Deploy fails | `ProductionConfigCheck` prints a readable error |
| Missing migration | Deploy fails | Hibernate `validate` refuses to start |
| WebSocket drops | "reconnecting..." | Auto-reconnect, re-join channel, history reloaded |
| Token expired | Back to login | Refresh fails with 401 |
| Flooding | "You are sending messages too fast" | `RateLimiter` rejects (5 per 3 s) |
| Retention job error | Nothing | Logged; retries at the next run |
| Two tabs at limit | "TOO_MANY_SESSIONS" | CONNECT is refused after 5 sessions |

## 10. How it would scale

```mermaid
flowchart LR
  s0["Today<br/>1 instance<br/>in-memory broker, presence, limits"]
  s1["Step 1<br/>Add Testcontainers + OpenAPI<br/>(quality, no behaviour change)"]
  s2["Step 2<br/>Move presence and rate limits<br/>to Redis"]
  s3["Step 3<br/>External broker relay<br/>RabbitMQ or Redis pub/sub"]
  s4["Step 4<br/>2+ app instances behind<br/>a load balancer"]
  s5["Step 5<br/>Read replicas, message partitioning,<br/>object store for files"]
  s0 --> s1 --> s2 --> s3 --> s4 --> s5
```

What blocks scaling out today: presence, rate limits and the broker are **in-process memory**. Everything else (accounts, messages, login) is already stateless or in the database.

---

# Part B: Low-Level Design (LLD)

*The question LLD answers: inside the box, which classes exist, what do they own, and how exactly do they behave?*

## B1. Package map

```
com.vishal.livechat
├── LiveChatApplication      entry point, @EnableScheduling, prod config check
├── config/                  WebSocketConfig, AuthChannelInterceptor, PasswordConfig,
│                            ProductionConfigCheck, StompPrincipal
├── web/                     AuthController, RoomController, ChatController,
│                            RestExceptionHandler, ClientIpResolver
├── service/                 AccountService, RoomService, ChannelAdminService, MessageService,
│                            ReceiptService, PresenceService, RoomPermissions, TokenService,
│                            RetentionService, UndoBackupService, RateLimiter, AuthThrottle,
│                            ChatException, ReceiptStatus
├── domain/                  Room, RoomMember, ChatMessage, MessageReceipt, UserAccount,
│                            RoomRole, RoomVisibility
├── repo/                    Room/Member/Message/MessageReceipt/Account repositories, UnreadCount
├── dto/                     Dtos (all request and response records)
└── event/                   WebSocketEventListener (disconnect handling)
```

## B2. Class diagrams

### B2.1 Who depends on whom

```mermaid
classDiagram
  direction LR
  class AuthController
  class RoomController
  class ChatController
  class AuthChannelInterceptor
  class WebSocketEventListener

  class AccountService
  class RoomService
  class ChannelAdminService
  class MessageService
  class ReceiptService
  class PresenceService
  class RoomPermissions
  class TokenService
  class UndoBackupService
  class RetentionService
  class RateLimiter
  class AuthThrottle

  AuthController --> AccountService
  AuthController --> TokenService
  AuthController --> RoomService
  AuthController --> AuthThrottle
  AuthController --> RoomPermissions
  RoomController --> RoomService
  RoomController --> ChannelAdminService
  RoomController --> MessageService
  RoomController --> PresenceService
  RoomController --> TokenService
  ChatController --> MessageService
  ChatController --> ReceiptService
  ChatController --> RoomService
  ChatController --> PresenceService
  AuthChannelInterceptor --> TokenService
  AuthChannelInterceptor --> PresenceService
  AuthChannelInterceptor --> RoomService
  WebSocketEventListener --> PresenceService
  RoomService --> RoomPermissions
  RoomService --> PresenceService
  ChannelAdminService --> RoomService
  ChannelAdminService --> RoomPermissions
  MessageService --> RoomService
  MessageService --> RoomPermissions
  MessageService --> RateLimiter
  MessageService --> UndoBackupService
  AccountService --> RateLimiter
```

*Reading tip:* every arrow points from a caller to the thing it uses. There are **no arrows going upward**, and no cycles.

### B2.2 The domain model

```mermaid
classDiagram
  class Room {
    Long id
    String name
    String owner
    RoomVisibility visibility
    Instant createdAt
  }
  class RoomMember {
    Long id
    Long roomId
    String username
    RoomRole role
    Long lastReadMessageId
  }
  class ChatMessage {
    Long id
    Long roomId
    String sender
    String text
    Instant sentAt
    Instant editedAt
    Instant deletedAt
    String deletedBy
    String deletedText
    +markDeleted(by, when)
    +restore()
    +canRestore() boolean
    +edit(text, when)
  }
  class MessageReceipt {
    Long id
    Long messageId
    String username
    Instant deliveredAt
    Instant seenAt
  }
  class UserAccount {
    Long id
    String username
    String usernameLower
    String passwordHash
    String recoveryHash
    Instant passwordChangedAt
  }
  class RoomVisibility {
    <<enumeration>>
    PUBLIC
    PRIVATE
  }
  class RoomRole {
    <<enumeration>>
    MEMBER
    ADMIN
  }
  Room "1" --> "many" ChatMessage : roomId
  Room "1" --> "many" RoomMember : roomId
  ChatMessage "1" --> "many" MessageReceipt : messageId
  Room --> RoomVisibility
  RoomMember --> RoomRole
```

### B2.3 Responsibility cards

| Class | Single responsibility | Owns state? |
|---|---|---|
| `AccountService` | Register, authenticate, reset, recovery codes, admin reset | Failure counters (RAM) |
| `TokenService` | Create, verify, refresh JWTs | No (the secret is config) |
| `RoomService` | Channel list, create, join, leave, unread counts, access checks | No |
| `ChannelAdminService` | Members list, promote, demote, remove, invite suggestions, delete channel | No |
| `MessageService` | Post, edit, delete, restore, history | Message rate limiter |
| `ReceiptService` | Delivered and seen bookkeeping | No |
| `PresenceService` | Who is connected and inside which channel | Yes (RAM) |
| `RoomPermissions` | The single answer to "who may do what" | Site-admin set (config) |
| `RetentionService` | Delete old messages in batches | No |
| `UndoBackupService` | Erase undo copies after the window | "Recent deletion" timestamp |
| `RateLimiter` | Sliding window counter per key | Yes (RAM) |
| `AuthThrottle` | Per-IP limits on register and login | Yes (RAM) |
| `ClientIpResolver` | Work out the real client IP behind the proxy | No |
| `AuthChannelInterceptor` | Gatekeeper for STOMP CONNECT and SUBSCRIBE | No |

## B3. Data model

```mermaid
erDiagram
  ROOM ||--o{ CHAT_MESSAGE : contains
  ROOM ||--o{ ROOM_MEMBER : has
  CHAT_MESSAGE ||--o{ MESSAGE_RECEIPT : acknowledged_by

  ROOM {
    bigint id PK
    varchar name UK
    varchar owner "null for built-in channels"
    varchar visibility "PUBLIC or PRIVATE"
    timestamptz created_at
  }
  CHAT_MESSAGE {
    bigint id PK
    bigint room_id FK
    varchar sender
    varchar body "blank when deleted"
    timestamptz sent_at
    timestamptz edited_at
    timestamptz deleted_at
    varchar deleted_by
    varchar deleted_text "undo copy, 60 s"
  }
  ROOM_MEMBER {
    bigint id PK
    bigint room_id FK
    varchar username "lower-case"
    varchar member_role "MEMBER or ADMIN"
    bigint last_read_message_id
  }
  MESSAGE_RECEIPT {
    bigint id PK
    bigint message_id FK
    varchar username
    timestamptz delivered_at
    timestamptz seen_at
  }
  USER_ACCOUNT {
    bigint id PK
    varchar username
    varchar username_lower UK
    varchar password_hash "BCrypt"
    varchar recovery_hash "BCrypt"
    timestamptz recovery_created_at
    timestamptz password_changed_at
    timestamptz created_at
  }
```

*Notes:* `USER_ACCOUNT` is linked **by username text**, not by a foreign key (`ROOM_MEMBER.username`, `CHAT_MESSAGE.sender`, `MESSAGE_RECEIPT.username`). Usernames in `ROOM_MEMBER` are stored lower-case so membership checks ignore case. Unique keys: `room.name`, `user_account.username_lower`, `(room_id, username)` on members, `(message_id, username)` on receipts.

<details>
<summary><b>Migration history (V1 to V7)</b></summary>

| Version | Adds |
|---|---|
| V1 | `room`, `chat_message`, index, 3 built-in channels |
| V2 | `owner`, `visibility`, `room_member` |
| V3 | `user_account` |
| V4 | `message_receipt` |
| V5 | `member_role`, `edited_at`, `deleted_at`, `deleted_by` (owners become admins) |
| V6 | `last_read_message_id` (initialised to "all read"), index on `(room_id, id)` |
| V7 | `deleted_text`, `recovery_hash`, `recovery_created_at`, `password_changed_at` |

</details>

## B4. Detailed behaviour (sequence diagrams)

<details>
<summary><b>B4.1 Token refresh and session restore</b></summary>

```mermaid
sequenceDiagram
  autonumber
  participant P as Page load
  participant LS as localStorage
  participant AC as AuthController
  participant TS as TokenService
  P->>LS: read {token, user, lastSeen}
  alt lastSeen older than 10 minutes
    P->>LS: clear, show login
  else recent
    P->>AC: POST /api/session/refresh (old token)
    AC->>TS: verify signature + expiry
    AC->>AC: account still exists?
    AC->>TS: refresh (auth_time + 24 h still in the future?)
    alt ok
      TS-->>P: new token, same auth_time
      P->>LS: save, start session, connect socket
    else too old or invalid
      AC-->>P: 401, show login
    end
  end
```

</details>

<details>
<summary><b>B4.2 Delete a message and undo it</b></summary>

```mermaid
sequenceDiagram
  autonumber
  participant U as Deleter's browser
  participant RC as RoomController
  participant MS as MessageService
  participant UB as UndoBackupService
  participant D as Database
  participant O as Everyone else
  U->>RC: DELETE /api/rooms/7/messages/55
  RC->>MS: delete(7, 55, actor)
  MS->>MS: author or admin?
  MS->>D: blank the body, keep old text in deleted_text, set deleted_by
  MS->>UB: noteDeletion()
  RC-->>O: broadcast message (deleted=true)
  Note over U: row shows You deleted this message, with an UNDO link
  alt UNDO within 60 s
    U->>RC: POST /messages/55/restore
    RC->>MS: restore: same person, copy still there, window ok
    MS->>D: body = deleted_text, clear deleted fields
    RC-->>O: broadcast restored message
  else window passes
    UB->>D: sweep: deleted_text = null  (every 15 s while pending)
    Note over D: deletion is now permanent
  end
```

</details>

<details>
<summary><b>B4.3 Forgot password with a recovery code</b></summary>

```mermaid
sequenceDiagram
  autonumber
  actor U as User
  participant AC as AuthController
  participant ACC as AccountService
  participant D as Database
  U->>AC: POST /api/password/reset {username, code, newPassword}
  AC->>AC: per-IP login throttle
  AC->>ACC: resetPassword
  ACC->>ACC: blocked? (name+IP 5/15 min, name 20/h)
  ACC->>D: load account
  ACC->>ACC: BCrypt compare code (dummy hash if none)
  alt code correct
    ACC->>D: new password hash, passwordChangedAt
    ACC->>D: new recovery hash (old code is used up)
    ACC-->>U: new recovery code (shown once)
  else wrong, unknown user, or no code
    ACC->>ACC: count failure
    ACC-->>U: 400 RESET_FAILED (same message)
  end
```

</details>

<details>
<summary><b>B4.4 Remove a member (owner is protected)</b></summary>

```mermaid
sequenceDiagram
  autonumber
  participant A as Admin's browser
  participant RC as RoomController
  participant CS as ChannelAdminService
  participant PR as PresenceService
  participant T as Removed user's browser
  A->>RC: DELETE /api/rooms/7/members/peter
  RC->>CS: removeMember
  CS->>CS: actor is admin?
  CS->>CS: target is the owner? → 403 OWNER_PROTECTED
  CS->>CS: target is the actor? → 400 CANNOT_REMOVE_SELF
  CS->>CS: delete room_member row (transaction)
  RC->>PR: removeUser(7, peter)  (all his tabs)
  RC-->>A: updated member list
  RC-->>T: /user/queue/rooms  type=REMOVED
  Note over T: page leaves the channel and refreshes the list
```

</details>

<details>
<summary><b>B4.5 Background retention job</b></summary>

```mermaid
sequenceDiagram
  autonumber
  participant S as Scheduler (1 min after start, then 6 h)
  participant RS as RetentionService
  participant D as Database
  S->>RS: scheduledRun()
  loop every channel
    RS->>D: ids of newest 50 messages
    alt fewer than 50 messages
      RS->>RS: skip (nothing may be deleted)
    else
      loop batches of 500
        RS->>D: begin, find ids older than 90 days and below the newest-50 line
        RS->>D: delete their receipts then the messages, commit
      end
    end
  end
```

</details>

<details>
<summary><b>B4.6 Site-admin temporary password</b></summary>

```mermaid
sequenceDiagram
  autonumber
  participant A as Site admin
  participant AC as AuthController
  participant RP as RoomPermissions
  participant ACC as AccountService
  A->>AC: POST /api/admin/reset-password {username}
  AC->>RP: isSiteAdmin(caller)?
  alt not an admin
    AC-->>A: 403 NOT_SITE_ADMIN
  else
    AC->>ACC: adminResetPassword(target)
    ACC->>ACC: target is a site admin? → 403 ADMIN_PROTECTED
    ACC->>ACC: random 12 characters → BCrypt → save
    AC-->>A: temporary password (shown once, never logged)
  end
  Note over A: passes it on privately, then the user logs in and uses Change password
```

</details>

## B5. State machines

### B5.1 A message through its life

```mermaid
stateDiagram-v2
  [*] --> Active: posted
  Active --> Edited: author edits (within 15 min)
  Edited --> Edited: edit again
  Active --> DeletedUndoable: author or admin deletes
  Edited --> DeletedUndoable: delete
  DeletedUndoable --> Active: Undo by the deleter (within 60 s)
  DeletedUndoable --> DeletedFinal: 60 s pass, copy erased
  Active --> Purged: older than 90 days and not in newest 50
  Edited --> Purged: same rule
  DeletedFinal --> Purged: same rule
  Purged --> [*]
```

### B5.2 The ticks on your own message

```mermaid
stateDiagram-v2
  [*] --> Sent: saved on the server
  Sent --> Delivered: any other member's browser received it
  Delivered --> Seen: any other member viewed it
  Sent --> Seen: seen while offline, then opened
  Seen --> [*]
```

*Display:* Sent ✓ grey · Delivered ✓✓ grey · Seen ✓✓ green. Only the author learns this.

### B5.3 The connection badge

```mermaid
stateDiagram-v2
  [*] --> Connecting
  Connecting --> Online: CONNECTED
  Online --> Reconnecting: socket closes
  Reconnecting --> Online: reconnected
  Reconnecting --> WakingUp: still down after 10 s
  WakingUp --> Online: server answers
  Online --> LoggedOut: log out, or UNAUTHORIZED
  LoggedOut --> [*]
```

### B5.4 A person's relationship to a channel

```mermaid
stateDiagram-v2
  [*] --> Outside
  Outside --> Member: join (public) or invited (private)
  Member --> Admin: promoted by an admin
  Admin --> Member: demoted by an admin
  Member --> Outside: leave, or removed by an admin
  Admin --> Outside: leave, or removed by an admin
  Outside --> Owner: creates the channel
  Owner --> [*]: deletes the channel
```

*The owner can never be demoted, removed or leave; they delete the channel instead.*

## B6. Who may do what (permission decision)

```mermaid
flowchart TD
  start(["Action requested<br/>by user U in channel C"]) --> exists{"Can U see C?<br/>public, or U is a member"}
  exists -- "no" --> nf["404 ROOM_NOT_FOUND<br/>(same as a missing channel)"]
  exists -- "yes" --> kind{"Which action?"}
  kind -- "chat, edit own, delete own" --> ok1["Allowed if U is a member"]
  kind -- "moderate: delete others, invite, promote, demote, remove, delete channel" --> adm{"Is U an admin of C?"}
  adm -- "owner or ADMIN row" --> ok2["Allowed"]
  adm -- "site admin AND C is PUBLIC" --> ok2
  adm -- "site admin AND C is PRIVATE" --> no1["403 NOT_ADMIN"]
  adm -- "plain member" --> no1
  ok2 --> prot{"Target is the owner?"}
  prot -- "yes" --> no2["403 OWNER_PROTECTED"]
  prot -- "no" --> done["Do it (inside a transaction)"]
```

The full role table is in the [README](../README.md#roles).

## B7. API contract

<details>
<summary><b>REST endpoints</b> (all need <code>Authorization: Bearer ...</code> unless marked open)</summary>

| Method and path | Purpose | Notable errors |
|---|---|---|
| `POST /api/register` (open) | Create account; returns token + one-time recovery code | `ACCOUNT_EXISTS`, `USERNAME_RESERVED`, 429 |
| `POST /api/login` (open) | Returns token | 401 invalid credentials, 429 locked |
| `POST /api/password/reset` (open) | Username + recovery code + new password; returns a new code | `RESET_FAILED`, 429 |
| `POST /api/session/refresh` | Swap token for a fresh one (24 h cap) | 401 |
| `GET /api/me` | `{username, siteAdmin}` | 401 |
| `POST /api/account/password` | Change password (needs current) | 401 |
| `POST /api/account/recovery-code` | New recovery code (needs password) | 401 |
| `POST /api/admin/reset-password` | Site admin: temporary password | `NOT_SITE_ADMIN`, `ADMIN_PROTECTED`, `USER_NOT_FOUND` |
| `GET /api/rooms` | Visible channels with `member`, `role`, `admin`, `unread` | none |
| `POST /api/rooms` | Create `{name, visibility}` | `ROOM_EXISTS`, `ROOM_LIMIT` |
| `POST /api/rooms/{id}/join` | Join a public channel | `ROOM_NOT_FOUND` |
| `DELETE /api/rooms/{id}/membership` | Leave | `OWNER_CANNOT_LEAVE` |
| `DELETE /api/rooms/{id}?confirmName=` | Delete channel | `NOT_ADMIN`, `BUILT_IN_CHANNEL`, `CONFIRM_MISMATCH` |
| `GET /api/rooms/{id}/members` | Members and roles | `ROOM_NOT_FOUND` |
| `POST /api/rooms/{id}/members` | Invite to a private channel | `NOT_ADMIN`, `USER_NOT_FOUND`, `NOT_PRIVATE` |
| `DELETE /api/rooms/{id}/members/{user}` | Remove a member | `OWNER_PROTECTED`, `CANNOT_REMOVE_SELF`, `NOT_A_MEMBER` |
| `GET /api/rooms/{id}/user-suggestions?q=` | Invite box suggestions (admins only) | `NOT_ADMIN` |
| `POST /api/rooms/{id}/admins`, `DELETE .../admins/{user}` | Promote / demote | `OWNER_PROTECTED`, `NOT_A_MEMBER` |
| `GET /api/rooms/{id}/messages?limit=` | History (default 50, max 100) | `ROOM_NOT_FOUND` |
| `PATCH /api/rooms/{id}/messages/{mid}` | Edit own message (15 min) | `EDIT_WINDOW_PASSED`, `NOT_AUTHOR`, `MESSAGE_DELETED` |
| `DELETE /api/rooms/{id}/messages/{mid}` | Delete own, or any as admin | `NOT_ALLOWED` |
| `POST /api/rooms/{id}/messages/{mid}/restore` | Undo a delete | `UNDO_EXPIRED`, `NOT_DELETER` |
| `GET /actuator/health` (open) | Health | none |

</details>

<details>
<summary><b>STOMP destinations</b></summary>

| Direction | Destination | Payload |
|---|---|---|
| client → server | `/app/room.join/{id}`, `/app/room.leave/{id}` | none |
| client → server | `/app/chat.send/{id}` | `{text}` |
| client → server | `/app/chat.typing/{id}` | none |
| client → server | `/app/chat.private` | `{to, text}` |
| client → server | `/app/chat.delivered/{id}` | `{messageIds}` |
| client → server | `/app/chat.seen/{id}` | `{upToMessageId}` |
| server → room | `/topic/room.{id}.messages` | message (also edits, deletes, restores) |
| server → room | `/topic/room.{id}.presence` | `{type, user, onlineUsers}` |
| server → room | `/topic/room.{id}.typing` | `{user}` |
| server → room | `/topic/room.{id}.roles` | `{roomId, username, role}` |
| server → everyone | `/topic/rooms` | channel created / deleted |
| server → one user | `/user/queue/receipts` | tick updates for the author |
| server → one user | `/user/queue/activity` | `{roomId, messageId, sender}` (no text) |
| server → one user | `/user/queue/rooms` | invited / `DELETED` / `REMOVED` |
| server → one user | `/user/queue/private`, `/user/queue/errors` | direct message / error |

Only these destinations can be subscribed to; room topics also need membership for private channels.

</details>

<details>
<summary><b>Error model</b></summary>

Every failure is a `ChatException(code, message, httpStatus)`, turned into JSON `{code, message}` by `RestExceptionHandler` (REST) or sent to `/user/queue/errors` (STOMP).

| HTTP | Codes |
|---|---|
| 400 | `EMPTY_MESSAGE`, `MESSAGE_TOO_LONG`, `EDIT_WINDOW_PASSED`, `MESSAGE_DELETED`, `NOT_IN_ROOM`, `NOT_PRIVATE`, `OWNER_CANNOT_LEAVE`, `BUILT_IN_CHANNEL`, `CONFIRM_MISMATCH`, `CANNOT_REMOVE_SELF`, `PASSWORD_TOO_LONG`, `USERNAME_RESERVED`, `RESET_FAILED`, `UNDO_EXPIRED` |
| 401 | invalid credentials, missing or expired token |
| 403 | `NOT_ADMIN`, `NOT_ALLOWED`, `NOT_AUTHOR`, `NOT_DELETER`, `OWNER_PROTECTED`, `NOT_SITE_ADMIN`, `ADMIN_PROTECTED` |
| 404 | `ROOM_NOT_FOUND`, `MESSAGE_NOT_FOUND`, `NOT_A_MEMBER`, `USER_NOT_FOUND`, `USER_OFFLINE` |
| 409 | `ACCOUNT_EXISTS`, `ROOM_EXISTS`, `ROOM_LIMIT` |
| 429 | rate limit or lockout |

</details>

## B8. Algorithms and rules in detail

<details>
<summary><b>Sliding-window rate limiter</b></summary>

`RateLimiter(maxEvents, windowMs)` keeps, per key, a queue of timestamps.

```
tryAcquire(key):
    drop timestamps older than (now - window)
    if count >= maxEvents: return false
    add now; return true
isBlocked(key): same pruning, but only reads
clear(key): forget the key (used after a successful login)
```

| Limiter | Key | Limit |
|---|---|---|
| Messages | username | 5 per 3 s |
| Register | client IP | 10 per hour |
| Login / reset / change password | client IP | 60 per 10 min |
| Failed logins | name + IP | 5 per 15 min |
| Failed logins | name | 30 per hour |
| Failed recovery codes | name + IP / name | 5 per 15 min / 20 per hour |

</details>

<details>
<summary><b>Unread count</b></summary>

For a user U and each joined channel R:

```
unread(R) = count of messages m where
            m.room = R AND m.id > member(R,U).last_read_message_id
            AND m.sender ≠ U AND m.deleted_at is null
```
- A new member starts at the channel's newest id (history is not "unread").
- `/app/chat.seen` moves `last_read_message_id` forward (never back, never past the newest).
- One grouped query returns all channels at once (no N+1).

</details>

<details>
<summary><b>Retention rule</b></summary>

A message is deleted only if **both** hold: it is older than 90 days, and it is not among the newest 50 of its channel. Receipts go first, then messages, in batches of 500 (one transaction per batch). Channels and accounts are never touched.

</details>

<details>
<summary><b>Presence model</b></summary>

Three in-memory maps in `PresenceService`: session → username; username → set of sessions (limit 5); channel → (session → username). A person counts as "online in a channel" while at least one of their tabs is inside it; `LEFT` is announced only when the last tab leaves. `WebSocketEventListener` cleans up on disconnect.

</details>

<details>
<summary><b>Recovery code and temporary password</b></summary>

12 characters from `ABCDEFGHJKMNPQRSTUVWXYZ23456789` (no look-alikes) using `SecureRandom`, about 59 bits. Shown as `XXXX-XXXX-XXXX`; case, spaces and dashes are ignored when typing. Only `BCrypt(code)` is stored. A site-admin temporary password uses the same generator.

</details>

<details>
<summary><b>Client IP resolution behind a proxy</b></summary>

`X-Forwarded-For: client, proxy1, proxy2`. With `PROXY_HOPS = n` the app takes the entry **n positions from the right** (the last ones were added by trusted proxies); anything the client forged sits on the left and is ignored. With `0` hops the header is ignored entirely.

</details>

## B9. Configuration reference

| Property | Default | Meaning |
|---|---|---|
| `livechat.jwt.ttl-hours` / `max-session-hours` | 2 / 24 | Token life / maximum session age |
| `livechat.auth.bcrypt-strength` | 10 | BCrypt cost |
| `livechat.auth.max-failed-logins` / `lockout-minutes` | 5 / 15 | Lockout |
| `livechat.auth.register-per-ip-per-hour` / `login-per-ip-per-10min` | 10 / 60 | Per-IP limits |
| `livechat.rate-limit.max-messages` / `window-ms` | 5 / 3000 | Message flood limit |
| `livechat.limits.max-rooms` | 20 | Channels in total |
| `livechat.limits.max-message-length` | 500 | Characters |
| `livechat.limits.history-default` / `history-max` | 50 / 100 | History size |
| `livechat.limits.edit-window-minutes` | 15 | Edit window |
| `livechat.limits.undo-window-seconds` | 60 | Undo window |
| `livechat.limits.max-sessions-per-user` | 5 | Tabs per account |
| `livechat.retention.*` | on, 90 days, keep 50, batch 500 | Clean-up |
| `livechat.site-admins` | none | Moderators of public channels |
| `livechat.proxy.hops` | 0 (prod 1) | Trusted proxies |

## B10. Testing strategy

```mermaid
flowchart BT
  u["Unit tests with Mockito<br/>services in isolation: permissions, accounts, messages, receipts, limits"]
  i["Integration tests with a real context<br/>real H2 database + real WebSocket clients<br/>full journeys: login, rooms, ticks, roles, throttling"]
  m["Manual and browser checks<br/>UI behaviour, phone and desktop layouts, PostgreSQL in Docker"]
  u --> i --> m
```

| Layer | Examples | Count |
|---|---|---|
| Unit | `RoomPermissionsTest`, `AccountServiceTest`, `MessageServiceTest`, `RateLimiterTest` | most of the 205 |
| Integration | `LiveChatIntegrationTest` (46), `AuthThrottleIntegrationTest` (4), `RetentionAndUnreadTest` | about 55 |
| CI | GitHub Actions `mvn verify` on every push | all |

## B11. Naming and style rules used in the code

- Usernames are stored twice: display casing in `username`, lower-case in `username_lower` (and lower-case in membership rows).
- Every public service method that changes more than one row is `@Transactional`.
- Broadcasts happen **after** the transaction commits.
- User-visible text is only ever inserted with `textContent`.
- Errors are `ChatException` with a stable `code`; the page may map a code to friendlier wording.

## B12. Add a feature checklist

1. **Write the rule down** (who can do it, limits, what happens on failure).
2. **Migration:** add `V8__...sql` if the schema changes. Never edit an applied migration.
3. **Entity and repository:** add fields; prefer one grouped query over a loop.
4. **Service:** put the rule here; check permission with `RoomPermissions`; mark `@Transactional`.
5. **Controller:** read the token, call one service method, broadcast after it returns.
6. **If it is live:** add the destination to the whitelist in `AuthChannelInterceptor`.
7. **Page:** render with `textContent`; handle the error codes.
8. **Tests:** a Mockito test for the rule, an integration test for the journey.
9. **Docs:** update the README tables and this file.
