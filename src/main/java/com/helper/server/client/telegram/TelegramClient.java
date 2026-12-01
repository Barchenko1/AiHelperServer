package com.helper.server.client.telegram;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class TelegramClient implements ITelegramClient {

    private static final Logger LOGGER = LoggerFactory.getLogger(TelegramClient.class);

    /** Telegram allows 4096 characters per message; the rest is room for a re-opened code fence. */
    private static final int MAX_PART_LENGTH = 4000;
    private static final String FENCE = "```";
    /** Fenced code block | inline code | **bold**, matched in one pass so code content is left untouched. */
    private static final Pattern MARKDOWN = Pattern.compile(
            "```([\\w+#-]*)\\n?(.*?)```|`([^`\\n]+)`|\\*\\*([^*\\n]+)\\*\\*", Pattern.DOTALL);
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final String botToken;
    private final String chatId;
    private final String apiUrl;
    private final Executor executor;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    @Autowired
    public TelegramClient(@Value("${TELEGRAM_BOT_TOKEN:}") String botToken,
                          @Value("${TELEGRAM_CHAT_ID:}") String chatId,
                          @Value("${telegram.api.url}") String apiUrl) {
        this(botToken, chatId, apiUrl, Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "telegram-sender");
            thread.setDaemon(true);
            return thread;
        }));
    }

    TelegramClient(String botToken, String chatId, String apiUrl, Executor executor) {
        this.botToken = botToken == null ? "" : botToken.trim();
        this.chatId = chatId == null ? "" : chatId.trim();
        this.apiUrl = apiUrl;
        this.executor = executor;
        if (isEnabled()) {
            LOGGER.info("Telegram: answers are forwarded to chat {}", this.chatId);
        } else {
            LOGGER.info("Telegram: off (set TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID to forward answers)");
        }
    }

    public boolean isEnabled() {
        return !botToken.isEmpty() && !chatId.isEmpty();
    }

    @Override
    public void sendAnswer(String answer) {
        if (!isEnabled() || answer == null || answer.isBlank()) return;
        executor.execute(() -> {
            try {
                for (String part : split(toPlainText(answer))) {
                    deliver(part);
                }
            } catch (RuntimeException e) {
                LOGGER.warn("Telegram send failed: {}", e.getMessage());
            }
        });
    }

    private void deliver(String part) {
        try {
            int code = post(toHtml(part), "HTML");
            if (code == 400) {
                // Telegram rejected the markup - plain text always goes through
                post(part, null);
            }
        } catch (IOException e) {
            LOGGER.warn("Telegram send failed: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private int post(String text, String parseMode) throws IOException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("chat_id", chatId);
        body.addProperty("text", text);
        if (parseMode != null) {
            body.addProperty("parse_mode", parseMode);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(apiUrl + "/bot" + botToken + "/sendMessage"))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 300) {
            LOGGER.warn("Telegram API error {}: {}", response.statusCode(), response.body());
        }
        return response.statusCode();
    }

    /** Answers travel JSON-encoded ("\"text\""), like over the websocket; Telegram gets the decoded text. */
    private String toPlainText(String answer) {
        try {
            JsonElement parsed = JsonParser.parseString(answer);
            if (parsed.isJsonPrimitive() && parsed.getAsJsonPrimitive().isString()) {
                return parsed.getAsString();
            }
        } catch (RuntimeException ignored) {
            // not JSON - send as is
        }
        return answer;
    }

    /** Cuts at line breaks into Telegram-sized parts; a code block cut in two is closed and re-opened. */
    private List<String> split(String text) {
        List<String> parts = new ArrayList<>();
        String rest = text;
        while (rest.length() > MAX_PART_LENGTH) {
            int cut = rest.lastIndexOf('\n', MAX_PART_LENGTH);
            String part = rest.substring(0, cut > 0 ? cut : MAX_PART_LENGTH);
            rest = rest.substring(cut > 0 ? cut + 1 : MAX_PART_LENGTH);
            if (countFences(part) % 2 == 1) {
                part += "\n" + FENCE;
                rest = FENCE + "\n" + rest;
            }
            parts.add(part);
        }
        parts.add(rest);
        parts.removeIf(String::isBlank);
        return parts;
    }

    private int countFences(String text) {
        int count = 0;
        for (int i = text.indexOf(FENCE); i >= 0; i = text.indexOf(FENCE, i + FENCE.length())) {
            count++;
        }
        return count;
    }

    /** Escapes the text for Telegram's HTML mode and renders code blocks, inline code and bold. */
    private String toHtml(String text) {
        String escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return MARKDOWN.matcher(escaped).replaceAll(m -> Matcher.quoteReplacement(render(m)));
    }

    private static String render(MatchResult m) {
        if (m.group(2) != null) {
            String language = m.group(1).isEmpty() ? "" : " class=\"language-" + m.group(1) + "\"";
            return "<pre><code" + language + ">" + m.group(2).stripTrailing() + "</code></pre>";
        }
        if (m.group(3) != null) {
            return "<code>" + m.group(3) + "</code>";
        }
        return "<b>" + m.group(4) + "</b>";
    }
}
