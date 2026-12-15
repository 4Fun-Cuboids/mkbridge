package com.mkbridge

import org.bukkit.configuration.ConfigurationSection
import java.nio.file.Path

internal const val DEFAULT_REFRESH_SECONDS = 7
internal const val MIN_REFRESH_SECONDS = 7
internal const val MAX_REFRESH_SECONDS = 86_400
internal const val DEFAULT_BOT_SOCKET = "/run/cuboidsbot/bridge.sock"

data class BridgeSettings(
    val botSocket: Path,
    val worldName: String?,
    val refreshSeconds: Int,
)

internal fun loadBridgeSettings(config: ConfigurationSection): BridgeSettings {
    val botSocket = Path.of(config.getString("bot.socket")?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_BOT_SOCKET)
    val worldName = config.getString("status.world")?.trim()?.takeIf { it.isNotEmpty() }
    val rawRefresh = (config.get("status.refresh-seconds") as? Number)?.toInt()
        ?: config.getString("status.refresh-seconds")?.trim()?.toIntOrNull()
        ?: DEFAULT_REFRESH_SECONDS
    val refreshSeconds = rawRefresh.coerceIn(MIN_REFRESH_SECONDS, MAX_REFRESH_SECONDS)
    return BridgeSettings(botSocket = botSocket, worldName = worldName, refreshSeconds = refreshSeconds)
}
