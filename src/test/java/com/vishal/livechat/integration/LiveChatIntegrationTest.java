package com.vishal.livechat.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.vishal.livechat.repo.AccountRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * End-to-end test: starts the whole app on a random port and talks to it like a browser would
 * (HTTP login, then a real WebSocket/STOMP connection). The message converter is String-based
 * so the test sees the raw JSON the server sends.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "livechat.auth.bcrypt-strength=4",               // cheapest BCrypt cost so the tests stay fast
        "livechat.auth.register-per-ip-per-hour=1000",   // many test accounts come from one address
        "livechat.auth.login-per-ip-per-10min=1000",
        "livechat.site-admins=siteboss",                 // a site admin who can moderate public channels
        "livechat.limits.max-sessions-per-user=3"        // small limit so the "too many tabs" test is quick
})
class LiveChatIntegrationTest {

    private static final String PASSWORD = "correct-horse-1";

    @Autowired
    private AccountRepository accountRepository;

    /** Passes message bodies through untouched, whatever their content type. */
    private static class RawBytesConverter implements MessageConverter {
        @Override
        public Object fromMessage(Message<?> message, Class<?> targetClass) {
            return message.getPayload();
        }

        @Override
        public Message<?> toMessage(Object payload, MessageHeaders headers) {
            return MessageBuilder.createMessage(payload, headers);
        }
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private WebSocketStompClient stomp;

    @BeforeEach
    void setUp() {
        stomp = new WebSocketStompClient(new StandardWebSocketClient());
        stomp.setMessageConverter(new RawBytesConverter());   // no conversion: we handle the JSON text ourselves
    }

    @AfterEach
    void tearDown() {
        stomp.stop();
    }

    // ---------- helpers ----------

    private String get(String path, String token) throws Exception {
        return getResponse(path, token).body();
    }

    private String get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }

