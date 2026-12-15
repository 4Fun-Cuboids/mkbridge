# MkBridge

> **Vibe warning:** This plugin was vibe-coded. I have not reviewed the code and take no responsibility for any bugs, data loss, or issues caused by running it. Use at your own risk.

PaperMC 26.3 plugin connecting Minecraft with [CuboidsBot](https://github.com/4Fun-Cuboids/cuboidsbot), the Discord bot running next to the server. MkBridge only passes events over the bot's unix socket: the server status (players with their skins, version, uptime, world time, and a restart planned by `MkMaint`), chat lines from `dChat`, joins and quits, and account link requests. It shows Discord chat in the game through `dChat`. Everything on Discord (the status embed, chat channel, account links, and slash commands) is the bot's job; see its README for the setup.

While the bot is down, MkBridge keeps reconnecting, and game chat from that time is not sent.

## Commands & Permissions

- `/mkbridge` (`/mkbridge help`) — show plugin help (`mkbridge.help`, `true`).
- `/mkbridge link` — get a one-time code to confirm with `/link` on Discord (`mkbridge.link`, `true`).
- `/mkbridge unlink` — unlink your Discord account (`mkbridge.link`).
- `/mkbridge status` — show whether CuboidsBot and `dChat` are connected (`mkbridge.admin`, `op`).
- `/mkbridge refresh` — update the status embed now (`mkbridge.admin`, `op`).
- `/mkbridge reload` — reload `config.yml` and `messages.yml` (`mkbridge.admin`, `op`).

## Configuration

- `plugins/MkBridge/config.yml` — `bot.socket` (default `/run/cuboidsbot/bridge.sock`), `status.world` (default Overworld), and `status.refresh-seconds` (how often the status is sent, default and min `7`).
- `plugins/MkBridge/messages.yml` — MiniMessage in-game messages (Polish by default).

Moving from MkBridge 1.x: the bot's README says how to carry over linked accounts from `data.yml`.

## Build & Dev Server

Requires Java 25.

```bash
make build   # builds build/libs/MkBridge-1.1.0.jar
make server  # sets up and starts a local Paper 26.3 dev server
```

## License

[GNU AGPL v3.0 or later](LICENSE)
