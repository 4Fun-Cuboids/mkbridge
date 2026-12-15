package com.mkbridge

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
            assertTrue(plain.serialize(adminLines[idx]).contains("[Discord] /cuboidsbot "))
            assertNull(firstClickEvent(adminLines[idx]))
            assertTrue(collectHovers(adminLines[idx]).joinToString("\n").contains("Zarządzanie serwerem"))
        }

        val prefix = yaml.getString("prefix")!!
        val connected = renderTemplate(yaml.getString("status-state-connected")!!, prefix)
        val statusBot = renderTemplate(
            yaml.getString("status-bot")!!,
            prefix,
            mapOf("state" to connected),
        )
        assertEquals("Bridge | Bot Discord: połączono", plain.serialize(statusBot))

        val userYaml = YamlConfiguration().apply { setDefaults(yaml) }
        val fallbackLines = buildHelpLines(userYaml, "1.0.0", isAdmin = false)
        assertEquals("Bridge | MkBridge v1.0.0", plain.serialize(fallbackLines[0]))
    }

    @Test
    fun dChatServicesAreFoundByPluginName() {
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
            (payload["plainLine"] as? String)?.let(received::add)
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
        inbound!!.accept("Maciek", "czesc z discorda")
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
    fun mkMaintRestartParses() {
        val at = Instant.ofEpochSecond(1_700_003_600L)
        assertNull(parseRestartInfo(emptyMap<String, Any?>()))
        assertNull(parseRestartInfo(mapOf("state" to "unknown")))
        assertEquals(RestartInfo(RestartState.COUNTDOWN, at), parseRestartInfo(mapOf("state" to "countdown", "time" to at)))
        assertEquals(RestartInfo(RestartState.SOFT, null, "02:00–06:00"), parseRestartInfo(mapOf("state" to "soft", "window" to "02:00–06:00")))
        assertEquals("nowa wersja", parseRestartInfo(mapOf("state" to "restarting", "reason" to "nowa wersja"))?.reason)
    }
}
