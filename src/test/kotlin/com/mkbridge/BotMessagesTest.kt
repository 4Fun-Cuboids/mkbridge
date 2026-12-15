package com.mkbridge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class BotMessagesTest {
    @Test
    fun statusMessageCarriesTheSnapshot() {
        val snapshot = ServerSnapshot(
            online = true,
            onlineCount = 1,
            maxPlayers = 20,
            serverVersion = "Paper 26.3",
            playerNames = listOf("Steve"),
            uptimeSeconds = 60,
            worldTime = WorldTimeSnapshot(timeOfDay = 1000, fullTime = 25000, gameTime = 30000),
            players = listOf(PlayerInfo(UUID(0, 1), "Steve")),
            restart = RestartInfo(RestartState.SCHEDULED, Instant.parse("2026-12-15T04:00:00Z"), reason = "Update"),
            motd = "4Fun Cuboids",
        )
        assertEquals(
            """{"type":"status","online":true,"motd":"4Fun Cuboids","maxPlayers":20,"version":"Paper 26.3","uptimeSeconds":60,""" +
                """"players":[{"uuid":"00000000-0000-0000-0000-000000000001","name":"Steve","skin":null}],""" +
                """"world":{"timeOfDay":1000,"fullTime":25000,"gameTime":30000,"raining":false,"thundering":false},""" +
                """"restart":{"state":"scheduled","time":"2026-12-15T04:00:00Z","window":null,"reason":"Update"}}""",
            statusMessage(snapshot).toString(),
        )
    }

    @Test
    fun chatAndPlayerMessages() {
        assertEquals("""{"type":"chat","line":"<Steve> hi"}""", chatMessage("<Steve> hi").toString())
        assertEquals(
            """{"type":"join","player":"Steve","uuid":"00000000-0000-0000-0000-000000000001"}""",
            playerMessage("join", "Steve", UUID(0, 1)).toString(),
        )
    }
}