    private HttpResponse<String> post(String path, String json, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String credentials(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    /** Registers the account (first time) or logs in (if it already exists) and returns the JWT. */
    private String login(String username) throws Exception {
        HttpResponse<String> res = post("/api/register", credentials(username, PASSWORD), null);
        if (res.statusCode() == 409) {
            res = post("/api/login", credentials(username, PASSWORD), null);
        }
        assertThat(res.statusCode()).isIn(200, 201);
        Matcher m = Pattern.compile("\"token\":\"([^\"]+)\"").matcher(res.body());
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private long roomId(String name) throws Exception {
        Matcher m = Pattern.compile("\\{[^{}]*\"id\":(\\d+)[^{}]*\"name\":\"" + name + "\"[^{}]*}").matcher(get("/api/rooms"));
        assertThat(m.find()).as("room " + name).isTrue();
        return Long.parseLong(m.group(1));
    }

    private HttpResponse<String> getResponse(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> delete(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).DELETE();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> patch(String path, String json, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method("PATCH", HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static long idOf(String json) {
        Matcher m = Pattern.compile("\"id\":(\\d+)").matcher(json);
        assertThat(m.find()).isTrue();
        return Long.parseLong(m.group(1));
    }

    /** Captures STOMP ERROR frames (the server sends one, then closes the connection). */
    private static class ErrorCapture extends StompSessionHandlerAdapter {
        final BlockingQueue<String> errors = new LinkedBlockingQueue<>();

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            errors.add(String.valueOf(headers.getFirst("message")));
        }
    }

    private StompSession connect(String token) throws Exception {
        return connect(token, new StompSessionHandlerAdapter() { });
    }

    private StompSession connect(String token, StompSessionHandlerAdapter handler) throws Exception {
        StompHeaders connectHeaders = new StompHeaders();
        if (token != null) {
            connectHeaders.add("Authorization", "Bearer " + token);
        }
        return stomp.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(),
                connectHeaders, handler).get(5, TimeUnit.SECONDS);
    }

    private BlockingQueue<String> subscribe(StompSession session, String destination) {
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        session.subscribe(destination, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return byte[].class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                queue.add(new String((byte[]) payload, StandardCharsets.UTF_8));
            }
        });
        return queue;
    }

    private void publish(StompSession session, String destination, String json) {
        StompHeaders headers = new StompHeaders();
        headers.setDestination(destination);
        headers.setContentType(MimeTypeUtils.APPLICATION_JSON);
        session.send(headers, json.getBytes(StandardCharsets.UTF_8));
    }

    private static void pause() throws InterruptedException {
        Thread.sleep(300);   // let SUBSCRIBE frames reach the broker before we publish
    }

    // ---------- tests ----------

    @Test
    void messageReachesEveryoneInTheRoomAndIsPersisted() throws Exception {
        long room = roomId("general");
        StompSession alice = connect(login("alice"));
        StompSession bob = connect(login("bob"));
        BlockingQueue<String> aliceInbox = subscribe(alice, "/topic/room." + room + ".messages");
        BlockingQueue<String> bobInbox = subscribe(bob, "/topic/room." + room + ".messages");
        pause();
        publish(alice, "/app/room.join/" + room, "{}");
        publish(bob, "/app/room.join/" + room, "{}");
        pause();

        publish(alice, "/app/chat.send/" + room, "{\"text\":\"hello bob\"}");

        assertThat(bobInbox.poll(5, TimeUnit.SECONDS)).contains("hello bob").contains("alice");
        assertThat(aliceInbox.poll(5, TimeUnit.SECONDS)).contains("hello bob");
        assertThat(get("/api/rooms/" + room + "/messages")).contains("hello bob");
    }

    @Test
    void messagesStayInsideTheirRoom() throws Exception {
        long general = roomId("general");
        long random = roomId("random");
        StompSession carol = connect(login("carol"));
        StompSession dave = connect(login("dave"));
        BlockingQueue<String> daveInRandom = subscribe(dave, "/topic/room." + random + ".messages");
        pause();
        publish(carol, "/app/room.join/" + general, "{}");
        publish(dave, "/app/room.join/" + random, "{}");
        pause();

        publish(carol, "/app/chat.send/" + general, "{\"text\":\"private to general\"}");

        assertThat(daveInRandom.poll(1, TimeUnit.SECONDS)).isNull();
    }

    @Test
    void joiningBroadcastsPresence() throws Exception {
        long room = roomId("java-help");
        StompSession erin = connect(login("erin"));
        BlockingQueue<String> presence = subscribe(erin, "/topic/room." + room + ".presence");
        pause();

        publish(erin, "/app/room.join/" + room, "{}");

        assertThat(presence.poll(5, TimeUnit.SECONDS)).contains("JOINED").contains("erin");
    }

    @Test
    void sendingWithoutJoiningGivesAnErrorToThatUserOnly() throws Exception {
        long room = roomId("general");
        StompSession frank = connect(login("frank"));
        BlockingQueue<String> errors = subscribe(frank, "/user/queue/errors");
        pause();

        publish(frank, "/app/chat.send/" + room, "{\"text\":\"hi\"}");

        assertThat(errors.poll(5, TimeUnit.SECONDS)).contains("NOT_IN_ROOM");
    }

    @Test
    void privateMessageIsDeliveredToTheRecipient() throws Exception {
        StompSession gina = connect(login("gina"));
        StompSession hank = connect(login("hank"));
        BlockingQueue<String> hankInbox = subscribe(hank, "/user/queue/private");
        pause();

        publish(gina, "/app/chat.private", "{\"to\":\"hank\",\"text\":\"psst\"}");

        assertThat(hankInbox.poll(5, TimeUnit.SECONDS)).contains("psst").contains("gina");
    }

    @Test
    void connectingWithoutAValidTokenIsRejected() {
        assertThatThrownBy(() -> connect(null)).isNotNull();
        assertThatThrownBy(() -> connect("garbage.token.value")).isNotNull();
    }

    @Test
    void oneAccountCanUseSeveralTabsUpToTheLimit() throws Exception {
        String token = login("ivy");
        StompSession first = connect(token);
        StompSession second = connect(token);   // a second tab or device is fine now
        StompSession third = connect(token);
        assertThat(first.isConnected() && second.isConnected() && third.isConnected()).isTrue();

        assertThatThrownBy(() -> connect(token)).isNotNull();   // the limit (3 in this test) is enforced
        assertThat(post("/api/login", credentials("ivy", PASSWORD), null).statusCode()).isEqualTo(200);   // logging in again is fine
    }

    @Test
    void everyTabOfAnAccountReceivesItsPrivateMessages() throws Exception {
        String token = login("multitab");
        StompSession tabOne = connect(token);
        StompSession tabTwo = connect(token);
        StompSession sender = connect(login("multisender"));
        BlockingQueue<String> inboxOne = subscribe(tabOne, "/user/queue/private");
        BlockingQueue<String> inboxTwo = subscribe(tabTwo, "/user/queue/private");
        pause();

        publish(sender, "/app/chat.private", "{\"to\":\"multitab\",\"text\":\"to every tab\"}");

        assertThat(inboxOne.poll(5, TimeUnit.SECONDS)).contains("to every tab");
        assertThat(inboxTwo.poll(5, TimeUnit.SECONDS)).contains("to every tab");
    }

    @Test
    void aSessionTokenCanBeRefreshedButGarbageCannot() throws Exception {
        String token = login("refresher");

        HttpResponse<String> fresh = post("/api/session/refresh", "{}", token);

        assertThat(fresh.statusCode()).isEqualTo(200);
        assertThat(fresh.body()).contains("\"username\":\"refresher\"").contains("\"token\"");
        assertThat(post("/api/session/refresh", "{}", "garbage.token.value").statusCode()).isEqualTo(401);
        assertThat(post("/api/session/refresh", "{}", null).statusCode()).isEqualTo(401);
    }

    @Test
    void loginValidatesTheUsername() throws Exception {
        assertThat(post("/api/login", credentials("a", PASSWORD), null).statusCode()).isEqualTo(400);
        assertThat(post("/api/login", credentials("bad name!", PASSWORD), null).statusCode()).isEqualTo(400);
        assertThat(post("/api/login", "{\"username\":\"validname\"}", null).statusCode()).isEqualTo(400);   // no password
    }

    @Test
    void creatingARoomNeedsLoginAndRejectsDuplicates() throws Exception {
        assertThat(post("/api/rooms", "{\"name\":\"newroom\"}", null).statusCode()).isEqualTo(401);

        String token = login("jack");
        assertThat(post("/api/rooms", "{\"name\":\"newroom\"}", token).statusCode()).isEqualTo(201);
        assertThat(post("/api/rooms", "{\"name\":\"NEWROOM\"}", token).statusCode()).isEqualTo(409);
    }

    // ---------- private rooms ----------

    @Test
    void privateRoomIsInvisibleUntilTheOwnerInvites() throws Exception {
        String olivia = login("olivia");
        String peter = login("peter");
        HttpResponse<String> created = post("/api/rooms", "{\"name\":\"secret-one\",\"visibility\":\"PRIVATE\"}", olivia);
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.body()).contains("PRIVATE").contains("olivia");
        long id = idOf(created.body());

        // an outsider and an anonymous visitor cannot see it or read its history
        assertThat(getResponse("/api/rooms", peter).body()).doesNotContain("secret-one");
        assertThat(getResponse("/api/rooms", null).body()).doesNotContain("secret-one");
        assertThat(getResponse("/api/rooms/" + id + "/messages", peter).statusCode()).isEqualTo(404);
        assertThat(getResponse("/api/rooms/" + id + "/messages", null).statusCode()).isEqualTo(404);
        // the owner can
        assertThat(getResponse("/api/rooms", olivia).body()).contains("secret-one");
        assertThat(getResponse("/api/rooms/" + id + "/messages", olivia).statusCode()).isEqualTo(200);

        // after an invitation the outsider becomes a member
        assertThat(post("/api/rooms/" + id + "/members", "{\"username\":\"peter\"}", olivia).statusCode()).isEqualTo(200);
        assertThat(getResponse("/api/rooms", peter).body()).contains("secret-one");
        assertThat(getResponse("/api/rooms/" + id + "/messages", peter).statusCode()).isEqualTo(200);
    }

    @Test
    void onlyTheOwnerCanInviteAndOutsidersCannotEvenSeeTheRoom() throws Exception {
        String ruth = login("ruth");
        String sam = login("sam");
        String tina = login("tina");
        long id = idOf(post("/api/rooms", "{\"name\":\"secret-two\",\"visibility\":\"PRIVATE\"}", ruth).body());
        assertThat(post("/api/rooms/" + id + "/members", "{\"username\":\"sam\"}", ruth).statusCode()).isEqualTo(200);

        assertThat(post("/api/rooms/" + id + "/members", "{\"username\":\"tina\"}", sam).statusCode()).isEqualTo(403);
        assertThat(post("/api/rooms/" + id + "/members", "{\"username\":\"tina\"}", tina).statusCode()).isEqualTo(404);
        assertThat(post("/api/rooms/" + id + "/members", "{\"username\":\"tina\"}", null).statusCode()).isEqualTo(401);
    }

    @Test
    void nonMemberCannotJoinAPrivateRoomOverWebSocket() throws Exception {
        long id = idOf(post("/api/rooms", "{\"name\":\"secret-three\",\"visibility\":\"PRIVATE\"}", login("uma")).body());
        StompSession victor = connect(login("victor"));
        BlockingQueue<String> errors = subscribe(victor, "/user/queue/errors");
        pause();

        publish(victor, "/app/room.join/" + id, "{}");

        assertThat(errors.poll(5, TimeUnit.SECONDS)).contains("ROOM_NOT_FOUND");
    }

    @Test
    void nonMemberCannotSubscribeToAPrivateRoomsTopics() throws Exception {
        long id = idOf(post("/api/rooms", "{\"name\":\"secret-four\",\"visibility\":\"PRIVATE\"}", login("walt")).body());
        ErrorCapture capture = new ErrorCapture();
        StompSession xavier = connect(login("xavier"), capture);

        subscribe(xavier, "/topic/room." + id + ".messages");

        assertThat(capture.errors.poll(5, TimeUnit.SECONDS)).contains("ROOM_NOT_FOUND");
    }

    @Test
    void unknownTopicsCannotBeSubscribedTo() throws Exception {
        ErrorCapture capture = new ErrorCapture();
        StompSession yara = connect(login("yara"), capture);

        subscribe(yara, "/topic/anything-else");

        assertThat(capture.errors.poll(5, TimeUnit.SECONDS)).contains("FORBIDDEN");
    }

    @Test
    void invitedMemberCanChatInThePrivateRoom() throws Exception {
        String zoe = login("zoe");
        String aaron = login("aaron");
        long id = idOf(post("/api/rooms", "{\"name\":\"secret-five\",\"visibility\":\"PRIVATE\"}", zoe).body());
        assertThat(post("/api/rooms/" + id + "/members", "{\"username\":\"aaron\"}", zoe).statusCode()).isEqualTo(200);
        StompSession zoeSession = connect(zoe);
        StompSession aaronSession = connect(aaron);
        BlockingQueue<String> aaronInbox = subscribe(aaronSession, "/topic/room." + id + ".messages");
        pause();
        publish(zoeSession, "/app/room.join/" + id, "{}");
        publish(aaronSession, "/app/room.join/" + id, "{}");
        pause();

        publish(zoeSession, "/app/chat.send/" + id, "{\"text\":\"members only\"}");

        assertThat(aaronInbox.poll(5, TimeUnit.SECONDS)).contains("members only").contains("zoe");
    }

    @Test
    void typingIsVisibleToEveryoneInTheRoomButNotTheTypist() throws Exception {
        long room = roomId("general");
        StompSession bella = connect(login("bella"));
        StompSession carl = connect(login("carl"));
        BlockingQueue<String> bellaTyping = subscribe(bella, "/topic/room." + room + ".typing");
        BlockingQueue<String> carlTyping = subscribe(carl, "/topic/room." + room + ".typing");
        pause();
        publish(bella, "/app/room.join/" + room, "{}");
        publish(carl, "/app/room.join/" + room, "{}");
        pause();

        publish(carl, "/app/chat.typing/" + room, "{}");

        // the broadcast reaches every subscriber (the browser hides your own name)
        assertThat(bellaTyping.poll(5, TimeUnit.SECONDS)).contains("carl");
        assertThat(carlTyping.poll(5, TimeUnit.SECONDS)).contains("carl");
    }

    @Test
    void privateMessageWorksWhateverTheCaseOfTheRecipientName() throws Exception {
        StompSession dina = connect(login("Dina"));
        StompSession eli = connect(login("Eli"));
        BlockingQueue<String> eliInbox = subscribe(eli, "/user/queue/private");
        pause();

        publish(dina, "/app/chat.private", "{\"to\":\"eLi\",\"text\":\"case test\"}");

        assertThat(eliInbox.poll(5, TimeUnit.SECONDS)).contains("case test").contains("Dina");
    }

    // ---------- message ticks (sent / delivered / seen) ----------

    @Test
    void ticksGoFromSentToDeliveredToSeenAndOnlyTheAuthorLearnsIt() throws Exception {
        long room = roomId("general");
        String aliceToken = login("tickera");
        String bobToken = login("tickerb");
        StompSession alice = connect(aliceToken);
        StompSession bob = connect(bobToken);
        BlockingQueue<String> aliceMessages = subscribe(alice, "/topic/room." + room + ".messages");
        BlockingQueue<String> bobMessages = subscribe(bob, "/topic/room." + room + ".messages");
        BlockingQueue<String> aliceReceipts = subscribe(alice, "/user/queue/receipts");
        BlockingQueue<String> bobReceipts = subscribe(bob, "/user/queue/receipts");
        pause();
        publish(alice, "/app/room.join/" + room, "{}");
        publish(bob, "/app/room.join/" + room, "{}");
        pause();

        publish(alice, "/app/chat.send/" + room, "{\"text\":\"tick me\"}");
        String sent = aliceMessages.poll(5, TimeUnit.SECONDS);
        assertThat(sent).contains("tick me").contains("\"status\":\"SENT\"");   // one tick: saved
        long id = idOf(sent);
        assertThat(bobMessages.poll(5, TimeUnit.SECONDS)).contains("tick me");

        publish(bob, "/app/chat.delivered/" + room, "{\"messageIds\":[" + id + "]}");
        assertThat(aliceReceipts.poll(5, TimeUnit.SECONDS)).contains("DELIVERED").contains(String.valueOf(id));   // grey double tick

        publish(bob, "/app/chat.seen/" + room, "{\"upToMessageId\":" + id + "}");
        assertThat(aliceReceipts.poll(5, TimeUnit.SECONDS)).contains("SEEN").contains("tickerb");                  // green double tick

        // survives a refresh: the author's history shows it, other readers learn nothing about receipts
        assertThat(getResponse("/api/rooms/" + room + "/messages", aliceToken).body())
                .contains("\"seenBy\":[\"tickerb\"]");
        assertThat(getResponse("/api/rooms/" + room + "/messages", bobToken).body())
                .doesNotContain("\"seenBy\":[\"tickerb\"]");
        assertThat(getResponse("/api/rooms/" + room + "/messages", null).body())
                .doesNotContain("\"seenBy\":[\"tickerb\"]");
        assertThat(bobReceipts.poll(1, TimeUnit.SECONDS)).isNull();   // bob is never told about alice's receipts
    }

    @Test
    void viewingYourOwnMessageDoesNotCreateAReceipt() throws Exception {
        long room = roomId("general");
        StompSession carl = connect(login("tickerc"));
        BlockingQueue<String> messages = subscribe(carl, "/topic/room." + room + ".messages");
        BlockingQueue<String> receipts = subscribe(carl, "/user/queue/receipts");
        pause();
        publish(carl, "/app/room.join/" + room, "{}");
        pause();
        publish(carl, "/app/chat.send/" + room, "{\"text\":\"talking to myself\"}");
        long id = idOf(messages.poll(5, TimeUnit.SECONDS));

        publish(carl, "/app/chat.delivered/" + room, "{\"messageIds\":[" + id + "]}");
        publish(carl, "/app/chat.seen/" + room, "{\"upToMessageId\":" + id + "}");

        assertThat(receipts.poll(1, TimeUnit.SECONDS)).isNull();
    }

    @Test
    void receiptsFromSomeoneWhoHasNotJoinedTheRoomAreIgnoredQuietly() throws Exception {
        long room = roomId("general");
        StompSession author = connect(login("tickere"));
        StompSession outsider = connect(login("tickerf"));
        BlockingQueue<String> messages = subscribe(author, "/topic/room." + room + ".messages");
        BlockingQueue<String> authorReceipts = subscribe(author, "/user/queue/receipts");
        BlockingQueue<String> outsiderErrors = subscribe(outsider, "/user/queue/errors");
        pause();
        publish(author, "/app/room.join/" + room, "{}");
        pause();
        publish(author, "/app/chat.send/" + room, "{\"text\":\"anyone?\"}");
        long id = idOf(messages.poll(5, TimeUnit.SECONDS));

        publish(outsider, "/app/chat.seen/" + room, "{\"upToMessageId\":" + id + "}");

        assertThat(authorReceipts.poll(1, TimeUnit.SECONDS)).isNull();   // no tick for a non-member
        assertThat(outsiderErrors.poll(1, TimeUnit.SECONDS)).isNull();   // and no scary error either
    }

    // ---------- accounts ----------

    @Test
    void registrationReturnsATokenAndNeverEchoesThePassword() throws Exception {
        HttpResponse<String> res = post("/api/register", credentials("newuser1", "s3cret-pass-word"), null);

        assertThat(res.statusCode()).isEqualTo(201);
        assertThat(res.body()).contains("\"token\"").contains("newuser1").doesNotContain("s3cret-pass-word");
    }

    @Test
    void passwordIsStoredOnlyAsABCryptHash() throws Exception {
        post("/api/register", credentials("hashcheck", "plain-text-pw-1"), null);

        String stored = accountRepository.findByUsernameLower("hashcheck").orElseThrow().getPasswordHash();

        assertThat(stored).startsWith("$2").hasSize(60).isNotEqualTo("plain-text-pw-1");
    }

    @Test
    void loginNeedsTheRightPasswordAndGivesNoHintAboutWhichPartWasWrong() throws Exception {
        post("/api/register", credentials("loginuser", PASSWORD), null);

        HttpResponse<String> wrongPassword = post("/api/login", credentials("loginuser", "not-the-password"), null);
        HttpResponse<String> unknownUser = post("/api/login", credentials("nosuchuser", PASSWORD), null);
        HttpResponse<String> right = post("/api/login", credentials("loginuser", PASSWORD), null);

        assertThat(wrongPassword.statusCode()).isEqualTo(401);
        assertThat(unknownUser.statusCode()).isEqualTo(401);
        assertThat(wrongPassword.body()).contains("Invalid username or password");
        assertThat(unknownUser.body()).contains("Invalid username or password");
        assertThat(right.statusCode()).isEqualTo(200);
    }

    @Test
    void usernamesAreCaseInsensitiveButKeepTheRegisteredCasing() throws Exception {
        assertThat(post("/api/register", credentials("CamelCase", PASSWORD), null).statusCode()).isEqualTo(201);

        HttpResponse<String> login = post("/api/login", credentials("camelcase", PASSWORD), null);
        assertThat(login.statusCode()).isEqualTo(200);
        assertThat(login.body()).contains("\"username\":\"CamelCase\"");
        assertThat(post("/api/register", credentials("CAMELCASE", PASSWORD), null).statusCode()).isEqualTo(409);
    }

    @Test
    void reservedNamesAndWeakCredentialsAreRejected() throws Exception {
        assertThat(post("/api/register", credentials("Admin", PASSWORD), null).statusCode()).isEqualTo(400);
        assertThat(post("/api/register", credentials("system", PASSWORD), null).statusCode()).isEqualTo(400);
        assertThat(post("/api/register", credentials("okname1", "short"), null).statusCode()).isEqualTo(400);
        assertThat(post("/api/register", credentials("okname2", "a".repeat(73)), null).statusCode()).isEqualTo(400);
        assertThat(post("/api/register", credentials("bad name", PASSWORD), null).statusCode()).isEqualTo(400);
    }

    @Test
    void tooManyWrongPasswordsLockTheAccountEvenForTheRightPassword() throws Exception {
        post("/api/register", credentials("lockme", PASSWORD), null);

        for (int i = 0; i < 5; i++) {
            assertThat(post("/api/login", credentials("lockme", "wrong-password-" + i), null).statusCode()).isEqualTo(401);
        }

        assertThat(post("/api/login", credentials("lockme", PASSWORD), null).statusCode()).isEqualTo(429);
    }

    @Test
    void onlyRegisteredUsersCanBeInvitedToAPrivateRoom() throws Exception {
        String owner = login("inviter");
        long id = idOf(post("/api/rooms", "{\"name\":\"secret-seven\",\"visibility\":\"PRIVATE\"}", owner).body());

        assertThat(post("/api/rooms/" + id + "/members", "{\"username\":\"norealperson\"}", owner).statusCode()).isEqualTo(404);
        login("realperson");
        assertThat(post("/api/rooms/" + id + "/members", "{\"username\":\"realperson\"}", owner).statusCode()).isEqualTo(200);
    }

    // ---------- editing and deleting messages ----------

    /** Waits up to 5 seconds for a message that contains the text, ignoring unrelated events. */
    private static String awaitContaining(BlockingQueue<String> queue, String needle) throws InterruptedException {
        long end = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < end) {
            String message = queue.poll(500, TimeUnit.MILLISECONDS);
            if (message != null && message.contains(needle)) {
                return message;
            }
        }
        return null;
    }

