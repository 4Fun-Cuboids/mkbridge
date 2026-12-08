package com.mkbridge

import net.dv8tion.jda.api.entities.MessageEmbed
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.time.Instant

class MkBridgePluginTest {

    @Test
    fun configLoadsDefaultsValidatesSnowflakesColorsAndRanges() {
        val defaultStream = checkNotNull(javaClass.classLoader.getResourceAsStream("config.yml"))
        val defaultYaml = defaultStream.bufferedReader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val defaults = loadBridgeSettings(defaultYaml)

        assertFalse(defaults.hasConfiguredToken)
        assertNull(defaults.guildId)
        assertNull(defaults.statusChannelId)
        assertEquals("Serwer Minecraft", defaults.serverName)
        assertEquals(60, defaults.refreshSeconds)
        assertEquals(30, defaults.maxListedPlayers)
        assertEquals(Color(0x22, 0xC5, 0x5E), defaults.onlineColor)
        assertEquals(Color(0xEF, 0x44, 0x44), defaults.offlineColor)
        assertTrue(defaults.updateBotPresence)

        val empty = loadBridgeSettings(YamlConfiguration())
        assertFalse(empty.hasConfiguredToken)
        assertEquals(60, empty.refreshSeconds)
        assertEquals(30, empty.maxListedPlayers)

        val customYaml = YamlConfiguration().apply {
            set("discord.token", "  my-secret-token  ")
            set("discord.guild-id", "123456789012345678")
            set("status.channel-id", 987654321098765432L)
            set("status.server-name", "  4Fun Survival  ")
            set("status.refresh-seconds", 5)
            set("status.max-listed-players", 999)
            set("status.colors.online", "#10b981")
            set("status.colors.offline", "not-a-color")
            set("status.update-bot-presence", false)
        }
        val custom = loadBridgeSettings(customYaml)
        assertTrue(custom.hasConfiguredToken)
        assertEquals("my-secret-token", custom.botToken)
        assertEquals(123456789012345678L, custom.guildId)
        assertEquals(987654321098765432L, custom.statusChannelId)
        assertEquals("4Fun Survival", custom.serverName)
        assertEquals(MIN_REFRESH_SECONDS, custom.refreshSeconds)
        assertEquals(MAX_LISTED_PLAYERS_LIMIT, custom.maxListedPlayers)
        assertEquals(Color(0x10, 0xB9, 0x81), custom.onlineColor)
        assertEquals(DEFAULT_OFFLINE_COLOR, custom.offlineColor)
        assertFalse(custom.updateBotPresence)

        assertNull(parseSnowflake(""))
        assertNull(parseSnowflake("abc"))
        assertNull(parseSnowflake("-10"))
        assertNull(parseSnowflake(0L))
        assertNull(parseSnowflake(12.5))
        assertEquals(12345L, parseSnowflake(" 12345 "))
        assertEquals(12345L, parseSnowflake(12345L))
    }

    @Test
    fun statusBindingRoundTripsAndChecksChannelMatch() {
        val yaml = YamlConfiguration()
        assertNull(loadStatusBinding(yaml))

        val binding = StatusMessageBinding(channelId = 111222333444555666L, messageId = 777888999000111222L)
        saveStatusBinding(yaml, binding)
        assertEquals("111222333444555666", yaml.getString("status.channel-id"))
        assertEquals("777888999000111222", yaml.getString("status.message-id"))

        val reloaded = loadStatusBinding(yaml)
        assertEquals(binding, reloaded)
        assertEquals(777888999000111222L, reloaded.messageIdFor(111222333444555666L))
        assertNull(reloaded.messageIdFor(999999999999999999L))

        saveStatusBinding(yaml, null)
        assertNull(loadStatusBinding(yaml))
        assertNull((null as StatusMessageBinding?).messageIdFor(111222333444555666L))
    }

