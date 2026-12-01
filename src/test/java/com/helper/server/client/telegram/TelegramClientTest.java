package com.helper.server.client.telegram;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class TelegramClientTest {

    private static final Gson GSON = new Gson();

    private HttpServer server;
    private final List<String> seenPaths = new CopyOnWriteArrayList<>();
    private final List<JsonObject> seenBodies = new CopyOnWriteArrayList<>();
    private final CountDownLatch firstRequest = new CountDownLatch(1);
    private volatile int htmlStatus = 200;
    private String apiUrl;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            JsonObject body = JsonParser.parseString(
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            seenPaths.add(exchange.getRequestURI().getPath());
            seenBodies.add(body);
            int status = body.has("parse_mode") ? htmlStatus : 200;
            byte[] out = (status == 200 ? "{\"ok\":true}" : "{\"ok\":false,\"description\":\"can't parse entities\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
            firstRequest.countDown();
        });
        server.start();
        apiUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    /** Runs the send on the calling thread, so the request is done when sendAnswer returns. */
    private TelegramClient client(String token, String chatId) {
        return new TelegramClient(token, chatId, apiUrl, Runnable::run);
    }

    private static String answer(String text) {
        return GSON.toJson(text);
    }

    /** The "text" of every message Telegram received, in order. */
    private List<String> sentTexts() {
        return seenBodies.stream().map(b -> b.get("text").getAsString()).toList();
    }

    @Test
    void postsDecodedAnswerAsHtmlToTheConfiguredChat() {
        client("123:abc", "-1001").sendAnswer(answer("line1\n\"quoted\""));

        assertThat(seenPaths).containsExactly("/bot123:abc/sendMessage");
        JsonObject body = seenBodies.get(0);
        assertThat(body.get("chat_id").getAsString()).isEqualTo("-1001");
        assertThat(body.get("text").getAsString()).isEqualTo("line1\n\"quoted\"");
        assertThat(body.get("parse_mode").getAsString()).isEqualTo("HTML");
    }

    @Test
    void doesNothingWithoutTokenOrChatId() {
        TelegramClient noToken = new TelegramClient("", "-1001", apiUrl, r -> { throw new AssertionError("ran"); });
        TelegramClient noChat = new TelegramClient("123:abc", " ", apiUrl, r -> { throw new AssertionError("ran"); });
        TelegramClient nulls = new TelegramClient(null, null, apiUrl, r -> { throw new AssertionError("ran"); });

        noToken.sendAnswer(answer("x"));
        noChat.sendAnswer(answer("x"));
        nulls.sendAnswer(answer("x"));

        assertThat(noToken.isEnabled()).isFalse();
        assertThat(noChat.isEnabled()).isFalse();
        assertThat(nulls.isEnabled()).isFalse();
    }

    @Test
    void ignoresEmptyAnswers() {
        TelegramClient client = client("123:abc", "-1001");

        client.sendAnswer(null);
        client.sendAnswer("  ");
        client.sendAnswer(answer(""));

        assertThat(seenBodies).isEmpty();
    }

    @Test
    void fallsBackToPlainTextWhenTelegramRejectsTheHtml() {
        htmlStatus = 400;

        client("123:abc", "-1001").sendAnswer(answer("**bold"));

        assertThat(seenBodies).hasSize(2);
        assertThat(seenBodies.get(1).has("parse_mode")).isFalse();
        assertThat(seenBodies.get(1).get("text").getAsString()).isEqualTo("**bold");
    }

    @Test
    void otherApiErrorsAreOnlyLogged() {
        htmlStatus = 403;

        client("123:abc", "-1001").sendAnswer(answer("hi"));

        assertThat(seenBodies).hasSize(1);
    }

    @Test
    void unreachableApiDoesNotThrow() {
        server.stop(0);

        assertThatCode(() -> client("123:abc", "-1001").sendAnswer(answer("hi"))).doesNotThrowAnyException();
    }

    @Test
    void longAnswerIsSentInOrderedParts() {
        String text = ("a".repeat(99) + "\n").repeat(90);

        client("123:abc", "-1001").sendAnswer(answer(text));

        assertThat(sentTexts()).hasSize(3).allSatisfy(t -> assertThat(t.length()).isLessThanOrEqualTo(4096));
        assertThat(String.join("\n", sentTexts())).isEqualTo(text);
    }

    @Test
    void lineWithoutBreaksIsCutAtTheLimit() {
        String text = "y".repeat(4010);

        client("123:abc", "-1001").sendAnswer(answer(text));

        assertThat(sentTexts()).hasSize(2).allSatisfy(t -> assertThat(t.length()).isLessThanOrEqualTo(4096));
        assertThat(String.join("", sentTexts())).isEqualTo(text);
    }

    @Test
    void codeBlockCutInTwoIsClosedAndReopened() {
        String code = "x = 1;\n".repeat(700);

        client("123:abc", "-1001").sendAnswer(answer("intro\n```java\n" + code + "```\nend"));

        assertThat(sentTexts()).hasSize(2);
        assertThat(sentTexts().get(0)).startsWith("intro\n<pre><code class=\"language-java\">x = 1;").endsWith("x = 1;</code></pre>");
        assertThat(sentTexts().get(1)).startsWith("<pre><code>x = 1;").endsWith("x = 1;</code></pre>\nend");
    }

    @Test
    void springConstructorSendsInTheBackground() throws Exception {
        new TelegramClient("123:abc", "-1001", apiUrl).sendAnswer(answer("async"));

        assertThat(firstRequest.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(seenBodies.get(0).get("text").getAsString()).isEqualTo("async");
    }

    @Test
    void nonJsonAnswerIsSentAsIs() {
        TelegramClient client = client("123:abc", "-1001");

        client.sendAnswer("not json {");
        client.sendAnswer("42");
        client.sendAnswer(answer("⚠️ API error"));

        assertThat(sentTexts()).containsExactly("not json {", "42", "⚠️ API error");
    }

    @Test
    void htmlIsEscapedAndCodeBlocksBecomePre() {
        client("123:abc", "-1001").sendAnswer(answer("Use a<b && c>d:\n```java\nif (a < b) { s = \"`x`\"; }\n```\ndone"));

        assertThat(sentTexts()).containsExactly("Use a&lt;b &amp;&amp; c&gt;d:\n"
                + "<pre><code class=\"language-java\">if (a &lt; b) { s = \"`x`\"; }</code></pre>\ndone");
    }

    @Test
    void codeBlockWithoutLanguageInlineCodeAndBold() {
        TelegramClient client = client("123:abc", "-1001");

        client.sendAnswer(answer("```\nls $HOME\n```"));
        client.sendAnswer(answer("call `foo()` now"));
        client.sendAnswer(answer("**Answer:** 4"));
        client.sendAnswer(answer("```c++\nint x;\n```"));

        assertThat(sentTexts()).containsExactly(
                "<pre><code>ls $HOME</code></pre>",
                "call <code>foo()</code> now",
                "<b>Answer:</b> 4",
                "<pre><code class=\"language-c++\">int x;</code></pre>");
    }
}