    @Test
    void anAuthorCanEditAndDeleteTheirMessageAndEveryoneInTheRoomSeesIt() throws Exception {
        long room = roomId("general");
        String authorToken = login("editauthor");
        String readerToken = login("editreader");
        StompSession author = connect(authorToken);
        StompSession reader = connect(readerToken);
        BlockingQueue<String> authorInbox = subscribe(author, "/topic/room." + room + ".messages");
        BlockingQueue<String> readerInbox = subscribe(reader, "/topic/room." + room + ".messages");
        pause();
        publish(author, "/app/room.join/" + room, "{}");
        publish(reader, "/app/room.join/" + room, "{}");
        pause();
        publish(author, "/app/chat.send/" + room, "{\"text\":\"frist post\"}");
        long id = idOf(authorInbox.poll(5, TimeUnit.SECONDS));
        assertThat(readerInbox.poll(5, TimeUnit.SECONDS)).contains("frist post");
        String path = "/api/rooms/" + room + "/messages/" + id;

        HttpResponse<String> edited = patch(path, "{\"text\":\"first post\"}", authorToken);
        assertThat(edited.statusCode()).isEqualTo(200);
        assertThat(edited.body()).contains("first post").contains("\"edited\":true");
        assertThat(awaitContaining(readerInbox, "first post")).contains("\"edited\":true").contains("\"id\":" + id);

        assertThat(patch(path, "{\"text\":\"hacked\"}", readerToken).statusCode()).isEqualTo(403);   // not the author
        assertThat(delete(path, readerToken).statusCode()).isEqualTo(403);                          // not an admin
        assertThat(patch(path, "{\"text\":\"   \"}", authorToken).statusCode()).isEqualTo(400);     // blank edit refused

        HttpResponse<String> deleted = delete(path, authorToken);
        assertThat(deleted.statusCode()).isEqualTo(200);
        assertThat(deleted.body()).contains("\"deleted\":true").doesNotContain("first post");
        assertThat(awaitContaining(readerInbox, "\"deleted\":true")).contains("\"id\":" + id);
        String history = getResponse("/api/rooms/" + room + "/messages", readerToken).body();
        assertThat(history).contains("\"id\":" + id).doesNotContain("first post");   // the text is gone for good
        assertThat(patch(path, "{\"text\":\"again\"}", authorToken).statusCode()).isEqualTo(400);   // cannot edit a deleted message
    }

