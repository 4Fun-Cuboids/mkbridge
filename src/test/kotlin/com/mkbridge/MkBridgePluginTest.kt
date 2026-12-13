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
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.imageio.ImageIO

class MkBridgePluginTest {

    @Test
    fun configLoadsDefaultsValidatesSnowflakesColorsAndRanges() {
        val defaultStream = checkNotNull(javaClass.classLoader.getResourceAsStream("config.yml"))
        val defaultYaml = defaultStream.bufferedReader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val defaults = loadBridgeSettings(defaultYaml)

        assertFalse(defaults.hasConfiguredToken)
        assertNull(defaults.guildId)
        assertNull(defaults.statusChannelId)
        assertNull(defaults.chatChannelId)
        assertNull(defaults.worldName)
        assertEquals("Serwer Minecraft", defaults.serverName)
        assertEquals(7, defaults.refreshSeconds)
        assertEquals(128, defaults.headCacheSize)
        assertEquals(30, defaults.maxListedPlayers)
        assertEquals(0x22C55E, defaults.onlineColor)
        assertEquals(0xEF4444, defaults.offlineColor)
        assertTrue(defaults.updateBotPresence)

        val empty = loadBridgeSettings(YamlConfiguration())
        assertFalse(empty.hasConfiguredToken)
        assertNull(empty.chatChannelId)
        assertNull(empty.worldName)
        assertEquals(7, empty.refreshSeconds)
        assertEquals(128, empty.headCacheSize)
        assertEquals(30, empty.maxListedPlayers)

        val customYaml = YamlConfiguration().apply {
            set("discord.token", "  my-secret-token  ")
            set("discord.guild-id", "123456789012345678")
            set("status.channel-id", 987654321098765432L)
            set("chat.channel-id", "222333444555666777")
            set("status.world", "  world_nether  ")
            set("status.server-name", "  4Fun Survival  ")
            set("status.refresh-seconds", 1)
            set("status.head-cache-size", 4)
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
        assertEquals(222333444555666777L, custom.chatChannelId)
        assertEquals("world_nether", custom.worldName)
        assertEquals("4Fun Survival", custom.serverName)
        assertEquals(MIN_REFRESH_SECONDS, custom.refreshSeconds)
        assertEquals(MIN_HEAD_CACHE_SIZE, custom.headCacheSize)
        assertEquals(MAX_LISTED_PLAYERS_LIMIT, custom.maxListedPlayers)
        assertEquals(0x10B981, custom.onlineColor)
        assertEquals(DEFAULT_OFFLINE_COLOR, custom.offlineColor)
        assertFalse(custom.updateBotPresence)

        val maxCacheYaml = YamlConfiguration().apply { set("status.head-cache-size", 9999) }
        assertEquals(MAX_HEAD_CACHE_SIZE, loadBridgeSettings(maxCacheYaml).headCacheSize)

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
    fun durationFormatsSecondsMinutesHoursAndDays() {
        assertEquals("0s", formatDuration(0L))
        assertEquals("0s", formatDuration(-5L))
        assertEquals("45s", formatDuration(45L))
        assertEquals("1m", formatDuration(60L))
        assertEquals("1m", formatDuration(119L))
        assertEquals("1h", formatDuration(3_600L))
        assertEquals("1h 1m", formatDuration(3_665L))
        assertEquals("1d", formatDuration(86_400L))
        assertEquals("1d 1h 1m", formatDuration(90_060L))
        assertEquals("2d 5m", formatDuration(173_100L))
    }

    @Test
    fun worldTimeFormatsClockDayIconsAndWorldAge() {
        assertEquals("06:00", formatMinecraftClock(0L))
        assertEquals("12:00", formatMinecraftClock(6_000L))
        assertEquals("18:00", formatMinecraftClock(12_000L))
        assertEquals("19:00", formatMinecraftClock(13_000L))
        assertEquals("00:00", formatMinecraftClock(18_000L))
        assertEquals("05:59", formatMinecraftClock(23_999L))
        assertEquals("12:00", formatMinecraftClock(30_000L))
        assertEquals("00:00", formatMinecraftClock(-6_000L))

        assertEquals("☀️", worldTimeIcon(0L, raining = false, thundering = false))
        assertEquals("☀️", worldTimeIcon(12_999L, raining = false, thundering = false))
        assertEquals("🌙", worldTimeIcon(13_000L, raining = false, thundering = false))
        assertEquals("🌧️", worldTimeIcon(6_000L, raining = true, thundering = false))
        assertEquals("⛈️", worldTimeIcon(6_000L, raining = true, thundering = true))

        assertEquals(1L, minecraftDayNumber(0L))
        assertEquals(1L, minecraftDayNumber(-100L))
        assertEquals(142L, minecraftDayNumber(24_000L * 141 + 500L))

        val worldTime = WorldTimeSnapshot(
            timeOfDay = 6_000L,
            fullTime = 24_000L * 141 + 500L,
            gameTime = 20L * 90_060L,
            raining = false,
            thundering = false,
        )
        assertEquals("☀️ 12:00 · Dzień 142", formatGameTime(worldTime, "<icon> <time> · Dzień <day>"))
        assertEquals("1d 1h 1m", formatWorldAge(worldTime))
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
            onlineColor = 0x22C55E,
            offlineColor = 0xEF4444,
            updateBotPresence = true,
        )

        val updatedAt = Instant.ofEpochSecond(1_700_000_000L)
        val worldTime = WorldTimeSnapshot(
            timeOfDay = 18_000L,
            fullTime = 24_000L * 41 + 18_000L,
            gameTime = 20L * 173_100L,
            raining = true,
            thundering = false,
        )
        val onlineSnapshot = ServerSnapshot(
            online = true,
            onlineCount = 2,
            maxPlayers = 20,
            serverVersion = "Paper 26.3",
            playerNames = listOf("Maciek", "Ania"),
            updatedAt = updatedAt,
            uptimeSeconds = 3_665L,
            worldTime = worldTime,
        )
        val onlineEmbed = buildStatusEmbed(onlineSnapshot, settings, texts)
        assertEquals("4Fun Survival", onlineEmbed.title)
        assertEquals(0x22C55E, onlineEmbed.colorRaw)
        assertEquals("🟢 **Online** · Zaktualowano <t:1700000000:R>", onlineEmbed.description)
        assertEquals(updatedAt, onlineEmbed.timestamp?.toInstant())
        assertNull(onlineEmbed.footer)

        assertEquals(6, onlineEmbed.fields.size)
        assertEquals("Gracze", onlineEmbed.fields[0].name)
        assertEquals("2/20", onlineEmbed.fields[0].value)
        assertTrue(onlineEmbed.fields[0].isInline)
        assertEquals("Wersja", onlineEmbed.fields[1].name)
        assertEquals("Paper 26.3", onlineEmbed.fields[1].value)
        assertTrue(onlineEmbed.fields[1].isInline)
        assertEquals("Uptime", onlineEmbed.fields[2].name)
        assertEquals("1h 1m", onlineEmbed.fields[2].value)
        assertTrue(onlineEmbed.fields[2].isInline)
        assertEquals("Czas w grze", onlineEmbed.fields[3].name)
        assertEquals("🌧️ 00:00 · Dzień 42", onlineEmbed.fields[3].value)
        assertTrue(onlineEmbed.fields[3].isInline)
        assertEquals("Wiek świata", onlineEmbed.fields[4].name)
        assertEquals("2d 5m", onlineEmbed.fields[4].value)
        assertTrue(onlineEmbed.fields[4].isInline)
        assertEquals("Lista graczy", onlineEmbed.fields[5].name)
        assertEquals("`Ania`, `Maciek`", onlineEmbed.fields[5].value)
        assertFalse(onlineEmbed.fields[5].isInline)

        assertEquals("Gracze: 2/20", formatBotPresence(onlineSnapshot, texts))

        val offlineWithWorld = ServerSnapshot(
            online = false,
            onlineCount = 5,
            maxPlayers = 20,
            serverVersion = "Paper 26.3",
            playerNames = listOf("Leftover"),
            updatedAt = updatedAt,
            uptimeSeconds = 3_665L,
            worldTime = worldTime,
        )
        val offlineEmbed = buildStatusEmbed(offlineWithWorld, settings, texts)
        assertEquals(0xEF4444, offlineEmbed.colorRaw)
        assertEquals("🔴 **Offline** · Zaktualowano <t:1700000000:R>", offlineEmbed.description)
        assertEquals("0/20", offlineEmbed.fields[0].value)
        assertEquals("—", offlineEmbed.fields[2].value)
        assertEquals("🌧️ 00:00 · Dzień 42", offlineEmbed.fields[3].value)
        assertEquals("2d 5m", offlineEmbed.fields[4].value)
        assertEquals("*Serwer jest wyłączony*", offlineEmbed.fields[5].value)

        val offlineNoWorld = offlineWithWorld.copy(worldTime = null)
        val noWorldEmbed = buildStatusEmbed(offlineNoWorld, settings, texts)
        assertEquals("—", noWorldEmbed.fields[3].value)
        assertEquals("—", noWorldEmbed.fields[4].value)

        val oversizedSettings = settings.copy(serverName = "S".repeat(300))
        val oversizedSnapshot = onlineSnapshot.copy(serverVersion = "V".repeat(1200))
        val oversizedEmbed = buildStatusEmbed(oversizedSnapshot, oversizedSettings, texts)
        assertEquals(MessageEmbed.TITLE_MAX_LENGTH, oversizedEmbed.title?.length)
        assertEquals(MessageEmbed.VALUE_MAX_LENGTH, oversizedEmbed.fields[1].value?.length)

        assertNull(onlineEmbed.thumbnail)
        val withThumbnail = buildStatusEmbed(onlineSnapshot, settings, texts, thumbnailUrl = "attachment://heads-test.png")
        assertEquals("attachment://heads-test.png", withThumbnail.thumbnail?.url)

        assertTrue(isCleanEmbeddedThumbnail(attachmentsEmpty = true, thumbnailUrl = "https://cdn.discordapp.com/attachments/1/2/heads.png"))
        assertFalse(isCleanEmbeddedThumbnail(attachmentsEmpty = false, thumbnailUrl = "https://cdn.discordapp.com/attachments/1/2/heads.png"))
        assertFalse(isCleanEmbeddedThumbnail(attachmentsEmpty = true, thumbnailUrl = null))
        assertFalse(isCleanEmbeddedThumbnail(attachmentsEmpty = true, thumbnailUrl = "   "))
    }

    @Test
    fun lruHeadCacheEvictsLeastRecentlyUsedAndCachesHits() {
        val fetches = ArrayList<String>()
        val cache = PlayerHeadCache(maxEntries = 2) { player ->
            fetches.add(player.name)
            PixelImage(8, 8).apply {
                setArgb(0, 0, player.name.hashCode() or 0xFF000000.toInt())
            }
        }

        val alice = PlayerInfo(UUID.nameUUIDFromBytes("Alice".toByteArray()), "Alice", "https://textures.example/alice.png")
        val bob = PlayerInfo(UUID.nameUUIDFromBytes("Bob".toByteArray()), "Bob", "https://textures.example/bob.png")
        val charlie = PlayerInfo(UUID.nameUUIDFromBytes("Charlie".toByteArray()), "Charlie", "https://textures.example/charlie.png")

        val a1 = cache.getOrFetch(alice)
        val b1 = cache.getOrFetch(bob)
        assertFalse(a1.isFallback)
        assertFalse(b1.isFallback)
        assertEquals(2, cache.size())
        assertEquals(listOf("Alice", "Bob"), fetches)

        // Touch Alice so Bob becomes least recently used.
        val a2 = cache.getOrFetch(alice)
        assertFalse(a2.isFallback)
        assertEquals(listOf("Alice", "Bob"), fetches)

        // Adding Charlie should evict Bob, keeping Alice cached.
        cache.getOrFetch(charlie)
        assertEquals(2, cache.size())
        assertEquals(listOf("Alice", "Bob", "Charlie"), fetches)

        cache.getOrFetch(alice)
        assertEquals(listOf("Alice", "Bob", "Charlie"), fetches)

        // Fetching Bob again triggers a fresh fetch and evicts Charlie.
        cache.getOrFetch(bob)
        assertEquals(listOf("Alice", "Bob", "Charlie", "Bob"), fetches)
    }

    @Test
    fun lruHeadCacheUsesFallbackAndRespectsFailureCooldown() {
        var now = Instant.ofEpochSecond(1_000L)
        var shouldFail = true
        var fetchCalls = 0
        val cache = PlayerHeadCache(
            maxEntries = 8,
            failureCooldown = Duration.ofSeconds(60),
            clock = { now },
        ) {
            fetchCalls++
            if (shouldFail) null else PixelImage(8, 8)
        }

        val player = PlayerInfo(UUID.randomUUID(), "Maciek", null)

        val first = cache.getOrFetch(player)
        assertTrue(first.isFallback)
        assertEquals(8, first.image.width)
        assertEquals(8, first.image.height)
        assertEquals(1, fetchCalls)
        assertEquals(0, cache.size())

        // Still inside 60s cooldown: returns fallback without calling fetcher again.
        now = now.plusSeconds(30)
        val second = cache.getOrFetch(player)
        assertTrue(second.isFallback)
        assertEquals(1, fetchCalls)

        // After cooldown expires and fetcher succeeds, real head is cached.
        now = now.plusSeconds(31)
        shouldFail = false
        val third = cache.getOrFetch(player)
        assertFalse(third.isFallback)
        assertEquals(2, fetchCalls)
        assertEquals(1, cache.size())

        // Subsequent lookup hits LRU cache without calling fetcher.
        val fourth = cache.getOrFetch(player)
        assertFalse(fourth.isFallback)
        assertEquals(2, fetchCalls)
    }

    @Test
    fun skinCroppingCombinesBaseFaceAndHatOverlay() {
        val skin = PixelImage(64, 64, hasAlpha = true)
        val faceColor = 0xFFD9A066.toInt()
        val hatColor = 0xFF2563EB.toInt()

        skin.fillRect(8, 8, 8, 8, faceColor)
        // Paint opaque blue hat over the top row (y = 8..9) of the hat overlay at (40, 8).
        skin.fillRect(40, 8, 8, 2, hatColor)

        val head = extractHeadFromSkin(skin)
        assertEquals(8, head.width)
        assertEquals(8, head.height)
        assertEquals(hatColor, head.getArgb(3, 0))
        assertEquals(hatColor, head.getArgb(7, 1))
        assertEquals(faceColor, head.getArgb(3, 4))
        assertEquals(faceColor, head.getArgb(7, 7))
    }

    @Test
    fun headGridRendersExactSquareDimensionsForAllGridSizesAndOverflow() {
        val expectedSides = mapOf(
            0 to 3,
            1 to 3,
            2 to 3,
            4 to 3,
            9 to 3,
            10 to 4,
            16 to 4,
            17 to 5,
            25 to 5,
            26 to 6,
            36 to 6,
            37 to 7,
            49 to 7,
            50 to 8,
            64 to 8,
            200 to 8,
        )
        for ((playersCount, expectedSide) in expectedSides) {
            assertEquals(expectedSide, gridSideForCount(playersCount), "players=$playersCount")
        }

        val cache = PlayerHeadCache(maxEntries = 128) { player ->
            val rgb = Color.getHSBColor((player.name.hashCode() and 0xFF) / 255f, 0.8f, 0.85f).rgb
            PixelImage(8, 8).apply { fillRect(0, 0, 8, 8, rgb) }
        }

        fun decode(players: List<PlayerInfo>): PixelImage {
            val rendered = renderHeadGrid(players, cache)
            assertFalse(rendered.usedFallback)
            val awtImg = ImageIO.read(ByteArrayInputStream(rendered.pngBytes))
            assertNotNull(awtImg)
            assertEquals(GRID_CANVAS_SIZE, awtImg.width)
            assertEquals(GRID_CANVAS_SIZE, awtImg.height)
            return decodePng(rendered.pngBytes)!!.also { img ->
                assertEquals(GRID_CANVAS_SIZE, img.width)
                assertEquals(GRID_CANVAS_SIZE, img.height)
            }
        }

        fun makePlayers(count: Int): List<PlayerInfo> = (1..count).map { idx ->
            PlayerInfo(UUID.nameUUIDFromBytes("Player$idx".toByteArray()), "Player$idx", "https://textures.example/$idx.png")
        }

        fun centerPixel(img: PixelImage, layout: GridLayout, col: Int, row: Int): Int =
            img.getArgb(layout.cellX(col) + layout.cellSize / 2, layout.cellY(row) + layout.cellSize / 2)

        // 1 player alone starts on a 3x3 grid: occupies cell (0,0) only, empty cells & lines remain subtle.
        val layout3 = computeGridLayout(3)
        val imgAlone = decode(makePlayers(1))
        assertEquals(255, centerPixel(imgAlone, layout3, 0, 0) ushr 24)
        assertEquals(GRID_EMPTY_CELL_BG, centerPixel(imgAlone, layout3, 1, 0))
        assertEquals(GRID_EMPTY_CELL_BG, centerPixel(imgAlone, layout3, 0, 1))
        assertEquals(GRID_EMPTY_CELL_BG, centerPixel(imgAlone, layout3, 2, 2))
        assertEquals(GRID_LINE_COLOR, imgAlone.getArgb(layout3.origin, layout3.origin))
        assertEquals(GRID_LINE_COLOR, imgAlone.getArgb(layout3.cellX(0) + layout3.cellSize, layout3.cellY(0) + 10))
        assertEquals(GRID_LINE_COLOR, imgAlone.getArgb(layout3.cellX(0) + layout3.cellSize, layout3.cellY(0) + layout3.cellSize))

        // 9 players fill all 9 cells of the 3x3 grid.
        val img9 = decode(makePlayers(9))
        assertEquals(255, centerPixel(img9, layout3, 2, 2) ushr 24)

        // 10 players scale up to a 4x4 grid.
        val layout4 = computeGridLayout(4)
        val img10 = decode(makePlayers(10))
        assertEquals(255, centerPixel(img10, layout4, 1, 2) ushr 24) // slot index 9
        assertEquals(GRID_EMPTY_CELL_BG, centerPixel(img10, layout4, 3, 3))
        assertEquals(GRID_LINE_COLOR, img10.getArgb(layout4.cellX(0) + layout4.cellSize, layout4.cellY(0) + 10))

        // 20 players scale up to a 5x5 grid.
        val layout5 = computeGridLayout(5)
        val img20 = decode(makePlayers(20))
        assertEquals(255, centerPixel(img20, layout5, 4, 3) ushr 24) // slot index 19
        assertEquals(GRID_EMPTY_CELL_BG, centerPixel(img20, layout5, 4, 4))

        // 70 players render an 8x8 grid with "+7" overflow badge in cell (7,7).
        val players70 = makePlayers(70)
        val layout8 = computeGridLayout(8)
        val img70 = decode(players70)
        val badgeX = layout8.cellX(7)
        val badgeY = layout8.cellY(7)
        assertEquals(0xFF2B2D31.toInt(), img70.getArgb(badgeX + 3, badgeY + 3))
        val hasWhiteGlyph = (0 until layout8.cellSize).any { dy ->
            (0 until layout8.cellSize).any { dx ->
                img70.getArgb(badgeX + dx, badgeY + dy) == 0xFFFFFFFF.toInt()
            }
        }
        assertTrue(hasWhiteGlyph)

        // gridCacheKey captures player identity and overflow count changes.
        assertEquals(gridCacheKey(players70), gridCacheKey(players70.toList()))
        assertTrue(gridCacheKey(players70) != gridCacheKey(makePlayers(71)))
    }

    @Test
    fun pngCodecRoundTripsAndDecodesImageIoPngFormats() {
        val original = PixelImage(12, 10, hasAlpha = true).apply {
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val alpha = if ((x + y) % 3 == 0) 128 else 255
                    val r = (x * 20) and 0xFF
                    val g = (y * 25) and 0xFF
                    val b = ((x + y) * 11) and 0xFF
                    setArgb(x, y, (alpha shl 24) or (r shl 16) or (g shl 8) or b)
                }
            }
        }
        val encodedBytes = encodePng(original)
        val roundTripped = decodePng(encodedBytes)
        val refDecoded = ImageIO.read(ByteArrayInputStream(encodedBytes))
        assertNotNull(roundTripped)
        assertNotNull(refDecoded)
        assertEquals(original.width, roundTripped!!.width)
        assertEquals(original.height, roundTripped.height)
        for (y in 0 until original.height) {
            for (x in 0 until original.width) {
                assertEquals(original.getArgb(x, y), roundTripped.getArgb(x, y))
                assertEquals(original.getArgb(x, y), refDecoded.getRGB(x, y))
            }
        }

