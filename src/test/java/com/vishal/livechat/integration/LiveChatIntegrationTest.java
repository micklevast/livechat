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
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LiveChatIntegrationTest {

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

    private String login(String username) throws Exception {
        HttpResponse<String> res = post("/api/login", "{\"username\":\"" + username + "\"}", null);
        assertThat(res.statusCode()).isEqualTo(200);
        Matcher m = Pattern.compile("\"token\":\"([^\"]+)\"").matcher(res.body());
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private long roomId(String name) throws Exception {
        Matcher m = Pattern.compile("\\{[^{}]*\"id\":(\\d+)[^{}]*\"name\":\"" + name + "\"[^{}]*}").matcher(get("/api/rooms"));
        assertThat(m.find()).as("room " + name).isTrue();
        return Long.parseLong(m.group(1));
    }

    private StompSession connect(String token) throws Exception {
        StompHeaders connectHeaders = new StompHeaders();
        if (token != null) {
            connectHeaders.add("Authorization", "Bearer " + token);
        }
        return stomp.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(),
                connectHeaders, new StompSessionHandlerAdapter() { }).get(5, TimeUnit.SECONDS);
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
    void secondConnectionWithTheSameUsernameIsRejected() throws Exception {
        String token = login("ivy");
        StompSession first = connect(token);
        assertThat(first.isConnected()).isTrue();

        assertThatThrownBy(() -> connect(token)).isNotNull();
        assertThat(post("/api/login", "{\"username\":\"ivy\"}", null).statusCode()).isEqualTo(409);
    }

    @Test
    void loginValidatesTheUsername() throws Exception {
        assertThat(post("/api/login", "{\"username\":\"a\"}", null).statusCode()).isEqualTo(400);
        assertThat(post("/api/login", "{\"username\":\"bad name!\"}", null).statusCode()).isEqualTo(400);
    }

    @Test
    void creatingARoomNeedsLoginAndRejectsDuplicates() throws Exception {
        assertThat(post("/api/rooms", "{\"name\":\"newroom\"}", null).statusCode()).isEqualTo(401);

        String token = login("jack");
        assertThat(post("/api/rooms", "{\"name\":\"newroom\"}", token).statusCode()).isEqualTo(201);
        assertThat(post("/api/rooms", "{\"name\":\"NEWROOM\"}", token).statusCode()).isEqualTo(409);
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        assertThat(get("/actuator/health")).contains("UP");
    }
}