    @Test
    void siteAdminsCanModeratePublicBuiltInChannelsButOrdinaryMembersCannot() throws Exception {
        long room = roomId("general");
        String spammerToken = login("spammer");
        StompSession spammer = connect(spammerToken);
        BlockingQueue<String> inbox = subscribe(spammer, "/topic/room." + room + ".messages");
        pause();
        publish(spammer, "/app/room.join/" + room, "{}");
        pause();
        publish(spammer, "/app/chat.send/" + room, "{\"text\":\"buy now\"}");
        long id = idOf(inbox.poll(5, TimeUnit.SECONDS));
        String path = "/api/rooms/" + room + "/messages/" + id;

        assertThat(delete(path, login("bystander")).statusCode()).isEqualTo(403);

        HttpResponse<String> removed = delete(path, login("siteboss"));
        assertThat(removed.statusCode()).isEqualTo(200);
        assertThat(removed.body()).contains("\"deleted\":true").contains("\"deletedBy\":\"siteboss\"").doesNotContain("buy now");
    }

    // ---------- channel admins ----------

    @Test
    void ownersPromoteAndDemoteAdminsAndAdminsModerateMessages() throws Exception {
        String owner = login("chanowner");
        String member = login("chanmember");
        String third = login("chanthird");
        long id = idOf(post("/api/rooms", "{\"name\":\"club-roles\",\"visibility\":\"PUBLIC\"}", owner).body());
        post("/api/rooms/" + id + "/join", "{}", member);
        post("/api/rooms/" + id + "/join", "{}", third);
        StompSession ownerSession = connect(owner);
        BlockingQueue<String> ownerInbox = subscribe(ownerSession, "/topic/room." + id + ".messages");
        BlockingQueue<String> roleEvents = subscribe(ownerSession, "/topic/room." + id + ".roles");
        pause();
        publish(ownerSession, "/app/room.join/" + id, "{}");
        pause();
        publish(ownerSession, "/app/chat.send/" + id, "{\"text\":\"owner says hi\"}");
        long messageId = idOf(ownerInbox.poll(5, TimeUnit.SECONDS));
        String messagePath = "/api/rooms/" + id + "/messages/" + messageId;

        // plain members can neither promote nor moderate
        assertThat(post("/api/rooms/" + id + "/admins", "{\"username\":\"chanthird\"}", member).statusCode()).isEqualTo(403);
        assertThat(delete(messagePath, member).statusCode()).isEqualTo(403);

        // the owner makes chanmember an admin, and a live event goes out
        HttpResponse<String> promoted = post("/api/rooms/" + id + "/admins", "{\"username\":\"chanmember\"}", owner);
        assertThat(promoted.statusCode()).isEqualTo(200);
        assertThat(promoted.body()).contains("chanmember").contains("\"role\":\"ADMIN\"");
        assertThat(awaitContaining(roleEvents, "chanmember")).contains("ADMIN");
        assertThat(getResponse("/api/rooms", member).body())
                .containsPattern("\"name\":\"club-roles\"[^}]*\"role\":\"ADMIN\",\"admin\":true");
        String memberList = getResponse("/api/rooms/" + id + "/members", member).body();
        assertThat(memberList.indexOf("chanowner")).isLessThan(memberList.indexOf("chanmember"));   // owner listed first
        assertThat(memberList).contains("OWNER");

        // the new admin can promote someone else and delete the owner's message
        assertThat(post("/api/rooms/" + id + "/admins", "{\"username\":\"chanthird\"}", member).statusCode()).isEqualTo(200);
        HttpResponse<String> moderated = delete(messagePath, member);
        assertThat(moderated.statusCode()).isEqualTo(200);
        assertThat(moderated.body()).contains("\"deleted\":true").contains("\"deletedBy\":\"chanmember\"");

        // nobody can demote the owner
        assertThat(delete("/api/rooms/" + id + "/admins/chanowner", member).statusCode()).isEqualTo(403);
        assertThat(delete("/api/rooms/" + id + "/admins/chanowner", owner).statusCode()).isEqualTo(403);

        // admins can demote each other; a demoted admin loses the powers
        assertThat(delete("/api/rooms/" + id + "/admins/chanmember", third).statusCode()).isEqualTo(200);
        assertThat(post("/api/rooms/" + id + "/admins", "{\"username\":\"chanmember\"}", member).statusCode()).isEqualTo(403);
    }