        val imageTypes = listOf(
            BufferedImage.TYPE_INT_ARGB,
            BufferedImage.TYPE_INT_RGB,
            BufferedImage.TYPE_BYTE_INDEXED,
            BufferedImage.TYPE_BYTE_GRAY,
        )
        for (type in imageTypes) {
            val ref = BufferedImage(16, 16, type)
            for (y in 0 until ref.height) {
                for (x in 0 until ref.width) {
                    val a = if (type == BufferedImage.TYPE_INT_ARGB) ((x * 17) and 0xFF) else 255
                    val argb = (a shl 24) or ((x * 16) shl 16) or ((y * 16) shl 8) or (((x + y) * 8) and 0xFF)
                    ref.setRGB(x, y, argb)
                }
            }
            val pngBytes = ByteArrayOutputStream().also { ImageIO.write(ref, "png", it) }.toByteArray()
            val decoded = decodePng(pngBytes)
            assertNotNull(decoded, "Failed decoding BufferedImage type $type")
            assertEquals(ref.width, decoded!!.width)
            assertEquals(ref.height, decoded.height)
            for (y in 0 until ref.height) {
                for (x in 0 until ref.width) {
                    val expected = if (type == BufferedImage.TYPE_BYTE_GRAY) {
                        val g = ref.raster.getSample(x, y, 0)
                        (255 shl 24) or (g shl 16) or (g shl 8) or g
                    } else {
                        ref.getRGB(x, y)
                    }
                    assertEquals(expected, decoded.getArgb(x, y), "Mismatch at ($x,$y) for type $type")
                }
            }
        }

