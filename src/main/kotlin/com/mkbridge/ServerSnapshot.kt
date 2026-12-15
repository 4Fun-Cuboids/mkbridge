package com.mkbridge

import java.time.Instant
import java.util.UUID

data class PlayerInfo(
    val uuid: UUID,
    val name: String,
    val skinUrl: String? = null,
)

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
    val maxPlayers: Int,
    val serverVersion: String,
    val uptimeSeconds: Long = 0L,
    val worldTime: WorldTimeSnapshot? = null,
    val players: List<PlayerInfo> = emptyList(),
    val restart: RestartInfo? = null,
    val motd: String = "",
)