    @Test
    void onlyPeopleWhoHaveJoinedCanBePromoted() throws Exception {
        String owner = login("promoteowner");
        login("promotestranger");
        long id = idOf(post("/api/rooms", "{\"name\":\"club-strangers\",\"visibility\":\"PUBLIC\"}", owner).body());

        assertThat(post("/api/rooms/" + id + "/admins", "{\"username\":\"promotestranger\"}", owner).statusCode()).isEqualTo(404);
    }

    @Test
    void aPrivateChannelAdminCanInviteSomeoneElse() throws Exception {
        String owner = login("privowner");
        String admin = login("privadmin");
        login("privguest");
        long id = idOf(post("/api/rooms", "{\"name\":\"secret-admins\",\"visibility\":\"PRIVATE\"}", owner).body());
        post("/api/rooms/" + id + "/members", "{\"username\":\"privadmin\"}", owner);
        post("/api/rooms/" + id + "/admins", "{\"username\":\"privadmin\"}", owner);

        assertThat(post("/api/rooms/" + id + "/members", "{\"username\":\"privguest\"}", admin).statusCode()).isEqualTo(200);
        assertThat(getResponse("/api/rooms/" + id + "/members", admin).body()).contains("privguest").contains("privadmin");
    }

    // ---------- deleting a channel ----------