        assertNull(decodePng(ByteArray(0)))
        assertNull(decodePng("not-a-png".toByteArray()))
        assertNull(decodePng(encodePng(original).copyOf(16)))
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

        fun clickCommand(c: Component): String? =
            (firstClickEvent(c)?.payload() as? ClickEvent.Payload.Text)?.value()

        val playerLines = buildHelpLines(yaml, "1.0.0", isAdmin = false)
        assertEquals(6, playerLines.size)
        assertEquals("\nUżyj kółka myszy, aby przewinąć czat.", plain.serialize(playerLines.last()))
        assertEquals("Bridge | MkBridge v1.0.0", plain.serialize(playerLines[0]))
        assertTrue(hasDarkGrayStrikethrough(playerLines[1]))
        assertEquals("/mkbridge link", clickCommand(playerLines[2]))
        assertEquals("/mkbridge unlink", clickCommand(playerLines[3]))
        assertEquals(" [Discord] /link <kod> – potwierdź kod z gry", plain.serialize(playerLines[4]))
        assertNull(firstClickEvent(playerLines[4]))
        assertFalse(playerLines.any { plain.serialize(it).contains("🔒") })

        val adminLines = buildHelpLines(yaml, "1.0.0", isAdmin = true)
        assertEquals(12, adminLines.size)
        assertEquals(playerLines.dropLast(1).map(plain::serialize), adminLines.take(5).map(plain::serialize))
        for (idx in 2 until adminLines.size - 1) {
            assertTrue(collectHovers(adminLines[idx]).isNotEmpty(), "every command line must explain itself on hover")
            assertEquals(idx >= 5, plain.serialize(adminLines[idx]).startsWith(" 🔒 "), "lock marks admin lines only")
        }
        assertEquals(listOf("/mkbridge status", "/mkbridge refresh", "/mkbridge reload"), adminLines.subList(5, 8).map(::clickCommand))
        for (idx in 8..10) {
            assertTrue(plain.serialize(adminLines[idx]).contains("[Discord] /mkbridge "))
            assertNull(firstClickEvent(adminLines[idx]))
            assertTrue(collectHovers(adminLines[idx]).joinToString("\n").contains("Zarządzanie serwerem"))
        }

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

