# Telegram: get every AI answer on your phone

When it's switched on, the server posts each AI answer to a Telegram channel or chat. This covers answers from the
screenshot hotkey, voice, and the extension's text/canvas requests. The UI still gets the same answer over the
websocket as before.

```
hotkey (CLI) -> server -> AI -> answer -+-> websocket -> UI   (unchanged)
                                        +-> Telegram bot -> your channel / chat
```

It's off until both `TELEGRAM_BOT_TOKEN` and `TELEGRAM_CHAT_ID` are set.

---

## Step 1 - Create the bot (2 min)

1. In Telegram, search for **@BotFather** (the one with the blue check mark) and open it, then press **Start**.
2. Send `/newbot`.
3. Enter a display **name**, e.g. `AiHelper`.
4. Enter a **username**. It must end in `bot`, e.g. `pbrchnk_aihelper_bot`.
5. BotFather replies with a **token** like `1234567890:AAH...`. This is your `TELEGRAM_BOT_TOKEN`.

Treat the token like a password: anyone who has it can post as your bot. Never commit it.
If it leaks, send `/revoke` to BotFather and pick the bot to get a new token.

## Step 2 - Choose where the answers go

### Option A - a channel (recommended)

1. Telegram → **New Channel** → give it a name → **Private** (or Public if you want a link) → create it.
2. Open the channel → its name at the top → **Administrators** (or **Edit → Administrators**) → **Add Admin**.
3. Search for your bot's username → select it → make sure **Post Messages** is on → **Save** / **Done**.

### Option B - a private chat with the bot

1. Open your bot (search its username) → press **Start**.

## Step 3 - Find the chat id

- **Public channel**: the id is just `@channelusername`, e.g. `@my_aihelper_answers`.
- **Private channel or private chat**:
  1. Post any message in the channel (Option A), or send any message to the bot (Option B).
  2. Open this in a browser, with your token in it:
     `https://api.telegram.org/bot<TOKEN>/getUpdates`
  3. Find the id in the JSON:
     - channel: `"channel_post":{ ... "chat":{"id":-1001234567890, ...` → use `-1001234567890`, including the minus sign
     - private chat: `"message":{ ... "chat":{"id":123456789, ...` → use `123456789`

  If `"result":[]` comes back empty, post one more message (in the channel, only after the bot is an admin there)
  and reload. Telegram only keeps these updates for 24 hours.

## Step 4 - Check the bot can post

```bash
curl -s -X POST "https://api.telegram.org/bot$TELEGRAM_BOT_TOKEN/sendMessage" -d chat_id="$TELEGRAM_CHAT_ID" -d text="hello from AiHelper"
```

You should get `"ok":true`, and the message should show up in the channel or chat.

## Step 5 - Give the server the two values

**Local run**

```bash
java -DTELEGRAM_BOT_TOKEN='1234567890:AAH...' -DTELEGRAM_CHAT_ID='-1001234567890' -jar build/libs/AiHelperServer-0.0.1-SNAPSHOT.jar
```

Exporting them as environment variables works too.

**Docker**: `docker run -e TELEGRAM_BOT_TOKEN=... -e TELEGRAM_CHAT_ID=... ...`

**AWS (GitHub Actions deploy)**: in `Barchenko1/AiHelperServer` → **Settings → Secrets and variables → Actions →
Secrets** → add `TELEGRAM_BOT_TOKEN` and `TELEGRAM_CHAT_ID` → **Actions → CI/CD Spring Boot → EC2 → Run workflow**.
The workflow writes both into the service's environment on EC2.

When the server starts, its log shows one of these lines:

- `Telegram: answers are forwarded to chat -100...` - it's on
- `Telegram: off (set TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID ...)` - one of the values is missing

## What gets posted

- The final answer of every request, from every logged-in user (they all go to the one chat).
  AI errors (`⚠️ ...`) are posted too.
- Status messages like `Processing...` are **not** posted.
- Code blocks come through as monospace (tap a block to copy it). `inline code` and **bold** are kept.
- Answers longer than Telegram's 4096-character limit are split into several messages, in order.
- Sending happens in the background, so it never slows down the answer in the UI. If Telegram is down,
  the UI still gets the answer; the problem is only written to the log.

## Troubleshooting

Look for `Telegram API error` in the server log (`journalctl -u AiHelperServer -n 200 --no-pager` on EC2).

| Error | Fix |
|---|---|
| `401 Unauthorized` | Wrong token. Copy it again from BotFather. |
| `400 Bad Request: chat not found` | Wrong chat id: check the minus sign and the `-100` prefix. Or the bot was never added to the channel. |
| `403 Forbidden: bot is not a member of the channel chat` | Add the bot to the channel as an admin with **Post Messages**. |
| `403 Forbidden: bot was blocked by the user` | Open the bot in the private chat and press **Start** (or Restart). |