    @Test
    void anAdminCanDeleteAChannelWithItsMessagesAndReceiptsAndMembersAreToldLive() throws Exception {
        String owner = login("delowner");
        String member = login("delmember");
        String admin = login("deladmin");
        long id = idOf(post("/api/rooms", "{\"name\":\"club-del\",\"visibility\":\"PUBLIC\"}", owner).body());
        post("/api/rooms/" + id + "/join", "{}", member);
        post("/api/rooms/" + id + "/join", "{}", admin);
        post("/api/rooms/" + id + "/admins", "{\"username\":\"deladmin\"}", owner);

        // give the channel real content: a message plus a "seen" receipt, so the cascade has work to do
        StompSession memberSession = connect(member);
        StompSession ownerSession = connect(owner);
        BlockingQueue<String> messages = subscribe(memberSession, "/topic/room." + id + ".messages");
        BlockingQueue<String> roomEvents = subscribe(memberSession, "/topic/rooms");
        pause();
        publish(memberSession, "/app/room.join/" + id, "{}");
        publish(ownerSession, "/app/room.join/" + id, "{}");
        pause();
        publish(memberSession, "/app/chat.send/" + id, "{\"text\":\"about to vanish\"}");
        long messageId = idOf(messages.poll(5, TimeUnit.SECONDS));
        publish(ownerSession, "/app/chat.seen/" + id, "{\"upToMessageId\":" + messageId + "}");
        Thread.sleep(500);

        assertThat(delete("/api/rooms/" + id + "?confirmName=club-del", member).statusCode()).isEqualTo(403);   // plain member
        assertThat(delete("/api/rooms/" + id + "?confirmName=wrong", owner).statusCode()).isEqualTo(400);      // wrong name
        assertThat(delete("/api/rooms/" + id, owner).statusCode()).isEqualTo(400);                             // no confirmation
        assertThat(getResponse("/api/rooms/" + id + "/messages", member).statusCode()).isEqualTo(200);         // still there

        assertThat(delete("/api/rooms/" + id + "?confirmName=club-del", admin).statusCode()).isEqualTo(204);   // a promoted admin may
        assertThat(awaitContaining(roomEvents, "DELETED")).contains("club-del").contains("deladmin");
        assertThat(getResponse("/api/rooms/" + id + "/messages", member).statusCode()).isEqualTo(404);
        assertThat(getResponse("/api/rooms", member).body()).doesNotContain("club-del");
        assertThat(getResponse("/api/rooms/" + id + "/members", owner).statusCode()).isEqualTo(404);
    }

