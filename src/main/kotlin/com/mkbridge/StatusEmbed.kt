package com.mkbridge

import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import org.bukkit.configuration.ConfigurationSection
import java.time.Instant

private val DISCORD_PLACEHOLDER_REGEX = Regex("<([a-z0-9_]+)>")
private const val MAX_PRESENCE_LENGTH = 128
private const val TICKS_PER_DAY = 24_000L
private const val TICKS_PER_SECOND_WORLD = 20L
private const val NIGHT_START_TICK = 13_000L

data class WorldTimeSnapshot(
    val timeOfDay: Long,
    val fullTime: Long,
    val gameTime: Long,
    val raining: Boolean = false,
    val thundering: Boolean = false,
)

enum class RestartState { SCHEDULED, COUNTDOWN, SOFT, RESTARTING }

/**
 * Restart planned by MkMaint; [time] is the forced restart time or the countdown end,
 * [window] the hours of a soft restart (one that waits for an empty server).
 */
data class RestartInfo(
    val state: RestartState,
    val time: Instant?,
    val window: String? = null,
    val reason: String? = null,
)

/**
 * Reads MkMaint's restart payload: "state" (scheduled, countdown, soft, restarting), "time" (Instant), "window"
 * and "reason".
 */
internal fun parseRestartInfo(payload: Any?): RestartInfo? {
    val map = payload as? Map<*, *> ?: return null
    val name = map["state"] as? String ?: return null
    val state = RestartState.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return null
    val reason = (map["reason"] as? String)?.takeIf { it.isNotBlank() }
    return RestartInfo(state, map["time"] as? Instant, map["window"] as? String, reason)
}

data class ServerSnapshot(
    val online: Boolean,
    val onlineCount: Int,
    val maxPlayers: Int,
    val serverVersion: String,
    val playerNames: List<String>,
    val updatedAt: Instant = Instant.now(),
    val uptimeSeconds: Long = 0L,
    val worldTime: WorldTimeSnapshot? = null,
    val players: List<PlayerInfo> = emptyList(),
    val restart: RestartInfo? = null,
    val motd: String = "",
)

