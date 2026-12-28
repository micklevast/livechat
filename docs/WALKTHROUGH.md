# Walkthrough for a .NET developer

How to read this project, in order, with the .NET idea each part maps to.

## 1. .NET to Spring cheat sheet (as used in this project)

| This project | .NET equivalent |
|---|---|
| `pom.xml` | `.csproj` |
| `LiveChatApplication` (`@SpringBootApplication`) | `Program.cs` (`WebApplication.CreateBuilder`) |
| `application.yml`, `application-prod.yml` | `appsettings.json`, `appsettings.Production.json` |
| `@Value("${...}")` | `IConfiguration["..."]` / `IOptions<T>` |
| `@Service`, `@Component` + constructor injection | `services.AddSingleton<T>()` + constructor injection |
| `@RestController`, `@GetMapping`, `@PostMapping` | `[ApiController]`, `[HttpGet]`, `[HttpPost]` |
| `@RequestBody`, `@PathVariable`, `@RequestParam` | `[FromBody]`, route values, `[FromQuery]` |
| `@Valid` + `@Pattern`/`@NotBlank` | DataAnnotations + `ModelState` |
| `@RestControllerAdvice` + `ProblemDetail` | `UseExceptionHandler` / `IProblemDetailsService` |
| `record` DTOs | C# `record` types |
| Spring Data JPA repositories | EF Core `DbContext` / `DbSet<T>` |
| `@Entity`, `@Id`, `@Column` | EF entities + `[Key]`, `[Column]` |
| Flyway `V1__init.sql` | EF Core migrations |
| `@Transactional` | `SaveChanges` unit of work / `TransactionScope` |
| `@EnableWebSocketMessageBroker` + STOMP | SignalR hubs and groups |
| `@MessageMapping` method | A SignalR hub method |
| `SimpMessagingTemplate` | `IHubContext<T>` |
| `ChannelInterceptor` | SignalR/ASP.NET middleware |
| `@EventListener(SessionDisconnectEvent)` | `Hub.OnDisconnectedAsync` |
| `/topic/room.1.messages` subscription | SignalR group `room-1` |
| `/user/queue/...` | `Clients.User(userId)` |
| Actuator `/actuator/health` | `MapHealthChecks("/health")` |
| JUnit 5 + AssertJ + Mockito | xUnit + FluentAssertions + Moq |
| `@SpringBootTest(RANDOM_PORT)` | `WebApplicationFactory<T>` |

## 2. Suggested reading order (about 90 minutes)

1. `pom.xml`: what each dependency is for (the comments map them to .NET).
2. `application.yml`, `application-prod.yml`: configuration and profiles.
3. `db/migration/V1__init.sql`: the schema.
4. `domain/` and `repo/`: entities and repositories (no SQL written by hand).
5. `dto/Dtos.java`: every message shape in one file.
6. `service/`: the business rules. Start with `MessageService`, then `PresenceService`.
7. `web/AuthController`, `web/RoomController`: the REST side, close to ASP.NET Web API.
8. `config/WebSocketConfig`: the broker, prefixes and heartbeats.
9. `config/AuthChannelInterceptor`: how the JWT is checked on connect.
10. `web/ChatController`: the real-time side. This is the heart of the app.
11. `event/WebSocketEventListener`: disconnect handling.
12. `static/app.js`: the browser client.
13. Tests, ending with `integration/LiveChatIntegrationTest`.

## 3. Trace one request: sending a chat message

1. Browser runs `client.publish({destination: '/app/chat.send/1', body: '{"text":"hi"}'})` (app.js).
2. The frame arrives over the open WebSocket and enters the **inbound channel**.
3. `AuthChannelInterceptor.preSend` sees a non-CONNECT frame and lets it pass (identity was set at CONNECT).
4. Spring matches `/app/chat.send/{roomId}` to `ChatController.send` (the `/app` prefix is stripped).
5. `roomId` is bound from the path, the JSON becomes `SendMessageRequest`, `Principal` is the logged-in user.
6. `send` checks the sender joined the room (`PresenceService.isMember`).
7. `MessageService.post` validates text, applies the rate limit and saves a `ChatMessage` (JPA, in a transaction).
8. `messaging.convertAndSend("/topic/room.1.messages", response)` hands the JSON to the broker.
9. The broker delivers it to every session subscribed to that topic. Their `subscribe` callback in app.js renders it.
10. If anything threw a `ChatException`, `handleChatException` sends the error only to that user at `/user/queue/errors`.