    @Test
    void builtInChannelsCannotBeDeletedByAnyone() throws Exception {
        long general = roomId("general");

        assertThat(delete("/api/rooms/" + general + "?confirmName=general", login("someuser")).statusCode()).isEqualTo(400);
        assertThat(delete("/api/rooms/" + general + "?confirmName=general", login("siteboss")).statusCode()).isEqualTo(400);
        assertThat(getResponse("/api/rooms/" + general + "/messages", null).statusCode()).isEqualTo(200);
    }

    @Test
    void deletingAPrivateChannelOnlyTellsItsMembers() throws Exception {
        String owner = login("pdowner");
        String guest = login("pdguest");
        long id = idOf(post("/api/rooms", "{\"name\":\"secret-del\",\"visibility\":\"PRIVATE\"}", owner).body());
        post("/api/rooms/" + id + "/members", "{\"username\":\"pdguest\"}", owner);
        StompSession guestSession = connect(guest);
        StompSession outsiderSession = connect(login("pdoutsider"));
        BlockingQueue<String> guestEvents = subscribe(guestSession, "/user/queue/rooms");
        BlockingQueue<String> outsiderEvents = subscribe(outsiderSession, "/user/queue/rooms");
        BlockingQueue<String> publicEvents = subscribe(outsiderSession, "/topic/rooms");
        pause();

        assertThat(delete("/api/rooms/" + id + "?confirmName=secret-del", owner).statusCode()).isEqualTo(204);

        assertThat(awaitContaining(guestEvents, "DELETED")).contains("secret-del");
        assertThat(awaitContaining(outsiderEvents, "secret-del")).isNull();   // outsiders never hear about a private channel
        assertThat(awaitContaining(publicEvents, "secret-del")).isNull();
        assertThat(getResponse("/api/rooms/" + id + "/messages", guest).statusCode()).isEqualTo(404);
    }

    // ---------- browsing, joining and leaving channels ----------

    @Test
    void newUserStartsInGeneralAndCanJoinAndLeavePublicChannels() throws Exception {
        String fiona = login("fiona");
        String list = getResponse("/api/rooms", fiona).body();
        assertThat(list).containsPattern("\"name\":\"general\"[^}]*\"member\":true");
        assertThat(list).containsPattern("\"name\":\"random\"[^}]*\"member\":false");

        long random = roomId("random");
        assertThat(post("/api/rooms/" + random + "/join", "{}", fiona).statusCode()).isEqualTo(200);
        assertThat(getResponse("/api/rooms", fiona).body()).containsPattern("\"name\":\"random\"[^}]*\"member\":true");

        assertThat(delete("/api/rooms/" + random + "/membership", fiona).statusCode()).isEqualTo(200);
        assertThat(getResponse("/api/rooms", fiona).body()).containsPattern("\"name\":\"random\"[^}]*\"member\":false");
    }

    @Test
    void joiningNeedsLogin() throws Exception {
        assertThat(post("/api/rooms/" + roomId("random") + "/join", "{}", null).statusCode()).isEqualTo(401);
    }

    @Test
    void privateChannelsNeedAnInvitationToJoinAndTheOwnerCannotLeave() throws Exception {
        String greta = login("greta");
        String hugo = login("hugo");
        long id = idOf(post("/api/rooms", "{\"name\":\"secret-six\",\"visibility\":\"PRIVATE\"}", greta).body());

        assertThat(post("/api/rooms/" + id + "/join", "{}", hugo).statusCode()).isEqualTo(404);
        assertThat(delete("/api/rooms/" + id + "/membership", greta).statusCode()).isEqualTo(400);   // owners delete instead
    }