data class DiscordTexts(
    val embedOnline: String,
    val embedOffline: String,
    val fieldPlayers: String,
    val fieldVersion: String,
    val fieldUptime: String,
    val fieldGameTime: String,
    val fieldWorldAge: String,
    val fieldPlayerList: String,
    val gameTimeFormat: String,
    val valueUnavailable: String,
    val playersEmpty: String,
    val playersOffline: String,
    val playersMore: String,
    val presenceOnline: String,
    val cmdSetupSuccess: String,
    val cmdSetupNoPerms: String,
    val cmdSetupInvalidChannel: String,
    val cmdSetupFailed: String,
    val cmdRemoveSuccess: String,
    val cmdRemoveNotSet: String,
    val cmdRefreshSuccess: String,
    val cmdRefreshNotSet: String,
    val cmdRefreshFailed: String,
    val embedRestarting: String = "🟠 **Restart** · Zaktualowano <timestamp>",
    val fieldRestart: String = "Restart",
    val restartScheduled: String = "<time> (<relative>)",
    val restartSoft: String = "🌙 Gdy serwer będzie pusty, w godzinach <window>",
    val restartCountdown: String = "⏳ Odliczanie, restart <relative>",
    val playersRestarting: String = "*Serwer się restartuje*",
    val restartReason: String = "Powód: <reason>",
    val chatJoin: String = "📥 **<player>** dołączył(a) do gry",
    val chatQuit: String = "📤 **<player>** wyszedł(-ła) z gry",
    val cmdChatSetupSuccess: String = "✅ Ustawiono kanał czatu serwera na <#<channel_id>>.",
    val cmdChatSetupInvalidChannel: String = "❌ Wybrany kanał nie obsługuje wiadomości tekstowych.",
    val cmdChatRemoveSuccess: String = "✅ Wyłączono przekazywanie czatu na Discord.",
    val cmdChatRemoveNotSet: String = "ℹ️ Kanał czatu serwera nie jest obecnie ustawiony.",
    val linkSuccess: String = "✅ Połączono z kontem Minecraft **<player>**.",
    val linkInvalidCode: String = "❌ Nieprawidłowy lub wygasły kod. Wpisz `/mkbridge link` w grze, aby dostać nowy.",
    val linkAlreadyLinked: String = "❌ Twoje konto jest już połączone z **<player>**. Odłącz je w grze komendą `/mkbridge unlink`.",
    val linkRoleFailed: String = "⚠️ Nie udało się nadać roli <@&<role_id>>. Bot potrzebuje uprawnienia Zarządzanie rolami i roli wyżej niż ona.",
    val linkNicknameFailed: String = "⚠️ Nie udało się zmienić pseudonimu. Bot potrzebuje uprawnienia Zarządzanie pseudonimami i nie może zmienić go właścicielowi ani osobom z wyższą rolą.",
    val cmdLinkRoleAdded: String = "✅ Dodano rolę <@&<role_id>>. Role połączonych kont: <roles>",
    val cmdLinkRoleRemoved: String = "✅ Usunięto rolę <@&<role_id>>. Role połączonych kont: <roles>",
    val cmdLinkRoleUnmanageable: String = "❌ Bot nie może nadawać roli <@&<role_id>>. Potrzebuje uprawnienia Zarządzanie rolami i roli wyżej niż ona.",
    val cmdLinkNicknameOn: String = "✅ Pseudonim połączonych kont będzie ustawiany na nazwę z gry.",
    val cmdLinkNicknameOff: String = "✅ Pseudonim połączonych kont nie będzie zmieniany.",
    val cmdUnlinkSuccess: String = "✅ Odłączono <@<user_id>> od konta **<player>**.",
    val cmdUnlinkNotLinked: String = "ℹ️ <@<user_id>> nie ma połączonego konta Minecraft.",
) {
    companion object {
        fun from(yaml: ConfigurationSection): DiscordTexts = DiscordTexts(
            embedOnline = yaml.getString("discord-embed-online") ?: "🟢 **Online** · Zaktualowano <timestamp>",
            embedOffline = yaml.getString("discord-embed-offline") ?: "🔴 **Offline** · Zaktualowano <timestamp>",
            fieldPlayers = yaml.getString("discord-field-players") ?: "Gracze",
            fieldVersion = yaml.getString("discord-field-version") ?: "Wersja",
            fieldUptime = yaml.getString("discord-field-uptime") ?: "Uptime",
            fieldGameTime = yaml.getString("discord-field-game-time") ?: "Czas w grze",
            fieldWorldAge = yaml.getString("discord-field-world-age") ?: "Wiek świata",
            fieldPlayerList = yaml.getString("discord-field-player-list") ?: "Lista graczy",
            gameTimeFormat = yaml.getString("discord-game-time-format") ?: "<icon> <time> · Dzień <day>",
            valueUnavailable = yaml.getString("discord-value-unavailable") ?: "—",
            playersEmpty = yaml.getString("discord-players-empty") ?: "*Brak graczy online*",
            playersOffline = yaml.getString("discord-players-offline") ?: "*Serwer jest wyłączony*",
            playersMore = yaml.getString("discord-players-more") ?: "… (+<count> więcej)",
            presenceOnline = yaml.getString("discord-presence-online") ?: "Gracze: <online>/<max>",
            embedRestarting = yaml.getString("discord-embed-restarting") ?: "🟠 **Restart** · Zaktualowano <timestamp>",
            fieldRestart = yaml.getString("discord-field-restart") ?: "Restart",
            restartScheduled = yaml.getString("discord-restart-scheduled") ?: "<time> (<relative>)",
            restartSoft = yaml.getString("discord-restart-soft") ?: "🌙 Gdy serwer będzie pusty, w godzinach <window>",
            restartCountdown = yaml.getString("discord-restart-countdown") ?: "⏳ Odliczanie, restart <relative>",
            playersRestarting = yaml.getString("discord-players-restarting") ?: "*Serwer się restartuje*",
            restartReason = yaml.getString("discord-restart-reason") ?: "Powód: <reason>",
            chatJoin = yaml.getString("discord-chat-join") ?: "📥 **<player>** dołączył(a) do gry",
            chatQuit = yaml.getString("discord-chat-quit") ?: "📤 **<player>** wyszedł(-ła) z gry",
            cmdSetupSuccess = yaml.getString("discord-cmd-setup-success")
                ?: "✅ Ustawiono kanał statusu serwera na <#<channel_id>>.",
            cmdSetupNoPerms = yaml.getString("discord-cmd-setup-no-perms")
                ?: "❌ Bot nie ma wymaganych uprawnień na kanale <#<channel_id>> (<permissions>).",
            cmdSetupInvalidChannel = yaml.getString("discord-cmd-setup-invalid-channel")
                ?: "❌ Wybrany kanał nie obsługuje wysyłania embedów tekstowych.",
            cmdSetupFailed = yaml.getString("discord-cmd-setup-failed")
                ?: "❌ Nie udało się wysłać embeda statusu na kanał <#<channel_id>>.",
            cmdRemoveSuccess = yaml.getString("discord-cmd-remove-success")
                ?: "✅ Usunięto kanał statusu serwera.",
            cmdRemoveNotSet = yaml.getString("discord-cmd-remove-not-set")
                ?: "ℹ️ Kanał statusu serwera nie jest obecnie ustawiony.",
            cmdRefreshSuccess = yaml.getString("discord-cmd-refresh-success")
                ?: "✅ Odświeżono embed statusu serwera.",
            cmdRefreshNotSet = yaml.getString("discord-cmd-refresh-not-set")
                ?: "ℹ️ Kanał statusu nie jest ustawiony. Użyj najpierw `/mkbridge status setup`.",
            cmdRefreshFailed = yaml.getString("discord-cmd-refresh-failed")
                ?: "❌ Nie udało się zaktualizować embeda statusu.",
            cmdChatSetupSuccess = yaml.getString("discord-cmd-chat-setup-success")
                ?: "✅ Ustawiono kanał czatu serwera na <#<channel_id>>.",
            cmdChatSetupInvalidChannel = yaml.getString("discord-cmd-chat-setup-invalid-channel")
                ?: "❌ Wybrany kanał nie obsługuje wiadomości tekstowych.",
            cmdChatRemoveSuccess = yaml.getString("discord-cmd-chat-remove-success")
                ?: "✅ Wyłączono przekazywanie czatu na Discord.",
            cmdChatRemoveNotSet = yaml.getString("discord-cmd-chat-remove-not-set")
                ?: "ℹ️ Kanał czatu serwera nie jest obecnie ustawiony.",
            linkSuccess = yaml.getString("discord-link-success")
                ?: "✅ Połączono z kontem Minecraft **<player>**.",
            linkInvalidCode = yaml.getString("discord-link-invalid-code")
                ?: "❌ Nieprawidłowy lub wygasły kod. Wpisz `/mkbridge link` w grze, aby dostać nowy.",
            linkAlreadyLinked = yaml.getString("discord-link-already-linked")
                ?: "❌ Twoje konto jest już połączone z **<player>**. Odłącz je w grze komendą `/mkbridge unlink`.",
            linkRoleFailed = yaml.getString("discord-link-role-failed")
                ?: "⚠️ Nie udało się nadać roli <@&<role_id>>. Bot potrzebuje uprawnienia Zarządzanie rolami i roli wyżej niż ona.",
            linkNicknameFailed = yaml.getString("discord-link-nickname-failed")
                ?: "⚠️ Nie udało się zmienić pseudonimu. Bot potrzebuje uprawnienia Zarządzanie pseudonimami i nie może zmienić go właścicielowi ani osobom z wyższą rolą.",
            cmdLinkRoleAdded = yaml.getString("discord-cmd-link-role-added")
                ?: "✅ Dodano rolę <@&<role_id>>. Role połączonych kont: <roles>",
            cmdLinkRoleRemoved = yaml.getString("discord-cmd-link-role-removed")
                ?: "✅ Usunięto rolę <@&<role_id>>. Role połączonych kont: <roles>",
            cmdLinkRoleUnmanageable = yaml.getString("discord-cmd-link-role-unmanageable")
                ?: "❌ Bot nie może nadawać roli <@&<role_id>>. Potrzebuje uprawnienia Zarządzanie rolami i roli wyżej niż ona.",
            cmdLinkNicknameOn = yaml.getString("discord-cmd-link-nickname-on")
                ?: "✅ Pseudonim połączonych kont będzie ustawiany na nazwę z gry.",
            cmdLinkNicknameOff = yaml.getString("discord-cmd-link-nickname-off")
                ?: "✅ Pseudonim połączonych kont nie będzie zmieniany.",
            cmdUnlinkSuccess = yaml.getString("discord-cmd-unlink-success")
                ?: "✅ Odłączono <@<user_id>> od konta **<player>**.",
            cmdUnlinkNotLinked = yaml.getString("discord-cmd-unlink-not-linked")
                ?: "ℹ️ <@<user_id>> nie ma połączonego konta Minecraft.",
        )
    }
}