    @Test
    fun playerListSortsSanitizesTruncatesAndRespectsDiscordLimit() {
        assertEquals("*Brak graczy online*", formatPlayerList(emptyList(), 30, "*Brak graczy online*", "… (+<count> więcej)"))

        val sorted = formatPlayerList(
            listOf("zenek", "Alice", "`bob`\u0000"),
            maxListed = 30,
            emptyText = "*Brak graczy online*",
            moreTemplate = "… (+<count> więcej)",
        )
        assertEquals("`Alice`, `bob`, `zenek`", sorted)

        val capped = formatPlayerList(
            listOf("charlie", "alice", "bob", "dave"),
            maxListed = 2,
            emptyText = "*Brak graczy online*",
            moreTemplate = "… (+<count> więcej)",
        )
        assertEquals("`alice`, `bob`\n… (+2 więcej)", capped)

        val zeroCap = formatPlayerList(
            listOf("alice", "bob", "charlie"),
            maxListed = 0,
            emptyText = "*Brak graczy online*",
            moreTemplate = "… (+<count> więcej)",
        )
        assertEquals("… (+3 więcej)", zeroCap)

        val hugeList = (1..200).map { idx -> "PlayerName_%03d_XX".format(idx) }
        val bounded = formatPlayerList(
            hugeList,
            maxListed = 200,
            emptyText = "*Brak graczy online*",
            moreTemplate = "… (+<count> więcej)",
        )
        assertTrue(bounded.length <= MessageEmbed.VALUE_MAX_LENGTH, "Expected <= 1024, got ${bounded.length}")
        assertTrue(bounded.contains("… (+"))
        assertTrue(bounded.contains("więcej)"))
    }

    @Test
    fun statusEmbedBuildsOnlineAndOfflineStatesAndBotPresence() {
        val msgStream = checkNotNull(javaClass.classLoader.getResourceAsStream("messages.yml"))
        val msgYaml = msgStream.bufferedReader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val texts = DiscordTexts.from(msgYaml)

        val settings = BridgeSettings(
            botToken = "token",
            guildId = null,
            statusChannelId = 123L,
            serverName = "4Fun Survival",
            refreshSeconds = 60,
            maxListedPlayers = 10,
            onlineColor = Color(0x22, 0xC5, 0x5E),
            offlineColor = Color(0xEF, 0x44, 0x44),
            updateBotPresence = true,
        )

        val updatedAt = Instant.ofEpochSecond(1_700_000_000L)
        val onlineSnapshot = ServerSnapshot(
            online = true,
            onlineCount = 2,
            maxPlayers = 20,
            serverVersion = "Paper 26.3",
            playerNames = listOf("Maciek", "Ania"),
            updatedAt = updatedAt,
        )
        val onlineEmbed = buildStatusEmbed(onlineSnapshot, settings, texts)
        assertEquals("4Fun Survival", onlineEmbed.title)
        assertEquals(Color(0x22, 0xC5, 0x5E), onlineEmbed.color)
        assertEquals("🟢 **Online** · Zaktualowano <t:1700000000:R>", onlineEmbed.description)
        assertEquals(updatedAt, onlineEmbed.timestamp?.toInstant())
        assertEquals(3, onlineEmbed.fields.size)
        assertEquals("Gracze", onlineEmbed.fields[0].name)
        assertEquals("2/20", onlineEmbed.fields[0].value)
        assertTrue(onlineEmbed.fields[0].isInline)
        assertEquals("Wersja", onlineEmbed.fields[1].name)
        assertEquals("Paper 26.3", onlineEmbed.fields[1].value)
        assertTrue(onlineEmbed.fields[1].isInline)
        assertEquals("Lista graczy", onlineEmbed.fields[2].name)
        assertEquals("`Ania`, `Maciek`", onlineEmbed.fields[2].value)
        assertFalse(onlineEmbed.fields[2].isInline)

        assertEquals("Gracze: 2/20", formatBotPresence(onlineSnapshot, texts))

        val offlineSnapshot = ServerSnapshot(
            online = false,
            onlineCount = 5,
            maxPlayers = 20,
            serverVersion = "Paper 26.3",
            playerNames = listOf("Leftover"),
            updatedAt = updatedAt,
        )
        val offlineEmbed = buildStatusEmbed(offlineSnapshot, settings, texts)
        assertEquals(Color(0xEF, 0x44, 0x44), offlineEmbed.color)
        assertEquals("🔴 **Offline** · Zaktualowano <t:1700000000:R>", offlineEmbed.description)
        assertEquals("0/20", offlineEmbed.fields[0].value)
        assertEquals("*Serwer jest wyłączony*", offlineEmbed.fields[2].value)

        val oversizedSettings = settings.copy(serverName = "S".repeat(300))
        val oversizedSnapshot = onlineSnapshot.copy(serverVersion = "V".repeat(1200))
        val oversizedEmbed = buildStatusEmbed(oversizedSnapshot, oversizedSettings, texts)
        assertEquals(MessageEmbed.TITLE_MAX_LENGTH, oversizedEmbed.title?.length)
        assertEquals(MessageEmbed.VALUE_MAX_LENGTH, oversizedEmbed.fields[1].value?.length)
    }