    @Test
    fun dChatBusDiscoveryAndChatLineSanitizationWorkCorrectly() {
        assertNull(formatDiscordChatLine(emptyMap<String, Any?>()))
        assertNull(formatDiscordChatLine(mapOf("plainLine" to "   \n  \u0000 ")))
        val sanitized = formatDiscordChatLine(
            mapOf("plainLine" to "[Alice]  hej\u0000 @Bob @everyone @HERE <@12345> <@!67890> <@&999>   "),
        )!!
        assertEquals(
            "[Alice]  hej @Bob @\u200Beveryone @\u200BHERE <@\u200B12345> <@\u200B!67890> <@\u200B&999>",
            sanitized,
        )
        assertFalse(sanitized.contains("@everyone", ignoreCase = true))
        assertFalse(sanitized.contains("@here", ignoreCase = true))
        assertFalse(Regex("<@[!&]?\\d+>").containsMatchIn(sanitized))
        assertTrue(sanitized.contains("@Bob"))
        assertEquals(
            "VIP Admin napisał(a):\nLinia 1\nLinia 2",
            formatDiscordChatLine(mapOf("plainLine" to "VIP Admin napisał(a):\r\nLinia 1\nLinia 2\n")),
        )
        val overlong = "a".repeat(2500)
        val clamped = formatDiscordChatLine(mapOf("plainLine" to overlong))!!
        assertEquals(2000, clamped.length)
        assertTrue(clamped.endsWith("…"))

        val otherPlugin = fakePlugin("OtherPlugin")
        val dchatPlugin = fakePlugin("dChat")

        val received = ArrayList<String>()
        var closed = false
        val dchatProvider = java.util.function.Function<java.util.function.Consumer<Map<String, Any?>>, AutoCloseable> { sub ->
            sub.accept(mapOf("type" to "CHAT", "plainLine" to "[Alice]  witajcie"))
            AutoCloseable { closed = true }
        }
        val unrelatedProvider = java.util.function.Function<String, String> { it }
        val registrations = mutableListOf<org.bukkit.plugin.RegisteredServiceProvider<*>>(
            org.bukkit.plugin.RegisteredServiceProvider(
                java.util.function.Function::class.java,
                unrelatedProvider,
                org.bukkit.plugin.ServicePriority.Normal,
                otherPlugin,
            )
        )
        val services = fakeServicesManager(registrations)
        assertNull(findDChatBus(services))

        registrations.add(
            org.bukkit.plugin.RegisteredServiceProvider(
                java.util.function.Function::class.java,
                dchatProvider,
                org.bukkit.plugin.ServicePriority.Normal,
                dchatPlugin,
            )
        )

        val discovered = findDChatBus(services)
        assertNotNull(discovered)
        val handle = discovered!!.apply(java.util.function.Consumer { payload ->
            formatDiscordChatLine(payload)?.let(received::add)
        })
        assertEquals(listOf("[Alice]  witajcie"), received)
        handle.close()
        assertTrue(closed)

        val inboundReceived = ArrayList<Pair<String, String>>()
        val inboundProvider = java.util.function.BiConsumer<String, String> { member, msg ->
            inboundReceived.add(member to msg)
        }
        registrations.add(
            org.bukkit.plugin.RegisteredServiceProvider(
                java.util.function.BiConsumer::class.java,
                inboundProvider,
                org.bukkit.plugin.ServicePriority.Normal,
                dchatPlugin,
            )
        )
        val inbound = findDChatInbound(services)
        assertNotNull(inbound)
        assertEquals("Maciek", sanitizeIncomingAuthor("  Maciek\u0000\n "))
        assertEquals("Discord", sanitizeIncomingAuthor("   \u0000 "))
        assertNull(formatIncomingDiscordMessage("   \n\t  "))
        assertEquals(
            "hej linia 2 [screen.png]",
            formatIncomingDiscordMessage("hej\r\nlinia 2\u0000", listOf("screen.png")),
        )
        assertEquals("[image.png]", formatIncomingDiscordMessage("", listOf("image.png")))
        inbound!!.accept(
            sanitizeIncomingAuthor("Maciek"),
            formatIncomingDiscordMessage("czesc z discorda")!!,
        )
        assertEquals(listOf("Maciek" to "czesc z discorda"), inboundReceived)
    }