internal fun formatDiscordTemplate(template: String, vararg placeholders: Pair<String, String>): String {
    if (placeholders.isEmpty()) return template
    val map = placeholders.toMap()
    return DISCORD_PLACEHOLDER_REGEX.replace(template) { match ->
        map[match.groupValues[1]] ?: match.value
    }
}

internal fun formatRelativeTimestamp(instant: Instant): String = "<t:${instant.epochSecond}:R>"

internal fun formatDuration(totalSeconds: Long): String {
    val clamped = totalSeconds.coerceAtLeast(0L)
    if (clamped < 60L) return "${clamped}s"

    val days = clamped / 86_400L
    val hours = (clamped % 86_400L) / 3_600L
    val minutes = (clamped % 3_600L) / 60L

    return buildList(3) {
        if (days > 0L) add("${days}d")
        if (hours > 0L) add("${hours}h")
        if (minutes > 0L) add("${minutes}m")
    }.joinToString(" ")
}

internal fun formatMinecraftClock(timeOfDay: Long): String {
    val normalized = Math.floorMod(timeOfDay, TICKS_PER_DAY)
    val totalMinutes = ((normalized + 6_000L) % TICKS_PER_DAY) * 60L / 1_000L
    return "%02d:%02d".format(totalMinutes / 60L, totalMinutes % 60L)
}