## 4. Trace a connection

1. `POST /api/login` returns a JWT (`TokenService.issue`).
2. The browser opens `wss://host/ws` and sends a STOMP `CONNECT` frame with `Authorization: Bearer <jwt>`.
3. `AuthChannelInterceptor` verifies the token, calls `PresenceService.registerSession` (rejects duplicate names) and attaches a `StompPrincipal`.
4. The browser subscribes to `/user/queue/*` and, per room, to `/topic/room.{id}.*`, then publishes `/app/room.join/{id}`.
5. `ChatController.join` adds the session to the room and broadcasts a `JOINED` presence event.
6. When the tab closes, Spring publishes `SessionDisconnectEvent`; `WebSocketEventListener` removes the user and broadcasts `LEFT` to each room they were in.

## 4b. Trace one access check: entering a private room

1. The UI first calls `GET /api/rooms/{id}/messages`. `RoomController.history` calls `RoomService.requireAccessible(id, user)`.
2. `requireAccessible` loads the room and checks `accessible(room, user)`: public rooms pass; private rooms need a row in `room_member` for the lowercased username.
3. A non-member gets `ROOM_NOT_FOUND` (404), the same answer as for a missing room, and the UI stops before subscribing.
4. A modified client could skip step 1 and subscribe anyway. `AuthChannelInterceptor.authorizeSubscription` catches that: every SUBSCRIBE frame to `/topic/room.{id}.*` calls `RoomService.canAccess`. A refusal is a STOMP ERROR frame and the connection is closed.
5. `ChatController.join` and the REST invite endpoint apply the same rule, so there is no path around it.

The point to remember: **hiding something in the UI is not security.** Every rule is enforced on the server, at each entry point.

## 4c. Trace one login

1. The page sends `POST /api/login {"username":"mixedcase","password":"..."}` (app.js, `login-form` submit).
2. `AuthController.login` calls `AccountService.authenticate`.
3. `authenticate` first asks the lockout counter whether this name is blocked (`RateLimiter.isBlocked`).
4. It loads the account by the lower-cased name. For an unknown name it still runs BCrypt against a dummy hash, so the response time is the same.
5. `BCryptPasswordEncoder.matches` compares the typed password with the stored hash (the salt and cost are inside the hash string).
6. Any failure records one strike and returns the same 401 "Invalid username or password". Success clears the strikes.
7. Only after the password is proven does the controller check whether that account is already connected (409), so strangers cannot learn who is online.
8. `TokenService.issue` signs a JWT whose subject is the username **as registered** ("MixedCase", not "mixedcase").
9. The browser opens the WebSocket with that token in the STOMP CONNECT frame (see section 4).

Registration is the same path with `AccountService.register`: reserved-name check, duplicate check (case-insensitive, backed by a unique database key for races), then `encoder.encode(password)` and save.

## 4d. Trace the ticks on one message

1. Alice sends; `ChatController.send` saves it and broadcasts it with `status: "SENT"`. Alice's page shows one tick (`applyTicks` in app.js).
2. Bob's browser receives it on the room topic and, in `onIncoming`, publishes `/app/chat.delivered/{room}` with the message id.
3. `ChatController.delivered` calls `ReceiptService.markDelivered`, which creates a `message_receipt` row (message, "bob", `delivered_at`) unless one exists. Messages Bob wrote himself are ignored.
4. The service returns a `Notice` per changed message: the author's name plus `{messageId, status, seenBy}`, where `ReceiptStatus` works out SENT, DELIVERED or SEEN from all receipts of that message.
5. `notifySenders` groups notices by author and sends them to `/user/queue/receipts` for that author only (never to the room). Alice's page calls `setTicks`, so the tick turns into a grey double tick.
6. When Bob's window is visible and focused (`viewing()`), his page publishes `/app/chat.seen/{room}` with the newest message id. `markSeen` finds every earlier unseen message from others, sets `seen_at`, and the tick turns green with a tooltip listing who saw it.
7. If Bob was offline, nothing happened at step 2. When he opens the channel, the history load plus his own JOINED event triggers `markSeen`, so the tick turns green then.
8. After a refresh, `MessageService.history` reads the receipts for the reader's own messages, so the ticks come back from the database. Other people's messages carry no receipt data.