    private fun fakeServicesManager(
        registrations: List<org.bukkit.plugin.RegisteredServiceProvider<*>>,
    ): org.bukkit.plugin.ServicesManager =
        java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(org.bukkit.plugin.ServicesManager::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getRegistrations" -> {
                    val arg = args?.firstOrNull()
                    if (arg is Class<*>) registrations.filter { it.service == arg } else registrations
                }
                else -> null
            }
        } as org.bukkit.plugin.ServicesManager

    private fun fakePlugin(pluginName: String): org.bukkit.plugin.Plugin =
        java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(org.bukkit.plugin.Plugin::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "getName" -> pluginName
                "isEnabled" -> true
                "hashCode" -> pluginName.hashCode()
                "equals" -> proxy === args?.firstOrNull()
                "toString" -> pluginName
                else -> null
            }
        } as org.bukkit.plugin.Plugin

    @Test
    fun linkCodeLinksAccountsOnceAndExpires() {
        var now = Instant.ofEpochSecond(1_700_000_000L)
        val links = AccountLinks(clock = { now })
        val steve = UUID.randomUUID()
        val alex = UUID.randomUUID()

        val stale = links.issueCode(steve, "Steve")
        val code = links.issueCode(steve, "Steve")
        assertEquals(LINK_CODE_LENGTH, code.length)
        assertEquals(LinkResult.InvalidCode, links.redeem(stale, 11L, 99L), "a newer code must replace the old one")

        val typed = code.lowercase().chunked(3).joinToString(" - ")
        val linked = links.redeem(typed, 11L, 99L) as LinkResult.Linked
        assertEquals(AccountLink(steve, "Steve", 11L, 99L), linked.link)
        assertEquals(linked.link, links.findByPlayer(steve))
        assertEquals(linked.link, links.findByDiscord(11L))
        assertEquals(LinkResult.InvalidCode, links.redeem(code, 12L, 99L), "a code must work only once")

        val alexCode = links.issueCode(alex, "Alex")
        assertEquals(LinkResult.DiscordAlreadyLinked(linked.link), links.redeem(alexCode, 11L, 99L))
        now = now.plus(LINK_CODE_TTL)
        assertEquals(LinkResult.InvalidCode, links.redeem(alexCode, 12L, 99L), "an expired code must be rejected")
        assertNull(links.findByPlayer(alex))

        assertNull(links.updatePlayerName(steve, "Steve"))
        assertEquals("Steve2", links.updatePlayerName(steve, "Steve2")?.playerName)
        assertEquals("Steve2", links.unlinkDiscord(11L)?.playerName)
        assertNull(links.findByPlayer(steve))
        assertNull(links.unlinkPlayer(steve))

        val relinkCode = links.issueCode(steve, "Steve2")
        assertTrue(links.redeem(relinkCode, 13L, 99L) is LinkResult.Linked, "an unlinked player must be able to link again")
    }

    @Test
    fun accountLinksSurviveSaveAndLoadAndSkipBrokenEntries() {
        val links = AccountLinks()
        val steve = UUID.randomUUID()
        links.redeem(links.issueCode(steve, "Steve"), 123456789012345678L, 99L)

        val data = YamlConfiguration()
        links.save(data)
        data.set("links.not-a-uuid.name", "Broken")
        data.set("links.${UUID.randomUUID()}.name", "NoDiscord")
        val reloaded = YamlConfiguration().apply { loadFromString(data.saveToString()) }

        val restored = AccountLinks().apply { load(reloaded) }
        assertEquals(AccountLink(steve, "Steve", 123456789012345678L, 99L), restored.findByPlayer(steve))
        assertEquals(listOf(steve), restored.linksInGuild(99L).map { it.playerId })
        assertTrue(restored.linksInGuild(1L).isEmpty())
    }

    @Test
    fun linkSettingsAndTextsLoadFromBundledResources() {
        val configYaml = checkNotNull(javaClass.classLoader.getResourceAsStream("config.yml"))
            .bufferedReader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val defaults = loadBridgeSettings(configYaml)
        assertEquals(emptyList<Long>(), defaults.linkRoleIds)
        assertTrue(defaults.syncNickname)
        configYaml.set("link.role-ids", listOf("555666777888999000", "111222333444555666", "555666777888999000", "zla"))
        configYaml.set("link.sync-nickname", false)
        val custom = loadBridgeSettings(configYaml)
        assertEquals(listOf(555666777888999000L, 111222333444555666L), custom.linkRoleIds)
        assertFalse(custom.syncNickname)
        val legacy = YamlConfiguration().apply { set("link.role-id", "555666777888999000") }
        assertEquals(listOf(555666777888999000L), loadBridgeSettings(legacy).linkRoleIds, "old single role-id must still load")

        val messagesYaml = checkNotNull(javaClass.classLoader.getResourceAsStream("messages.yml"))
            .bufferedReader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val texts = DiscordTexts.from(messagesYaml)
        assertEquals(texts, DiscordTexts.from(YamlConfiguration()), "Discord text fallbacks must match messages.yml")
        assertEquals(
            "✅ Dodano rolę <@&42>. Role połączonych kont: <@&7> <@&42>",
            formatDiscordTemplate(texts.cmdLinkRoleAdded, "role_id" to "42", "roles" to "<@&7> <@&42>"),
        )
        assertEquals("📥 **Steve** dołączył(a) do gry", formatPresenceLine(texts.chatJoin, "Steve"))
        assertEquals("📤 **\\_Ala\\_Kot\\_** wyszedł(-ła) z gry", formatPresenceLine(texts.chatQuit, "_Ala_Kot_"))
        assertNull(formatPresenceLine(" ", "Steve"), "a blank template must turn the line off")

        val plain = PlainTextComponentSerializer.plainText()
        val codeLine = renderTemplate(
            messagesYaml.getString("link-code")!!,
            messagesYaml.getString("prefix")!!,
            mapOf("code" to Component.text("ABC234")),
            "minutes" to "5",
        )
        val rendered = plain.serialize(codeLine)
        assertTrue(rendered.contains("ABC234") && rendered.contains("5 min"), rendered)

        val hoverTemplate = messagesYaml.getString("chat-discord-linked-hover")!!
        assertNull(discordAuthorComponent("Maciek", null, hoverTemplate).hoverEvent())
        val linkedAuthor = discordAuthorComponent("Maciek", "Steve", hoverTemplate)
        assertEquals("Maciek", plain.serialize(linkedAuthor))
        assertEquals("Konto w grze: Steve", plain.serialize(linkedAuthor.hoverEvent()!!.value() as Component))
    }

    @Test
    fun statusEmbedShowsMkMaintRestart() {
        val msgStream = checkNotNull(javaClass.classLoader.getResourceAsStream("messages.yml"))
        val texts = DiscordTexts.from(msgStream.bufferedReader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) })
        val settings = BridgeSettings(
            botToken = "token",
            guildId = null,
            statusChannelId = 123L,
            serverName = "4Fun Survival",
            refreshSeconds = 60,
            maxListedPlayers = 10,
            onlineColor = 0x22C55E,
            offlineColor = 0xEF4444,
            updateBotPresence = true,
        )
        val at = Instant.ofEpochSecond(1_700_003_600L)
        val online = ServerSnapshot(
            online = true,
            onlineCount = 0,
            maxPlayers = 20,
            serverVersion = "Paper 26.3",
            playerNames = emptyList(),
            updatedAt = Instant.ofEpochSecond(1_700_000_000L),
        )

        assertNull(parseRestartInfo(emptyMap<String, Any?>()))
        assertNull(parseRestartInfo(mapOf("state" to "unknown")))
        assertEquals(RestartInfo(RestartState.COUNTDOWN, at), parseRestartInfo(mapOf("state" to "countdown", "time" to at)))

        fun restartField(state: RestartState) =
            buildStatusEmbed(online.copy(restart = RestartInfo(state, at)), settings, texts).fields.single { it.name == "Restart" }

        assertEquals("<t:1700003600:f> (<t:1700003600:R>)", restartField(RestartState.SCHEDULED).value)
        val soft = online.copy(restart = RestartInfo(RestartState.SOFT, null, "02:00–06:00"))
        assertEquals("🌙 Gdy serwer będzie pusty, w godzinach 02:00–06:00", buildStatusEmbed(soft, settings, texts).fields.single { it.name == "Restart" }.value)
        assertEquals(RestartInfo(RestartState.SOFT, null, "02:00–06:00"), parseRestartInfo(mapOf("state" to "soft", "window" to "02:00–06:00")))
        assertEquals("⏳ Odliczanie, restart <t:1700003600:R>", restartField(RestartState.COUNTDOWN).value)
        assertEquals(6, buildStatusEmbed(online, settings, texts).fields.size)

        val restarting = online.copy(online = false, restart = RestartInfo(RestartState.RESTARTING, null))
        val restartingEmbed = buildStatusEmbed(restarting, settings, texts)
        assertEquals(DEFAULT_RESTARTING_COLOR, restartingEmbed.colorRaw)
        assertEquals("🟠 **Restart** · Zaktualowano <t:1700000000:R>", restartingEmbed.description)
        assertEquals("*Serwer się restartuje*", restartingEmbed.fields.last().value)
        assertTrue(restartingEmbed.fields.none { it.name == "Restart" })

        val withReason = online.copy(restart = RestartInfo(RestartState.SCHEDULED, at, reason = "nowa wersja @everyone"))
        assertEquals(
            "<t:1700003600:f> (<t:1700003600:R>)\nPowód: nowa wersja @\u200Beveryone",
            buildStatusEmbed(withReason, settings, texts).fields.single { it.name == "Restart" }.value,
        )
        val restartingWithReason = restarting.copy(restart = RestartInfo(RestartState.RESTARTING, null, reason = "nowa wersja"))
        assertEquals("Powód: nowa wersja", buildStatusEmbed(restartingWithReason, settings, texts).fields.single { it.name == "Restart" }.value)
        assertEquals("nowa wersja", parseRestartInfo(mapOf("state" to "restarting", "reason" to "nowa wersja"))?.reason)

        val plannedButStopped = online.copy(online = false, restart = RestartInfo(RestartState.SCHEDULED, at))
        assertEquals(0xEF4444, buildStatusEmbed(plannedButStopped, settings, texts).colorRaw)
    }

    @Test
    fun `joinChatLines packs lines into messages that fit`() {
        assertEquals(emptyList<String>(), joinChatLines(emptyList(), 10))
        assertEquals(listOf("ab\ncd", "efgh"), joinChatLines(listOf("ab", "cd", "efgh"), 6))
    }
}