internal fun minecraftDayNumber(fullTime: Long): Long =
    (fullTime.coerceAtLeast(0L) / TICKS_PER_DAY) + 1L

internal fun worldTimeIcon(timeOfDay: Long, raining: Boolean, thundering: Boolean): String = when {
    thundering -> "⛈️"
    raining -> "🌧️"
    Math.floorMod(timeOfDay, TICKS_PER_DAY) < NIGHT_START_TICK -> "☀️"
    else -> "🌙"
}

internal fun formatGameTime(worldTime: WorldTimeSnapshot, template: String): String =
    formatDiscordTemplate(
        template,
        "icon" to worldTimeIcon(worldTime.timeOfDay, worldTime.raining, worldTime.thundering),
        "time" to formatMinecraftClock(worldTime.timeOfDay),
        "day" to minecraftDayNumber(worldTime.fullTime).toString(),
    )

internal fun formatWorldAge(worldTime: WorldTimeSnapshot): String =
    formatDuration(worldTime.gameTime.coerceAtLeast(0L) / TICKS_PER_SECOND_WORLD)

internal fun sanitizePlayerName(name: String): String {
    val cleaned = buildString(name.length) {
        for (ch in name) {
            if (ch != '`' && !ch.isISOControl()) {
                append(ch)
            }
        }
    }.trim()
    return cleaned.ifEmpty { "?" }
}

internal fun formatPlayerList(
    playerNames: List<String>,
    maxListed: Int,
    emptyText: String,
    moreTemplate: String,
    maxLength: Int = MessageEmbed.VALUE_MAX_LENGTH,
): String {
    if (playerNames.isEmpty()) return emptyText.take(maxLength)

    val sorted = playerNames
        .map(::sanitizePlayerName)
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
    val total = sorted.size
    val cap = maxListed.coerceAtLeast(0)
    if (cap == 0) {
        return formatDiscordTemplate(moreTemplate, "count" to total.toString()).take(maxLength)
    }

    val tokens = sorted.take(cap).map { "`$it`" }
    val sb = StringBuilder()
    var included = 0

    for (token in tokens) {
        val candidateLength = if (included == 0) token.length else sb.length + 2 + token.length
        val remaining = total - (included + 1)
        val suffixLength = if (remaining > 0) {
            1 + formatDiscordTemplate(moreTemplate, "count" to remaining.toString()).length
        } else {
            0
        }
        if (candidateLength + suffixLength > maxLength) break
        if (included > 0) sb.append(", ")
        sb.append(token)
        included++
    }

    val remaining = total - included
    if (included == 0) {
        return formatDiscordTemplate(moreTemplate, "count" to total.toString()).take(maxLength)
    }
    if (remaining > 0) {
        sb.append('\n').append(formatDiscordTemplate(moreTemplate, "count" to remaining.toString()))
    }
    return sb.toString().take(maxLength)
}