## 4e. Trace an admin deleting someone else's message

1. The admin clicks the bin icon (shown by `renderActions` in app.js only because the channel list said `admin: true`). The page calls `DELETE /api/rooms/{id}/messages/{messageId}`.
2. `RoomController.deleteMessage` checks the token, then `MessageService.delete`.
3. `MessageService.delete` first calls `RoomService.requireAccessible` (can this user even see the channel?), loads the message, and allows the delete only if the caller is the author OR `RoomPermissions.isAdmin(room, caller)` is true.
4. `isAdmin` is the single place that decides "who may moderate here": the owner (from `room.owner`), a member whose `member_role` is ADMIN, or a configured site admin in a PUBLIC channel.
5. The message is soft-deleted: `ChatMessage.markDeleted` blanks the text and records who did it. The row stays so ordering and receipts keep working.
6. The controller broadcasts the updated message on the room's topic. Every open page finds the row by id in `state.rows` and `renderMessage` shows "Removed by <admin>".
7. Everything above is re-checked on the server each time. Hiding the button in the page is only a convenience: a modified client that calls the endpoint anyway gets a 403.

## 4f. Roles, channel deletion and sessions in one paragraph each

- **Promote and demote:** `ChannelAdminService.promote/demote` re-check that the caller is an admin, require the target to have joined, refuse to touch the owner, then flip `member_role` and the controller publishes a `RoleEvent` so open pages refresh their buttons.
- **Delete a channel:** `ChannelAdminService.deleteChannel` refuses built-in channels (no owner), non-admins and a wrong typed name. It deletes receipts, then messages, then memberships, then the room, in one transaction (children first because of the foreign keys). The controller then tells members: everyone for a public channel, only the members for a private one.
- **Staying logged in:** the page keeps the JWT, the username and a "last seen" time in `localStorage`. While a page is open it stamps "last seen" every 20 seconds (and as it is left). On load, if the stamp is under 10 minutes old, it calls `POST /api/session/refresh` and goes straight back into the chat; if it is older, it clears the storage and shows the login form. The server issues a fresh token but keeps the original `auth_time` claim, and refuses once that is older than 24 hours. Logging out removes the storage entry, and the `storage` event tells other open tabs to log out too.
- **Several tabs:** `PresenceService` keeps a set of sessions per username. A person is "in a room" while any of their sessions is, so closing one tab does not announce a "left".
- **Network limits:** `ClientIpResolver` reads the address `PROXY_HOPS` places from the right of `X-Forwarded-For` (the part your own proxy wrote, which a caller cannot forge), and `AuthThrottle` and the lockout in `AccountService` key on it.

## 5. Things that will look unfamiliar

- **No `Startup`/`Program` wiring code.** Auto-configuration plus classpath scanning registers things for you. Run with `--debug` to see what was configured and why.
- **Two constructors and `@Autowired`** (`RateLimiter`, `TokenService`): one is for Spring, one is for tests. Spring needs a hint to choose.
- **Getters instead of properties**, and **records** for immutable data.
- **Checked vs unchecked exceptions:** only `JOSEException`/`ParseException` (JWT library) are checked here.
- **`synchronized` in `PresenceService`:** simple mutual exclusion instead of `lock`.
- **Destinations are strings**, so typos fail silently. Keep them in one place (see the table in the README).

## 6. Exercises to make it yours (in increasing difficulty)

1. Add a `/api/rooms/{id}/online` endpoint that returns the usernames online in a room.
2. Add a `joinedAt` field to the presence event.
3. Write a `RoomServiceTest` with Mockito (copy the style of `MessageServiceTest`).
4. Add a profanity filter in `MessageService.validateOutgoing` with a unit test first.
5. Make the rate limit configurable per room.
6. Add `@WebMvcTest` slice tests for `RoomController` (check the Boot 4 package names for `WebMvcTest`).
7. Replace the demo login with Spring Security and real password hashing (BCrypt).
8. Replace the simple broker with RabbitMQ (`enableStompBrokerRelay`) and run two instances.
9. Move presence to Redis so it works across instances.

