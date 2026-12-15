package com.mkbridge

import org.bukkit.configuration.ConfigurationSection
import java.nio.file.Path

internal const val TOKEN_PLACEHOLDER = "PUT_BOT_TOKEN_HERE"
internal const val DEFAULT_SERVER_NAME = "Serwer Minecraft"
internal const val DEFAULT_REFRESH_SECONDS = 7
internal const val MIN_REFRESH_SECONDS = 7
internal const val MAX_REFRESH_SECONDS = 86_400
internal const val DEFAULT_CHAT_GROUP_SECONDS = 5
internal const val DEFAULT_HEAD_CACHE_SIZE = 128
internal const val MIN_HEAD_CACHE_SIZE = 16
internal const val MAX_HEAD_CACHE_SIZE = 1024
internal const val DEFAULT_MAX_LISTED_PLAYERS = 30
internal const val MAX_LISTED_PLAYERS_LIMIT = 500
internal const val DEFAULT_ONLINE_COLOR = 0x22C55E
internal const val DEFAULT_OFFLINE_COLOR = 0xEF4444
internal const val DEFAULT_RESTARTING_COLOR = 0xF59E0B
internal const val DEFAULT_BOT_SOCKET = "/run/cuboidsbot/bridge.sock"

data class BridgeSettings(
    val botToken: String,
    val guildId: Long?,
    val statusChannelId: Long?,
    val serverName: String,
    val refreshSeconds: Int,
    val maxListedPlayers: Int,
    val onlineColor: Int,
    val offlineColor: Int,
    val updateBotPresence: Boolean,
    val restartingColor: Int = DEFAULT_RESTARTING_COLOR,
    val worldName: String? = null,
    val headCacheSize: Int = DEFAULT_HEAD_CACHE_SIZE,
    val chatChannelId: Long? = null,
    val chatGroupSeconds: Int = DEFAULT_CHAT_GROUP_SECONDS,
    val linkRoleIds: List<Long> = emptyList(),
    val syncNickname: Boolean = true,
    val botSocket: Path = Path.of(DEFAULT_BOT_SOCKET),
) {
    val hasConfiguredToken: Boolean
        get() = botToken.isNotBlank() && botToken != TOKEN_PLACEHOLDER
}

data class StatusMessageBinding(
    val channelId: Long,
    val messageId: Long,
)

internal fun parseSnowflake(raw: Any?): Long? = when (raw) {
    is Double, is Float -> null
    is Number -> raw.toLong().takeIf { it > 0L }
    is String -> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !trimmed.all(Char::isDigit)) {
            null
        } else {
            trimmed.toLongOrNull()?.takeIf { it > 0L }
        }
    }
    else -> null
}

internal fun parseHexColor(raw: String?, fallback: Int): Int {
    val cleaned = raw?.trim()?.removePrefix("#") ?: return fallback
    if (cleaned.length != 6) return fallback
    return cleaned.toIntOrNull(16) ?: return fallback
}

internal fun loadBridgeSettings(config: ConfigurationSection): BridgeSettings {
    val botToken = config.getString("discord.token")?.trim().orEmpty()
    val guildId = parseSnowflake(config.get("discord.guild-id"))
    val statusChannelId = parseSnowflake(config.get("status.channel-id"))
    val chatChannelId = parseSnowflake(config.get("chat.channel-id"))
    val serverName = config.getString("status.server-name")
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: DEFAULT_SERVER_NAME
    val worldName = config.getString("status.world")?.trim()?.takeIf { it.isNotEmpty() }

    val rawRefresh = (config.get("status.refresh-seconds") as? Number)?.toInt()
        ?: config.getString("status.refresh-seconds")?.trim()?.toIntOrNull()
        ?: DEFAULT_REFRESH_SECONDS
    val refreshSeconds = rawRefresh.coerceIn(MIN_REFRESH_SECONDS, MAX_REFRESH_SECONDS)

    val rawHeadCacheSize = (config.get("status.head-cache-size") as? Number)?.toInt()
        ?: config.getString("status.head-cache-size")?.trim()?.toIntOrNull()
        ?: DEFAULT_HEAD_CACHE_SIZE
    val headCacheSize = rawHeadCacheSize.coerceIn(MIN_HEAD_CACHE_SIZE, MAX_HEAD_CACHE_SIZE)

    val rawMaxListed = (config.get("status.max-listed-players") as? Number)?.toInt()
        ?: config.getString("status.max-listed-players")?.trim()?.toIntOrNull()
        ?: DEFAULT_MAX_LISTED_PLAYERS
    val maxListedPlayers = rawMaxListed.coerceIn(0, MAX_LISTED_PLAYERS_LIMIT)

    val onlineColor = parseHexColor(config.getString("status.colors.online"), DEFAULT_ONLINE_COLOR)
    val offlineColor = parseHexColor(config.getString("status.colors.offline"), DEFAULT_OFFLINE_COLOR)
    val restartingColor = parseHexColor(config.getString("status.colors.restarting"), DEFAULT_RESTARTING_COLOR)
    val updateBotPresence = config.getBoolean("status.update-bot-presence", true)
    val chatGroupSeconds = config.getInt("chat.group-seconds", DEFAULT_CHAT_GROUP_SECONDS).coerceAtLeast(0)
    // `role-id` is the single-role key from before multiple link roles were supported.
    val linkRoleIds = config.getList("link.role-ids")?.mapNotNull(::parseSnowflake)?.distinct()
        ?: listOfNotNull(parseSnowflake(config.get("link.role-id")))
    val syncNickname = config.getBoolean("link.sync-nickname", true)
    val botSocket = Path.of(config.getString("bot.socket")?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_BOT_SOCKET)

    return BridgeSettings(
        botToken = botToken,
        guildId = guildId,
        statusChannelId = statusChannelId,
        serverName = serverName,
        refreshSeconds = refreshSeconds,
        maxListedPlayers = maxListedPlayers,
        onlineColor = onlineColor,
        offlineColor = offlineColor,
        updateBotPresence = updateBotPresence,
        restartingColor = restartingColor,
        worldName = worldName,
        headCacheSize = headCacheSize,
        chatChannelId = chatChannelId,
        chatGroupSeconds = chatGroupSeconds,
        linkRoleIds = linkRoleIds,
        syncNickname = syncNickname,
        botSocket = botSocket,
    )
}

internal fun loadStatusBinding(data: ConfigurationSection): StatusMessageBinding? {
    val channelId = parseSnowflake(data.get("status.channel-id")) ?: return null
    val messageId = parseSnowflake(data.get("status.message-id")) ?: return null
    return StatusMessageBinding(channelId, messageId)
}

internal fun saveStatusBinding(data: ConfigurationSection, binding: StatusMessageBinding?) {
    if (binding == null) {
        data.set("status", null)
        return
    }
    // Store Discord snowflakes as strings to keep YAML exact and readable.
    data.set("status.channel-id", binding.channelId.toString())
    data.set("status.message-id", binding.messageId.toString())
}

internal fun StatusMessageBinding?.messageIdFor(channelId: Long): Long? =
    if (this != null && this.channelId == channelId) messageId else null
