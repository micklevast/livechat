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
