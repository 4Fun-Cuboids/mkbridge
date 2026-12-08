package com.mkbridge

import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.entities.MessageEmbed
import org.bukkit.configuration.ConfigurationSection
import java.time.Instant

private val DISCORD_PLACEHOLDER_REGEX = Regex("<([a-z0-9_]+)>")
private const val MAX_PRESENCE_LENGTH = 128

data class ServerSnapshot(
    val online: Boolean,
    val onlineCount: Int,
    val maxPlayers: Int,
    val serverVersion: String,
    val playerNames: List<String>,
    val updatedAt: Instant = Instant.now(),
)

data class DiscordTexts(
    val embedOnline: String,
    val embedOffline: String,
    val fieldPlayers: String,
    val fieldVersion: String,
    val fieldPlayerList: String,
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
) {
    companion object {
        fun from(yaml: ConfigurationSection): DiscordTexts = DiscordTexts(
            embedOnline = yaml.getString("discord-embed-online") ?: "🟢 **Online** · Zaktualowano <timestamp>",
            embedOffline = yaml.getString("discord-embed-offline") ?: "🔴 **Offline** · Zaktualowano <timestamp>",
            fieldPlayers = yaml.getString("discord-field-players") ?: "Gracze",
            fieldVersion = yaml.getString("discord-field-version") ?: "Wersja",
            fieldPlayerList = yaml.getString("discord-field-player-list") ?: "Lista graczy",
            playersEmpty = yaml.getString("discord-players-empty") ?: "*Brak graczy online*",
            playersOffline = yaml.getString("discord-players-offline") ?: "*Serwer jest wyłączony*",
            playersMore = yaml.getString("discord-players-more") ?: "… (+<count> więcej)",
            presenceOnline = yaml.getString("discord-presence-online") ?: "Gracze: <online>/<max>",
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
): MessageEmbed {
    val descriptionTemplate = if (snapshot.online) texts.embedOnline else texts.embedOffline
    val description = formatDiscordTemplate(
        descriptionTemplate,
        "timestamp" to formatRelativeTimestamp(snapshot.updatedAt),
    ).take(MessageEmbed.DESCRIPTION_MAX_LENGTH)

    val playerCountValue = "${if (snapshot.online) snapshot.onlineCount else 0}/${snapshot.maxPlayers}"
    val versionValue = snapshot.serverVersion.ifBlank { "—" }.take(MessageEmbed.VALUE_MAX_LENGTH)
    val playerListValue = if (snapshot.online) {
        formatPlayerList(snapshot.playerNames, settings.maxListedPlayers, texts.playersEmpty, texts.playersMore)
    } else {
        texts.playersOffline.take(MessageEmbed.VALUE_MAX_LENGTH)
    }

    return EmbedBuilder()
        .setColor(if (snapshot.online) settings.onlineColor else settings.offlineColor)
        .setTitle(settings.serverName.take(MessageEmbed.TITLE_MAX_LENGTH))
        .setDescription(description)
        .addField(texts.fieldPlayers.ifBlank { "Gracze" }.take(MessageEmbed.TITLE_MAX_LENGTH), playerCountValue, true)
        .addField(texts.fieldVersion.ifBlank { "Wersja" }.take(MessageEmbed.TITLE_MAX_LENGTH), versionValue, true)
        .addField(
            texts.fieldPlayerList.ifBlank { "Lista graczy" }.take(MessageEmbed.TITLE_MAX_LENGTH),
            playerListValue,
            false,
        )
        .setTimestamp(snapshot.updatedAt)
        .build()
}

internal fun formatBotPresence(snapshot: ServerSnapshot, texts: DiscordTexts): String =
    formatDiscordTemplate(
        texts.presenceOnline,
        "online" to snapshot.onlineCount.toString(),
        "max" to snapshot.maxPlayers.toString(),
    ).take(MAX_PRESENCE_LENGTH)