    @Test
    fun serverVersionFormattingUsesCleanMinecraftVersion() {
        assertEquals("Paper 26.3", formatServerVersion("Paper", "26.3", "git-Paper-42 (MC: 26.3)"))
        assertEquals("Purpur 26.3.1", formatServerVersion(" Purpur ", " 26.3.1 ", "ignored"))
        assertEquals("git-Paper-42", formatServerVersion("Paper", "", " git-Paper-42 "))
        assertEquals("Minecraft", formatServerVersion("", "", ""))
    }

    @Test
    fun messagesAndHelpLinesRenderPolishTranslationsAndPermissions() {
        val stream = checkNotNull(javaClass.classLoader.getResourceAsStream("messages.yml"))
        val yaml = stream.bufferedReader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val plain = PlainTextComponentSerializer.plainText()

        fun firstClickEvent(c: Component): ClickEvent<*>? =
            c.clickEvent() ?: c.children().firstNotNullOfOrNull(::firstClickEvent)

        fun collectHovers(c: Component): List<String> {
            val here = (c.hoverEvent()?.value() as? Component)?.let { listOf(plain.serialize(it)) } ?: emptyList()
            return here + c.children().flatMap(::collectHovers)
        }

        fun hasDarkGrayStrikethrough(
            c: Component,
            inheritedDarkGray: Boolean = false,
            inheritedStrike: Boolean = false,
        ): Boolean {
            val darkGray = c.color()?.let { it == NamedTextColor.DARK_GRAY } ?: inheritedDarkGray
            val strike = when (c.decoration(TextDecoration.STRIKETHROUGH)) {
                TextDecoration.State.TRUE -> true
                TextDecoration.State.FALSE -> false
                TextDecoration.State.NOT_SET -> inheritedStrike
            }
            return (darkGray && strike) || c.children().any { hasDarkGrayStrikethrough(it, darkGray, strike) }
        }

        val playerLines = buildHelpLines(yaml, "1.0.0", isAdmin = false)
        assertEquals(3, playerLines.size)
        assertEquals("Bridge | MkBridge v1.0.0", plain.serialize(playerLines[0]))
        assertTrue(hasDarkGrayStrikethrough(playerLines[1]))
        val discordSetupPlain = plain.serialize(playerLines[2])
        assertTrue(discordSetupPlain.contains("[Discord]"))
        assertTrue(discordSetupPlain.contains("/mkbridge status setup"))
        assertTrue(discordSetupPlain.contains("wpisz na Discordzie"))
        assertNull(firstClickEvent(playerLines[2]))
        assertTrue(collectHovers(playerLines[2]).isNotEmpty())
        assertFalse(playerLines.any { plain.serialize(it).contains("🔒") })

        val adminLines = buildHelpLines(yaml, "1.0.0", isAdmin = true)
        assertEquals(6, adminLines.size)
        for (idx in 3..5) {
            assertTrue(plain.serialize(adminLines[idx]).contains("🔒"))
            assertNotNull(firstClickEvent(adminLines[idx]))
            assertTrue(collectHovers(adminLines[idx]).joinToString("\n").contains("mkbridge.admin"))
        }

        val statusClick = firstClickEvent(adminLines[3])
        assertEquals(ClickEvent.Action.RUN_COMMAND, statusClick?.action())
        assertEquals("/mkbridge status", (statusClick?.payload() as? ClickEvent.Payload.Text)?.value())

        val prefix = yaml.getString("prefix")!!
        val connectedTag = renderTemplate(
            yaml.getString("status-state-connected")!!,
            prefix,
            emptyMap(),
            "tag" to "<red>Bot#0001</red>",
        )
        val statusBot = renderTemplate(
            yaml.getString("status-bot")!!,
            prefix,
            mapOf("state" to connectedTag),
        )
        assertEquals("Bridge | Bot Discord: połączono (<red>Bot#0001</red>)", plain.serialize(statusBot))

        val userYaml = YamlConfiguration().apply { setDefaults(yaml) }
        val fallbackLines = buildHelpLines(userYaml, "1.0.0", isAdmin = false)
        assertEquals("Bridge | MkBridge v1.0.0", plain.serialize(fallbackLines[0]))
    }
}
