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
import java.nio.file.Path
import java.time.Instant

class MkBridgePluginTest {

    @Test
    fun configLoadsDefaultsAndClampsRefresh() {
        val defaultStream = checkNotNull(javaClass.classLoader.getResourceAsStream("config.yml"))
        val defaultYaml = defaultStream.bufferedReader(Charsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
        val defaults = loadBridgeSettings(defaultYaml)
        assertEquals(Path.of(DEFAULT_BOT_SOCKET), defaults.botSocket)
        assertNull(defaults.worldName)
        assertEquals(7, defaults.refreshSeconds)
        assertEquals(defaults, loadBridgeSettings(YamlConfiguration()))

        val customYaml = YamlConfiguration().apply {
            set("bot.socket", "  /tmp/bot.sock  ")
            set("status.world", "  world_nether  ")
            set("status.refresh-seconds", 1)
        }
        val custom = loadBridgeSettings(customYaml)
        assertEquals(Path.of("/tmp/bot.sock"), custom.botSocket)
        assertEquals("world_nether", custom.worldName)
        assertEquals(MIN_REFRESH_SECONDS, custom.refreshSeconds)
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
    fun linkTextsRender() {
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