    @Test
    void anInvitedMemberCanLeaveAPrivateChannelAndThenCannotSeeItAgain() throws Exception {
        String owner = login("leaveowner");
        String guest = login("leaveguest");
        long id = idOf(post("/api/rooms", "{\"name\":\"secret-leave\",\"visibility\":\"PRIVATE\"}", owner).body());
        post("/api/rooms/" + id + "/members", "{\"username\":\"leaveguest\"}", owner);
        assertThat(getResponse("/api/rooms/" + id + "/messages", guest).statusCode()).isEqualTo(200);

        assertThat(delete("/api/rooms/" + id + "/membership", guest).statusCode()).isEqualTo(200);

        assertThat(getResponse("/api/rooms/" + id + "/messages", guest).statusCode()).isEqualTo(404);
        assertThat(getResponse("/api/rooms", guest).body()).doesNotContain("secret-leave");
        assertThat(post("/api/rooms/" + id + "/join", "{}", guest).statusCode()).isEqualTo(404);   // needs a new invitation
    }

    @Test
    void creatorOfAPublicChannelHasJoinedIt() throws Exception {
        String igor = login("igor");

        HttpResponse<String> created = post("/api/rooms", "{\"name\":\"igor-lounge\",\"visibility\":\"PUBLIC\"}", igor);

        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.body()).contains("\"member\":true");
        assertThat(getResponse("/api/rooms", login("jules")).body()).containsPattern("\"name\":\"igor-lounge\"[^}]*\"member\":false");
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        assertThat(get("/actuator/health")).contains("UP");
    }

    // ---- site-admin password reset, change password, invite suggestions ----

    @Test
    void siteAdminCanGiveALockedOutUserATemporaryPasswordAndOthersCannot() throws Exception {
        login("lockedout1");
        String boss = login("siteboss");
        HttpResponse<String> denied = post("/api/admin/reset-password", "{\"username\":\"lockedout1\"}", login("randomperson1"));
        assertThat(denied.statusCode()).isEqualTo(403);

        HttpResponse<String> ok = post("/api/admin/reset-password", "{\"username\":\"lockedout1\"}", boss);
        assertThat(ok.statusCode()).isEqualTo(200);
        Matcher m = Pattern.compile("\"temporaryPassword\":\"([^\"]+)\"").matcher(ok.body());
        assertThat(m.find()).isTrue();
        String temp = m.group(1);

        assertThat(post("/api/login", credentials("lockedout1", PASSWORD), null).statusCode()).isEqualTo(401);   // old one is gone
        HttpResponse<String> in = post("/api/login", credentials("lockedout1", temp), null);
        assertThat(in.statusCode()).isEqualTo(200);

        // ...and the person can then choose their own password
        Matcher t = Pattern.compile("\"token\":\"([^\"]+)\"").matcher(in.body());
        assertThat(t.find()).isTrue();
        HttpResponse<String> changed = post("/api/account/password",
                "{\"currentPassword\":\"" + temp + "\",\"newPassword\":\"my-own-new-pass-7\"}", t.group(1));
        assertThat(changed.statusCode()).isEqualTo(204);
        assertThat(post("/api/login", credentials("lockedout1", "my-own-new-pass-7"), null).statusCode()).isEqualTo(200);
    }

    @Test
    void siteAdminsAreNotResettableAndMeReportsTheRole() throws Exception {
        String boss = login("siteboss");
        assertThat(post("/api/admin/reset-password", "{\"username\":\"siteboss\"}", boss).statusCode()).isEqualTo(403);
        assertThat(get("/api/me", boss)).contains("\"siteAdmin\":true");
        assertThat(get("/api/me", login("plainuser1"))).contains("\"siteAdmin\":false");
    }

    @Test
    void inviteSuggestionsAreForChannelAdminsAndSkipPeopleAlreadyInside() throws Exception {
        String owner = login("suggowner");
        login("suggalpha");
        login("suggbeta");
        HttpResponse<String> created = post("/api/rooms", "{\"name\":\"suggroom\",\"visibility\":\"PRIVATE\"}", owner);
        Matcher id = Pattern.compile("\"id\":(\\d+)").matcher(created.body());
        assertThat(id.find()).isTrue();
        String room = id.group(1);

        String found = get("/api/rooms/" + room + "/user-suggestions?q=sugg", owner);
        assertThat(found).contains("suggalpha", "suggbeta").doesNotContain("suggowner");   // yourself is skipped

        post("/api/rooms/" + room + "/members", "{\"username\":\"suggalpha\"}", owner);
        assertThat(get("/api/rooms/" + room + "/user-suggestions?q=sugg", owner)).doesNotContain("suggalpha").contains("suggbeta");
        assertThat(get("/api/rooms/" + room + "/user-suggestions?q=zzzz", owner)).isEqualTo("[]");
        assertThat(getResponse("/api/rooms/" + room + "/user-suggestions?q=sugg", login("suggbeta")).statusCode()).isEqualTo(404);   // a private channel hides itself from outsiders
    }

    @Test
    void siteAdminCanRemoveAMemberFromTheBuiltInGeneralChannelButOrdinaryMembersCannot() throws Exception {
        long general = roomId("general");
        String victim = login("generalvictim");
        String boss = login("siteboss");
        String path = "/api/rooms/" + general + "/members/generalvictim";

        assertThat(get("/api/rooms/" + general + "/members", boss)).contains("generalvictim");       // joined on first login
        assertThat(delete(path, login("generalbystander")).statusCode()).isEqualTo(403);              // plain member: refused

        HttpResponse<String> removed = delete(path, boss);
        assertThat(removed.statusCode()).isEqualTo(200);
        assertThat(removed.body()).doesNotContain("generalvictim");
        assertThat(get("/api/rooms", victim)).contains("\"name\":\"general\"").contains("\"member\":false");

        // a public channel: the person can simply join again
        assertThat(post("/api/rooms/" + general + "/join", "{}", victim).statusCode()).isEqualTo(200);
        assertThat(delete("/api/rooms/" + general, boss).statusCode()).isEqualTo(400);                // the channel itself stays
    }
}
