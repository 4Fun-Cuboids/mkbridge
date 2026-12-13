# MkBridge

> **Vibe warning:** This plugin was vibe-coded. I have not reviewed the code and take no responsibility for any bugs, data loss, or issues caused by running it. Use at your own risk.

PaperMC 26.3 plugin connecting Minecraft with Discord. Displays and automatically updates a live server status embed (player count, server version, server uptime, in-game time and day, world age, online player list, and an online player head grid thumbnail) syncs chat both ways with `dChat` in a chosen Discord channel, and links Minecraft accounts to Discord accounts (optional role and nickname sync). With `MkMaint` installed, the embed also shows a planned forced or soft restart, its countdown and reason, and a restart state instead of offline.

## Discord Setup

1. Create an application and bot in the [Discord Developer Portal](https://discord.com/developers/applications), copy the bot token, and enable **Message Content Intent** under **Bot → Privileged Gateway Intents** (required for Discord → Minecraft chat).
2. Invite the bot to your Discord server with the `bot` and `applications.commands` scopes and permissions to **View Channels**, **Send Messages**, **Embed Links**, and **Attach Files** (for the player head grid thumbnail). For account linking also grant **Manage Roles** (the bot's role must be above the link role) and **Manage Nicknames**.
3. Put the bot token in `plugins/MkBridge/config.yml` under `discord.token` (optionally set `discord.guild-id` for instant slash command registration) and run `/mkbridge reload`.
4. In Discord, run `/mkbridge status setup` (and optionally `/mkbridge chat setup` when `dChat` is installed) in the target channel (or pass the `channel` option).

## Commands & Permissions

### Discord Slash Commands (`Manage Server` permission)

- `/mkbridge status setup [channel]` — set the status channel, post the embed, and save the binding.
- `/mkbridge status refresh` — immediately update the status embed.
- `/mkbridge status remove` — stop updating and delete the status embed.
- `/mkbridge chat setup [channel]` — set the Discord channel receiving formatted public `dChat` messages.
- `/mkbridge chat remove` — disable forwarding `dChat` messages to Discord.
- `/mkbridge link role <role>` — add a role given to linked accounts, or remove it if it is already one (also updates already linked members).
- `/mkbridge link nickname <enabled>` — toggle setting linked members' nickname to their Minecraft name.
- `/mkbridge unlink <user>` — unlink a user's Minecraft account (removes the link role and the synced nickname).

### Discord Slash Commands (everyone)

- `/link <code>` — link your Discord account using the code from `/mkbridge link`; grants the link role and Minecraft nickname.

### Minecraft Commands

- `/mkbridge` (`/mkbridge help`) — show plugin help (`mkbridge.help`, `true`).
- `/mkbridge link` — get a one-time code valid for 5 minutes to confirm with `/link` on Discord (`mkbridge.link`, `true`).
- `/mkbridge unlink` — unlink your Discord account (`mkbridge.link`).
- `/mkbridge status` — show Discord bot connection state, status/chat channel IDs, and `dChat` link state (`mkbridge.admin`, `op`).
- `/mkbridge refresh` — push an immediate status embed update (`mkbridge.admin`, `op`).
- `/mkbridge reload` — reload `config.yml`, `messages.yml`, and `data.yml` (`mkbridge.admin`, `op`).

## Configuration

- `plugins/MkBridge/config.yml` — bot token, optional `guild-id`, target `status.channel-id`, `chat.channel-id`, `chat.group-seconds` (send chat lines from the last N seconds as one message, default `5`, `0` = off), `status.world` (default Overworld), `server-name`, refresh interval (default `7s`, min `7s`), `status.head-cache-size` (LRU head cache, default `128`), max listed players, embed colors, bot presence toggle, `link.role-ids`, and `link.sync-nickname`.
- `plugins/MkBridge/messages.yml` — MiniMessage in-game messages and Discord embed/command texts (Polish by default).
- `plugins/MkBridge/data.yml` — persisted Discord message ID for the status embed and linked accounts.

## Build & Dev Server

Requires Java 25.

```bash
make build   # builds build/libs/MkBridge-1.1.0.jar
make server  # sets up and starts a local Paper 26.3 dev server
```

## License

[GNU AGPL v3.0 or later](LICENSE)
