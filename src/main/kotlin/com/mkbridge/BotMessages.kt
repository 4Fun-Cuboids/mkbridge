package com.mkbridge

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.util.UUID

internal fun botMessage(type: String, fill: JsonObject.() -> Unit = {}): JsonObject =
    JsonObject().apply {
        addProperty("type", type)
        fill()
    }

internal fun statusMessage(snapshot: ServerSnapshot): JsonObject = botMessage("status") {
    addProperty("online", snapshot.online)
    addProperty("motd", snapshot.motd)
    addProperty("maxPlayers", snapshot.maxPlayers)
    addProperty("version", snapshot.serverVersion)
    addProperty("uptimeSeconds", snapshot.uptimeSeconds)
    add("players", JsonArray().apply {
        for (player in snapshot.players) {
            add(JsonObject().apply {
                addProperty("uuid", player.uuid.toString())
                addProperty("name", player.name)
                addProperty("skin", player.skinUrl)
            })
        }
    })
    snapshot.worldTime?.let { world ->
        add("world", JsonObject().apply {
            addProperty("timeOfDay", world.timeOfDay)
            addProperty("fullTime", world.fullTime)
            addProperty("gameTime", world.gameTime)
            addProperty("raining", world.raining)
            addProperty("thundering", world.thundering)
        })
    }
    snapshot.restart?.let { restart ->
        add("restart", JsonObject().apply {
            addProperty("state", restart.state.name.lowercase())
            addProperty("time", restart.time?.toString())
            addProperty("window", restart.window)
            addProperty("reason", restart.reason)
        })
    }
}

internal fun chatMessage(line: String): JsonObject = botMessage("chat") {
    addProperty("line", line)
}

// "join", "quit", "link" or "unlink"
internal fun playerMessage(type: String, name: String, uuid: UUID): JsonObject = botMessage(type) {
    addProperty("player", name)
    addProperty("uuid", uuid.toString())
}
