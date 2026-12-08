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
        assertNull(defaults.worldName)
        assertEquals("Serwer Minecraft", defaults.serverName)
        assertEquals(3, defaults.refreshSeconds)
        assertEquals(128, defaults.headCacheSize)
        assertEquals(30, defaults.maxListedPlayers)
        assertEquals(0x22C55E, defaults.onlineColor)
        assertEquals(0xEF4444, defaults.offlineColor)
        assertTrue(defaults.updateBotPresence)

        val empty = loadBridgeSettings(YamlConfiguration())
        assertFalse(empty.hasConfiguredToken)
        assertNull(empty.worldName)
        assertEquals(3, empty.refreshSeconds)
        assertEquals(128, empty.headCacheSize)
        assertEquals(30, empty.maxListedPlayers)

        val customYaml = YamlConfiguration().apply {
            set("discord.token", "  my-secret-token  ")
            set("discord.guild-id", "123456789012345678")
            set("status.channel-id", 987654321098765432L)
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
            0 to 1,
            1 to 1,
            2 to 2,
            4 to 2,
            5 to 3,
            9 to 3,
            10 to 4,
            16 to 4,
            17 to 5,
            20 to 5,
            25 to 5,
            36 to 6,
            49 to 7,
            64 to 8,
            200 to 8,
        )
        for ((slots, expectedSide) in expectedSides) {
            assertEquals(expectedSide, gridSideForSlots(slots), "slots=$slots")
        }

        val cache = PlayerHeadCache(maxEntries = 128) { player ->
            val rgb = Color.getHSBColor((player.name.hashCode() and 0xFF) / 255f, 0.8f, 0.85f).rgb
            PixelImage(8, 8).apply { fillRect(0, 0, 8, 8, rgb) }
        }

        fun decode(players: List<PlayerInfo>, maxPlayers: Int): PixelImage {
            val rendered = renderHeadGrid(players, maxPlayers, cache)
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

        // 1 player alone on a 20-slot server uses a 5x5 grid: occupies cell (0,0) only, empty cells & lines remain subtle.
        val layout5 = computeGridLayout(5)
        val imgAlone20 = decode(makePlayers(1), maxPlayers = 20)
        assertEquals(255, centerPixel(imgAlone20, layout5, 0, 0) ushr 24)
        assertEquals(GRID_EMPTY_CELL_BG, centerPixel(imgAlone20, layout5, 1, 0))
        assertEquals(GRID_EMPTY_CELL_BG, centerPixel(imgAlone20, layout5, 0, 1))
        assertEquals(GRID_EMPTY_CELL_BG, centerPixel(imgAlone20, layout5, 4, 4))
        assertEquals(GRID_LINE_COLOR, imgAlone20.getArgb(layout5.origin, layout5.origin))
        assertEquals(GRID_LINE_COLOR, imgAlone20.getArgb(layout5.cellX(0) + layout5.cellSize, layout5.cellY(0) + 10))
        assertEquals(GRID_LINE_COLOR, imgAlone20.getArgb(layout5.cellX(0) + layout5.cellSize, layout5.cellY(0) + layout5.cellSize))

        // 1 player on a 1-slot server fills the single 1x1 cell.
        val img1Of1 = decode(makePlayers(1), maxPlayers = 1)
        assertEquals(255, img1Of1.getArgb(128, 128) ushr 24)

        // 2 players on a 4-slot server use a 2x2 grid.
        val layout2 = computeGridLayout(2)
        val img2Of4 = decode(makePlayers(2), maxPlayers = 4)
        assertEquals(255, centerPixel(img2Of4, layout2, 0, 0) ushr 24)
        assertEquals(255, centerPixel(img2Of4, layout2, 1, 0) ushr 24)
        assertEquals(GRID_EMPTY_CELL_BG, centerPixel(img2Of4, layout2, 0, 1))
        assertEquals(GRID_LINE_COLOR, img2Of4.getArgb(layout2.cellX(0) + layout2.cellSize, layout2.cellY(0) + 20))

        // Online players exceeding maxPlayers expand the grid cleanly (5 on 4 slots -> 3x3).
        val layout3 = computeGridLayout(3)
        val img5Over4 = decode(makePlayers(5), maxPlayers = 4)
        assertEquals(255, centerPixel(img5Over4, layout3, 1, 1) ushr 24)

        // 70 players on 100 slots -> 8x8 grid with "+7" overflow badge in cell (7,7).
        val players70 = makePlayers(70)
        val layout8 = computeGridLayout(8)
        val img70 = decode(players70, maxPlayers = 100)
        val badgeX = layout8.cellX(7)
        val badgeY = layout8.cellY(7)
        assertEquals(0xFF2B2D31.toInt(), img70.getArgb(badgeX + 3, badgeY + 3))
        val hasWhiteGlyph = (0 until layout8.cellSize).any { dy ->
            (0 until layout8.cellSize).any { dx ->
                img70.getArgb(badgeX + dx, badgeY + dy) == 0xFFFFFFFF.toInt()
            }
        }
        assertTrue(hasWhiteGlyph)

        // gridCacheKey captures player identity, slot-driven grid side, and overflow count.
        assertEquals(gridCacheKey(players70, 100), gridCacheKey(players70.toList(), 100))
        assertTrue(gridCacheKey(makePlayers(1), 4) != gridCacheKey(makePlayers(1), 20))
        assertTrue(gridCacheKey(players70, 100) != gridCacheKey(makePlayers(71), 100))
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