## 7. Debugging tips

- Browser DevTools > Network > WS > click `/ws` > Messages: you can see every STOMP frame.
- Set `logging.level.org.springframework.web.socket=DEBUG` and `...messaging=DEBUG` to see routing.
- If a message "does nothing", check the destination string and whether the user joined the room first.
- `curl http://localhost:8080/actuator/health` confirms the app is up.
- H2 is in memory, so restarting the app clears all history in dev.


## Unread counts, notifications, clean-up and the cold-start message

**Unread counts (.NET view: a "last read" watermark per user and channel).** `room_member.last_read_message_id` (migration V6) is the newest message a member has read. Unread = messages in that channel with a higher id, written by someone else, not deleted. `MessageRepository.countUnreadByRoom` returns the counts for all of a user's channels in one query and `RoomService.listVisible` puts them in `RoomResponse.unread`. A new member starts at the current newest id, so history from before they joined is not unread. The existing "seen" message from the page (`/app/chat.seen`) also calls `RoomService.markRead`, which only moves the watermark forward.

**Live updates.** After saving a message, `ChatController.send` calls `announceActivity`: for every other online member it sends an `ActivityEvent(roomId, messageId, sender)` to the private queue `/user/queue/activity` (like `Clients.User(x).SendAsync` in SignalR). It carries no text. The page (`onActivity` in `app.js`) adds one to that channel's badge unless you are looking at that channel, updates the tab title and, if you allowed notifications, shows a `Notification`. `/user/queue/activity` is in the whitelist in `AuthChannelInterceptor`.

**Clean-up (.NET view: a `BackgroundService` with a timer).** `RetentionService` is annotated `@Scheduled`; `@EnableScheduling` on the application class switches scheduling on. It deletes messages (and their receipts) older than `livechat.retention.days` but never the newest `keep-newest-per-room` of a channel, in batches of `batch-size`, each batch in its own transaction (`TransactionTemplate`). It runs 1 minute after start and then every 6 hours because the free host sleeps.

**Cold start.** Render's free service sleeps after 15 idle minutes. If the socket drops and does not come back within 10 seconds, `client.onWebSocketClose` in `app.js` switches the badge to "waking up..." and shows an explanation; the STOMP client keeps retrying and the badge turns green by itself.


## Recovery codes, undo delete and removing members

**Recovery code (.NET view: like an ASP.NET Identity recovery code, but we built it).** `AccountService.issueRecoveryCode` makes 12 random characters with `SecureRandom` (an alphabet without confusing characters), stores only `BCrypt(code)` in `user_account.recovery_hash` (migration V7) and returns the plain code once. `resetPassword` checks the code, sets a new password hash and issues a new code. A wrong username, a wrong code and an account without a code all give the same `RESET_FAILED` error and cost one BCrypt comparison, and failures are counted like failed logins (`failedResets`). `reissueRecoveryCode` needs the current password, so a stolen login token alone cannot take over an account.

**Undo delete.** `ChatMessage.markDeleted` now copies the text to `deleted_text` before blanking `body`. `MessageService.restore` checks: the message is deleted, the copy still exists, the window (60 s) has not passed and the caller is the person who deleted it. `UndoBackupService` is a `@Scheduled` job (every 15 s, only while a deletion happened recently) that sets `deleted_text` to null for deletions older than the window, which makes them permanent. The page shows a toast with an Undo button (`showUndoToast` in `app.js`).

**Remove member.** `ChannelAdminService.removeMember` (admins only; the owner and yourself are refused) deletes the `room_member` row. `RoomController.removeMember` then takes the person out of live presence, publishes a LEFT event and sends them a `REMOVED` event on `/user/queue/rooms`, which the page turns into a notice and a refreshed channel list.

**Admin reset and invite suggestions.** `AuthController.adminReset` checks `RoomPermissions.isSiteAdmin` (the same `SITE_ADMINS` list), then `AccountService.adminResetPassword` sets a random 12-character password and refuses other site admins. The page learns whether to show the tool from `GET /api/me`; the server re-checks on every use. `ChannelAdminService.suggestUsers` backs the invite dropdown: prefix search on `username_lower`, only for channel admins, at most 8 names, skipping people already inside.