internal fun buildStatusEmbed(
    snapshot: ServerSnapshot,
    settings: BridgeSettings,
    texts: DiscordTexts,
    thumbnailUrl: String? = null,
): MessageEmbed {
    val restart = snapshot.restart
    val restarting = restart?.state == RestartState.RESTARTING
    val descriptionTemplate = when {
        restarting -> texts.embedRestarting
        snapshot.online -> texts.embedOnline
        else -> texts.embedOffline
    }
    val description = formatDiscordTemplate(
        descriptionTemplate,
        "timestamp" to formatRelativeTimestamp(snapshot.updatedAt),
    ).take(MessageEmbed.DESCRIPTION_MAX_LENGTH)

    val unavailable = texts.valueUnavailable.ifBlank { "—" }.take(MessageEmbed.VALUE_MAX_LENGTH)
    val playerCountValue = "${if (snapshot.online) snapshot.onlineCount else 0}/${snapshot.maxPlayers}"
    val versionValue = snapshot.serverVersion.ifBlank { unavailable }.take(MessageEmbed.VALUE_MAX_LENGTH)
    val uptimeValue = if (snapshot.online) formatDuration(snapshot.uptimeSeconds) else unavailable
    val gameTimeValue = snapshot.worldTime
        ?.let { formatGameTime(it, texts.gameTimeFormat) }
        ?.ifBlank { unavailable }
        ?.take(MessageEmbed.VALUE_MAX_LENGTH)
        ?: unavailable
    val worldAgeValue = snapshot.worldTime?.let(::formatWorldAge) ?: unavailable
    val playerListValue = when {
        restarting -> texts.playersRestarting.take(MessageEmbed.VALUE_MAX_LENGTH)
        snapshot.online -> formatPlayerList(snapshot.playerNames, settings.maxListedPlayers, texts.playersEmpty, texts.playersMore)
        else -> texts.playersOffline.take(MessageEmbed.VALUE_MAX_LENGTH)
    }
    val restartValue = if (restart != null && (snapshot.online || restarting)) formatRestart(restart, texts) else null
    val color = when {
        restarting -> settings.restartingColor
        snapshot.online -> settings.onlineColor
        else -> settings.offlineColor
    }

    return EmbedBuilder()
        .setColor(color)
        .setTitle(settings.serverName.take(MessageEmbed.TITLE_MAX_LENGTH))
        .setDescription(description)
        .apply {
            if (!thumbnailUrl.isNullOrBlank()) {
                setThumbnail(thumbnailUrl)
            }
        }
        .addField(texts.fieldPlayers.ifBlank { "Gracze" }.take(MessageEmbed.TITLE_MAX_LENGTH), playerCountValue, true)
        .addField(texts.fieldVersion.ifBlank { "Wersja" }.take(MessageEmbed.TITLE_MAX_LENGTH), versionValue, true)
        .addField(texts.fieldUptime.ifBlank { "Uptime" }.take(MessageEmbed.TITLE_MAX_LENGTH), uptimeValue, true)
        .addField(texts.fieldGameTime.ifBlank { "Czas w grze" }.take(MessageEmbed.TITLE_MAX_LENGTH), gameTimeValue, true)
        .addField(texts.fieldWorldAge.ifBlank { "Wiek świata" }.take(MessageEmbed.TITLE_MAX_LENGTH), worldAgeValue, true)
        .apply {
            if (!restartValue.isNullOrBlank()) {
                addField(texts.fieldRestart.ifBlank { "Restart" }.take(MessageEmbed.TITLE_MAX_LENGTH), restartValue, false)
            }
        }
        .addField(
            texts.fieldPlayerList.ifBlank { "Lista graczy" }.take(MessageEmbed.TITLE_MAX_LENGTH),
            playerListValue,
            false,
        )
        .setTimestamp(snapshot.updatedAt)
        .build()
}

internal fun formatRestart(restart: RestartInfo, texts: DiscordTexts): String? {
    val template = when (restart.state) {
        RestartState.SCHEDULED -> texts.restartScheduled
        RestartState.COUNTDOWN -> texts.restartCountdown
        RestartState.SOFT -> texts.restartSoft
        RestartState.RESTARTING -> null
    }
    val epoch = restart.time?.epochSecond
    val lines = listOfNotNull(
        template?.let {
            formatDiscordTemplate(
                it,
                "time" to (epoch?.let { "<t:$it:f>" } ?: ""),
                "relative" to (epoch?.let { "<t:$it:R>" } ?: ""),
                "window" to (restart.window ?: ""),
            )
        },
        restart.reason?.let { formatDiscordTemplate(texts.restartReason, "reason" to neutralizeDiscordMentions(it)) },
    )
    return lines.joinToString("\n").ifBlank { null }?.take(MessageEmbed.VALUE_MAX_LENGTH)
}

internal fun formatBotPresence(snapshot: ServerSnapshot, texts: DiscordTexts): String =
    formatDiscordTemplate(
        texts.presenceOnline,
        "online" to snapshot.onlineCount.toString(),
        "max" to snapshot.maxPlayers.toString(),
    ).take(MAX_PRESENCE_LENGTH)
