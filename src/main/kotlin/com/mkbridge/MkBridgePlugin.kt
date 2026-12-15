package com.mkbridge

import com.google.gson.JsonObject
import com.mojang.brigadier.Command
import io.papermc.paper.command.brigadier.Commands
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.server.ServiceRegisterEvent
import org.bukkit.event.server.ServiceUnregisterEvent
import org.bukkit.plugin.RegisteredServiceProvider
import org.bukkit.plugin.ServicesManager
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.function.BiConsumer
import java.util.function.Consumer
import java.util.function.Function
import java.util.function.Supplier

private val MINI_MESSAGE: MiniMessage = MiniMessage.miniMessage()
private const val JOIN_QUIT_DEBOUNCE_TICKS = 20L
private const val TICKS_PER_SECOND = 20L
private const val MAX_DISCORD_MESSAGE_LENGTH = 2000
private const val MAX_MINECRAFT_AUTHOR_LENGTH = 32
private const val MAX_MINECRAFT_CHAT_LENGTH = 512
private val DISCORD_MASS_MENTION_REGEX = Regex("@(everyone|here)", RegexOption.IGNORE_CASE)
private val DISCORD_ID_MENTION_REGEX = Regex("<@([!&]?\\d+)>")
private val WHITESPACE_COLLAPSE_REGEX = Regex("[\\r\\n\\t]+")

internal fun neutralizeDiscordMentions(text: String): String =
    text.replace(DISCORD_ID_MENTION_REGEX, "<@\u200B$1>")
        .replace(DISCORD_MASS_MENTION_REGEX, "@\u200B$1")

internal fun formatDiscordChatLine(payload: Map<*, *>): String? {
    val raw = payload["plainLine"] as? String ?: return null
    val cleaned = buildString(raw.length) {
        for (ch in raw) {
            if (ch == '\n' || ch == '\t' || !ch.isISOControl()) {
                append(ch)
            }
        }
    }.trimEnd()
    if (cleaned.isBlank()) return null
    val safe = neutralizeDiscordMentions(cleaned)
    return if (safe.length <= MAX_DISCORD_MESSAGE_LENGTH) {
        safe
    } else {
        safe.take(MAX_DISCORD_MESSAGE_LENGTH - 1) + "…"
    }
}

// A blank template turns the line off; underscores in names would otherwise turn into Discord italics.
internal fun formatPresenceLine(template: String, playerName: String): String? =
    if (template.isBlank()) null else formatDiscordTemplate(template, "player" to playerName.replace("_", "\\_"))

internal fun sanitizeIncomingAuthor(raw: String): String {
    val cleaned = buildString(raw.length) {
        for (ch in raw) {
            if (!ch.isISOControl()) append(ch)
        }
    }.trim()
    if (cleaned.isEmpty()) return "Discord"
    return if (cleaned.length <= MAX_MINECRAFT_AUTHOR_LENGTH) {
        cleaned
    } else {
        cleaned.take(MAX_MINECRAFT_AUTHOR_LENGTH - 1) + "…"
    }
}

internal fun formatIncomingDiscordMessage(
    contentDisplay: String,
    attachmentNames: List<String> = emptyList(),
): String? {
    val singleLine = buildString(contentDisplay.length) {
        for (ch in contentDisplay.replace(WHITESPACE_COLLAPSE_REGEX, " ")) {
            if (!ch.isISOControl()) append(ch)
        }
    }.trim()
    val attachmentText = attachmentNames
        .map { sanitizeIncomingAuthor(it) }
        .joinToString(" ") { "[$it]" }
    val combined = when {
        singleLine.isNotEmpty() && attachmentText.isNotEmpty() -> "$singleLine $attachmentText"
        singleLine.isNotEmpty() -> singleLine
        attachmentText.isNotEmpty() -> attachmentText
        else -> return null
    }
    return if (combined.length <= MAX_MINECRAFT_CHAT_LENGTH) {
        combined
    } else {
        combined.take(MAX_MINECRAFT_CHAT_LENGTH - 1) + "…"
    }
}

@Suppress("UNCHECKED_CAST")
internal fun findDChatBus(services: ServicesManager): Function<Consumer<Map<String, Any?>>, AutoCloseable>? =
    services.getRegistrations(Function::class.java)
        .firstOrNull { it.plugin.name.equals("dChat", ignoreCase = true) }
        ?.provider as? Function<Consumer<Map<String, Any?>>, AutoCloseable>

@Suppress("UNCHECKED_CAST")
// dChat accepts the member as plain text or as a component (e.g. with a hover).
internal fun findDChatInbound(services: ServicesManager): BiConsumer<Any, String>? =
    services.getRegistrations(BiConsumer::class.java)
        .firstOrNull { it.plugin.name.equals("dChat", ignoreCase = true) }
        ?.provider as? BiConsumer<Any, String>

internal fun findMkMaintRestart(services: ServicesManager): RestartInfo? =
    services.getRegistrations(Supplier::class.java)
        .firstOrNull { it.plugin.name.equals("MkMaint", ignoreCase = true) }
        ?.let { parseRestartInfo(it.provider.get()) }

internal fun discordAuthorComponent(author: String, linkedPlayer: String?, hoverTemplate: String): Component {
    val name = Component.text(author)
    if (linkedPlayer == null) return name
    return name.hoverEvent(renderTemplate(hoverTemplate, "", emptyMap(), "player" to linkedPlayer))
}

private fun isDChatBusRegistration(provider: RegisteredServiceProvider<*>): Boolean =
    provider.service == Function::class.java && provider.plugin.name.equals("dChat", ignoreCase = true)

internal fun formatServerVersion(
    serverName: String,
    minecraftVersion: String,
    fullVersion: String,
): String {
    val brand = serverName.trim().ifEmpty { "Minecraft" }
    val mc = minecraftVersion.trim()
    if (mc.isNotEmpty()) return "$brand $mc"
    return fullVersion.trim().ifEmpty { brand }
}

internal fun renderTemplate(
    template: String,
    prefix: String = "",
    componentPlaceholders: Map<String, Component> = emptyMap(),
    vararg placeholders: Pair<String, String>,
): Component {
    val resolvers = TagResolver.builder().resolver(Placeholder.parsed("prefix", prefix))
    for ((name, component) in componentPlaceholders) {
        resolvers.resolver(Placeholder.component(name, component))
    }
    for ((name, value) in placeholders) {
        resolvers.resolver(Placeholder.unparsed(name, value))
    }
    return MINI_MESSAGE.deserialize(template, resolvers.build())
}

internal fun buildHelpLines(
    messages: YamlConfiguration,
    version: String,
    isAdmin: Boolean,
): List<Component> {
    val prefix = messages.getString("prefix") ?: ""
    val keys = buildList {
        add("help-link")
        add("help-unlink")
        add("help-discord-link")
        if (isAdmin) {
            add("help-status")
            add("help-refresh")
            add("help-reload")
            add("help-discord-setup")
            add("help-discord-chat-setup")
            add("help-discord-link-role")
        }
        add("help-footer")
    }
    val lines = ArrayList<Component>(keys.size + 2)
    lines.add(renderTemplate(messages.getString("help-header") ?: "MkBridge v<version>", prefix, emptyMap(), "version" to version))
    lines.add(renderTemplate(messages.getString("help-divider") ?: "---", prefix))
    keys.mapTo(lines) { renderTemplate(messages.getString(it) ?: it, prefix) }
    return lines
}

class MkBridgePlugin : JavaPlugin(), Listener {

    private lateinit var settings: BridgeSettings
    private lateinit var messages: YamlConfiguration
    private lateinit var discordTexts: DiscordTexts
    private lateinit var dataFile: File
    private lateinit var dataConfig: YamlConfiguration
    private var bridge: DiscordBridge? = null
    private var bot: BotConnection? = null
    private val links = AccountLinks()

    @Volatile
    private var dchatSubscription: AutoCloseable? = null

    private var periodicTask: BukkitTask? = null
    private var pendingDebounceTask: BukkitTask? = null

    override fun onEnable() {
        loadSettings()
        loadMessages()
        loadData()
        connectBot()
        startBridge()
        server.pluginManager.registerEvents(this, this)
        connectDChat()
        schedulePeriodicRefresh()

        lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            registerCommands(event.registrar())
        }
    }

    override fun onDisable() {
        disconnectDChat()
        cancelTasks()
        bot?.send(statusMessage(captureSnapshot(online = false)))
        bot?.close()
        bot = null
        val activeBridge = bridge
        bridge = null
        activeBridge?.shutdown(offlineSnapshot = null)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerJoin(event: PlayerJoinEvent) {
        scheduleDebouncedUpdate()
        // A null join message means another plugin hid the join (e.g. vanish), so Discord should not see it either.
        if (event.joinMessage() != null) {
            bot?.send(playerMessage("join", event.player.name, event.player.uniqueId))
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerQuit(event: PlayerQuitEvent) {
        scheduleDebouncedUpdate()
        if (event.quitMessage() != null) {
            bot?.send(playerMessage("quit", event.player.name, event.player.uniqueId))
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onServiceRegister(event: ServiceRegisterEvent) {
        if (isDChatBusRegistration(event.provider)) {
            connectDChat()
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onServiceUnregister(event: ServiceUnregisterEvent) {
        if (isDChatBusRegistration(event.provider)) {
            disconnectDChat()
        }
    }

    @Synchronized
    private fun connectDChat() {
        if (dchatSubscription != null) return
        val bus = findDChatBus(server.servicesManager) ?: return
        try {
            dchatSubscription = bus.apply(Consumer { payload ->
                val line = payload["plainLine"] as? String ?: return@Consumer
                bot?.send(chatMessage(line))
            })
            logger.info("Połączono z szyną wiadomości dChat.")
        } catch (e: Exception) {
            logger.warning("Nie udało się podłączyć do szyny wiadomości dChat: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    @Synchronized
    private fun disconnectDChat() {
        val sub = dchatSubscription ?: return
        dchatSubscription = null
        try {
            sub.close()
        } catch (_: Exception) {
        }
    }

    private fun loadSettings() {
        saveDefaultConfig()
        settings = loadBridgeSettings(config)
    }

    private fun loadMessages() {
        val file = File(dataFolder, "messages.yml")
        if (!file.exists()) {
            saveResource("messages.yml", false)
        }
        messages = YamlConfiguration.loadConfiguration(file)
        try {
            getResource("messages.yml")?.use { stream ->
                stream.bufferedReader(Charsets.UTF_8).use { reader ->
                    messages.setDefaults(YamlConfiguration.loadConfiguration(reader))
                }
            }
        } catch (e: IOException) {
            logger.warning("Nie udało się wczytać domyślnego messages.yml: ${e.message}")
        }
        discordTexts = DiscordTexts.from(messages)
    }

    private fun loadData() {
        if (!dataFolder.exists()) {
            dataFolder.mkdirs()
        }
        dataFile = File(dataFolder, "data.yml")
        dataConfig = if (dataFile.exists()) {
            YamlConfiguration.loadConfiguration(dataFile)
        } else {
            YamlConfiguration()
        }
        links.load(dataConfig)
    }

    private fun saveData() {
        try {
            dataConfig.save(dataFile)
        } catch (e: IOException) {
            logger.warning("Nie udało się zapisać data.yml: ${e.message}")
        }
    }

    private fun connectBot() {
        bot = BotConnection(settings.botSocket, logger, ::handleBotMessage).apply { start() }
    }

    private fun handleBotMessage(message: JsonObject) {
        when (message["type"]?.asString) {
            "discord-chat" -> {
                val author = message["author"]?.asString ?: return
                val text = message["message"]?.asString ?: return
                val linkedPlayer = message["player"]?.takeUnless { it.isJsonNull }?.asString
                handleIncomingDiscordChat(author, text, linkedPlayer)
            }
            "link-event" -> handleLinkEvent(message)
            else -> logger.warning("Nieznana wiadomość od CuboidsBot: ${message["type"]}")
        }
    }

    private fun startBridge() {
        val binding = loadStatusBinding(dataConfig)
        bridge = DiscordBridge(
            initialSettings = settings,
            initialTexts = discordTexts,
            initialBinding = binding,
            logger = logger,
            snapshotProvider = ::requestSnapshot,
            onBindingChanged = ::persistBindingFromSetup,
            onMessageIdChanged = ::persistMessageBindingOnly,
            onChatChannelChanged = ::persistChatChannelFromSetup,
            onDiscordChatMessage = ::handleIncomingDiscordChat,
            links = links,
            onLinkChanged = ::handleLinkChangedOnDiscord,
            onLinkSettingsChanged = ::persistLinkSettings,
        ).apply { start() }
    }

    private fun handleLinkChangedOnDiscord(link: AccountLink, linked: Boolean) {
        runOnMainIfEnabled {
            persistLinks()
            val player = server.getPlayer(link.playerId) ?: return@runOnMainIfEnabled
            sendMessage(player, if (linked) "link-success" else "link-removed-on-discord")
        }
    }

    private fun persistLinks() {
        runOnMainIfEnabled {
            links.save(dataConfig)
            saveData()
        }
    }

    private fun persistLinkSettings(roleIds: List<Long>, syncNickname: Boolean) {
        runOnMainIfEnabled {
            config.set("link.role-ids", roleIds.map(Long::toString))
            config.set("link.role-id", null)
            config.set("link.sync-nickname", syncNickname)
            saveConfig()
            settings = settings.copy(linkRoleIds = roleIds, syncNickname = syncNickname)
        }
    }

    private fun handleIncomingDiscordChat(author: String, message: String, linkedPlayer: String?) {
        runOnMainIfEnabled {
            val authorComponent = discordAuthorComponent(
                author,
                linkedPlayer,
                messages.getString("chat-discord-linked-hover") ?: "<player>",
            )
            val inbound = findDChatInbound(server.servicesManager)
            if (inbound != null) {
                inbound.accept(if (linkedPlayer != null) authorComponent else author, message)
            } else {
                val template = messages.getString("chat-discord-incoming")
                    ?: "<aqua>DC:</aqua> <blue>[</blue><white><author></white><blue>]</blue><gray>:</gray> <white><message></white>"
                val line = renderTemplate(
                    template,
                    messages.getString("prefix") ?: "",
                    mapOf("author" to authorComponent),
                    "message" to message,
                )
                server.sendMessage(line)
            }
        }
    }

    private fun persistBindingFromSetup(channelId: Long?, binding: StatusMessageBinding?) {
        runOnMainIfEnabled {
            config.set("status.channel-id", channelId?.toString() ?: "")
            saveConfig()
            settings = settings.copy(statusChannelId = channelId)
            saveStatusBinding(dataConfig, binding)
            saveData()
        }
    }

    private fun persistChatChannelFromSetup(channelId: Long?) {
        runOnMainIfEnabled {
            config.set("chat.channel-id", channelId?.toString() ?: "")
            saveConfig()
            settings = settings.copy(chatChannelId = channelId)
        }
    }

    private fun persistMessageBindingOnly(binding: StatusMessageBinding?) {
        runOnMainIfEnabled {
            saveStatusBinding(dataConfig, binding)
            saveData()
        }
    }

    private fun runOnMainIfEnabled(action: () -> Unit) {
        if (Bukkit.isPrimaryThread()) {
            action()
            return
        }
        if (!isEnabled) return
        try {
            server.scheduler.runTask(this, Runnable {
                if (isEnabled) action()
            })
        } catch (_: RuntimeException) {
            // Plugin may be disabling concurrently.
        }
    }

    private fun requestSnapshot(): CompletableFuture<ServerSnapshot> {
        if (Bukkit.isPrimaryThread()) {
            return CompletableFuture.completedFuture(captureSnapshot(online = true))
        }
        val future = CompletableFuture<ServerSnapshot>()
        if (!isEnabled) {
            future.completeExceptionally(IllegalStateException("Plugin MkBridge jest wyłączony"))
            return future
        }
        try {
            server.scheduler.runTask(this, Runnable {
                future.complete(captureSnapshot(online = true))
            })
        } catch (e: RuntimeException) {
            future.completeExceptionally(e)
        }
        return future
    }

    private fun resolveStatusWorld(): World? {
        val configured = settings.worldName
        if (configured != null) {
            server.getWorld(configured)?.let { return it }
        }
        return server.worlds.firstOrNull { it.environment == World.Environment.NORMAL }
            ?: server.worlds.firstOrNull()
    }

    private fun captureSnapshot(online: Boolean = true): ServerSnapshot {
        val playerInfos = if (online) {
            server.onlinePlayers
                .map { player ->
                    PlayerInfo(
                        uuid = player.uniqueId,
                        name = player.name,
                        skinUrl = player.playerProfile.textures.skin?.toString(),
                    )
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        } else {
            emptyList()
        }
        val uptimeSeconds = if (online) ManagementFactory.getRuntimeMXBean().uptime / 1_000L else 0L
        val worldTime = resolveStatusWorld()?.let { world ->
            WorldTimeSnapshot(
                timeOfDay = world.time,
                fullTime = world.fullTime,
                gameTime = world.gameTime,
                raining = world.hasStorm(),
                thundering = world.isThundering,
            )
        }
        return ServerSnapshot(
            online = online,
            onlineCount = playerInfos.size,
            maxPlayers = server.maxPlayers,
            serverVersion = formatServerVersion(server.name, server.minecraftVersion, server.version),
            playerNames = playerInfos.map { it.name },
            updatedAt = Instant.now(),
            uptimeSeconds = uptimeSeconds,
            worldTime = worldTime,
            players = playerInfos,
            restart = findMkMaintRestart(server.servicesManager),
            motd = PlainTextComponentSerializer.plainText().serialize(server.motd()),
        )
    }

    private fun scheduleDebouncedUpdate() {
        if (pendingDebounceTask != null) return
        pendingDebounceTask = server.scheduler.runTaskLater(this, Runnable {
            pendingDebounceTask = null
            pushCurrentStatus()
        }, JOIN_QUIT_DEBOUNCE_TICKS)
    }

    private fun schedulePeriodicRefresh() {
        periodicTask?.cancel()
        val intervalTicks = settings.refreshSeconds.toLong() * TICKS_PER_SECOND
        periodicTask = server.scheduler.runTaskTimer(this, Runnable {
            pushCurrentStatus()
        }, intervalTicks, intervalTicks)
    }

    private fun cancelTasks() {
        pendingDebounceTask?.cancel()
        pendingDebounceTask = null
        periodicTask?.cancel()
        periodicTask = null
    }

    private fun pushCurrentStatus() {
        bot?.send(statusMessage(captureSnapshot(online = true)))
    }

    private fun registerCommands(registrar: Commands) {
        registrar.register(
            Commands.literal("mkbridge")
                .requires {
                    it.sender.hasPermission("mkbridge.help") ||
                        it.sender.hasPermission("mkbridge.link") ||
                        it.sender.hasPermission("mkbridge.admin")
                }
                .executes(::handleHelp)
                .then(
                    Commands.literal("help")
                        .requires { it.sender.hasPermission("mkbridge.help") || it.sender.hasPermission("mkbridge.admin") }
                        .executes(::handleHelp)
                )
                .then(
                    Commands.literal("link")
                        .requires { it.sender is Player && it.sender.hasPermission("mkbridge.link") }
                        .executes(::handleLink)
                )
                .then(
                    Commands.literal("unlink")
                        .requires { it.sender is Player && it.sender.hasPermission("mkbridge.link") }
                        .executes(::handleUnlink)
                )
                .then(
                    Commands.literal("status")
                        .requires { it.sender.hasPermission("mkbridge.admin") }
                        .executes(::handleStatus)
                )
                .then(
                    Commands.literal("refresh")
                        .requires { it.sender.hasPermission("mkbridge.admin") }
                        .executes(::handleRefresh)
                )
                .then(
                    Commands.literal("reload")
                        .requires { it.sender.hasPermission("mkbridge.admin") }
                        .executes(::handleReload)
                )
                .build(),
            "Pomoc i zarządzanie mostem MkBridge",
            emptyList(),
        )
    }

    // CuboidsBot keeps the links and answers with a "link-event".
    private fun handleLink(ctx: com.mojang.brigadier.context.CommandContext<io.papermc.paper.command.brigadier.CommandSourceStack>): Int =
        sendLinkRequest(ctx, "link")

    private fun handleUnlink(ctx: com.mojang.brigadier.context.CommandContext<io.papermc.paper.command.brigadier.CommandSourceStack>): Int =
        sendLinkRequest(ctx, "unlink")

    private fun sendLinkRequest(
        ctx: com.mojang.brigadier.context.CommandContext<io.papermc.paper.command.brigadier.CommandSourceStack>,
        type: String,
    ): Int {
        val player = ctx.source.sender as? Player ?: return Command.SINGLE_SUCCESS
        val connection = bot
        if (connection == null || !connection.connected) {
            sendMessage(player, "link-unavailable")
            return Command.SINGLE_SUCCESS
        }
        connection.send(playerMessage(type, player.name, player.uniqueId))
        return Command.SINGLE_SUCCESS
    }

    private fun handleLinkEvent(message: JsonObject) {
        val playerId = runCatching { UUID.fromString(message["uuid"]?.asString) }.getOrNull() ?: return
        val event = message["event"]?.asString ?: return
        runOnMainIfEnabled {
            val player = server.getPlayer(playerId) ?: return@runOnMainIfEnabled
            when (event) {
                "code" -> {
                    val code = message["code"]?.asString ?: return@runOnMainIfEnabled
                    val codeComponent = Component.text(code, NamedTextColor.WHITE, TextDecoration.BOLD)
                        .clickEvent(ClickEvent.copyToClipboard(code))
                    player.sendMessage(
                        renderTemplate(
                            messages.getString("link-code") ?: "<code>",
                            messages.getString("prefix") ?: "",
                            mapOf("code" to codeComponent),
                            "minutes" to (message["minutes"]?.asInt ?: 5).toString(),
                        )
                    )
                }
                "already-linked" -> sendMessage(player, "link-already-linked")
                "linked" -> sendMessage(player, "link-success")
                "unlinked" -> sendMessage(player, "unlink-success")
                "not-linked" -> sendMessage(player, "unlink-not-linked")
                "removed-on-discord" -> sendMessage(player, "link-removed-on-discord")
            }
        }
    }

    private fun handleHelp(ctx: com.mojang.brigadier.context.CommandContext<io.papermc.paper.command.brigadier.CommandSourceStack>): Int {
        val sender = ctx.source.sender
        val lines = buildHelpLines(messages, pluginMeta.version, sender.hasPermission("mkbridge.admin"))
        lines.forEach(sender::sendMessage)
        return Command.SINGLE_SUCCESS
    }

    private fun handleStatus(ctx: com.mojang.brigadier.context.CommandContext<io.papermc.paper.command.brigadier.CommandSourceStack>): Int {
        val sender = ctx.source.sender
        val runtime = bridge?.runtimeStatus()
        val prefix = messages.getString("prefix") ?: ""

        val stateComponent = when (runtime?.state ?: ConnectionState.DISCONNECTED) {
            ConnectionState.CONNECTED -> renderTemplate(
                messages.getString("status-state-connected") ?: "połączono (<tag>)",
                prefix,
                emptyMap(),
                "tag" to (runtime?.botTag ?: "?"),
            )
            ConnectionState.CONNECTING -> renderTemplate(messages.getString("status-state-connecting") ?: "łączenie...", prefix)
            ConnectionState.UNCONFIGURED -> renderTemplate(messages.getString("status-state-unconfigured") ?: "brak tokena", prefix)
            ConnectionState.DISCONNECTED -> renderTemplate(messages.getString("status-state-disconnected") ?: "rozłączono", prefix)
        }
        sender.sendMessage(
            renderTemplate(
                messages.getString("status-bot") ?: "Bot Discord: <state>",
                prefix,
                mapOf("state" to stateComponent),
            )
        )

        val channelId = runtime?.channelId
        if (channelId == null) {
            sendMessage(sender, "status-channel-unset")
        } else {
            val messageText = runtime.messageId?.toString()
                ?: messages.getString("status-message-none")
                ?: "brak"
            sendMessage(sender, "status-channel-set", "channel" to channelId.toString(), "message" to messageText)
        }

        val chatChannelId = runtime?.chatChannelId
        if (chatChannelId == null) {
            sendMessage(sender, "chat-channel-unset")
        } else {
            sendMessage(sender, "chat-channel-set", "channel" to chatChannelId.toString())
        }

        sendMessage(sender, if (dchatSubscription != null) "status-dchat-connected" else "status-dchat-missing")
        return Command.SINGLE_SUCCESS
    }

    private fun handleRefresh(ctx: com.mojang.brigadier.context.CommandContext<io.papermc.paper.command.brigadier.CommandSourceStack>): Int {
        val sender = ctx.source.sender
        val activeBridge = bridge
        val runtime = activeBridge?.runtimeStatus()
        if (activeBridge == null || runtime == null || runtime.state != ConnectionState.CONNECTED) {
            sendMessage(sender, "refresh-not-connected")
            return Command.SINGLE_SUCCESS
        }
        if (runtime.channelId == null) {
            sendMessage(sender, "refresh-no-channel")
            return Command.SINGLE_SUCCESS
        }

        activeBridge.requestPublish(captureSnapshot(online = true))
        sendMessage(sender, "refreshed")
        return Command.SINGLE_SUCCESS
    }

    private fun handleReload(ctx: com.mojang.brigadier.context.CommandContext<io.papermc.paper.command.brigadier.CommandSourceStack>): Int {
        val oldSettings = settings
        reloadConfig()
        settings = loadBridgeSettings(config)
        loadMessages()
        loadData()
        connectDChat()
        schedulePeriodicRefresh()
        if (oldSettings.botSocket != settings.botSocket) {
            bot?.close()
            connectBot()
        }

        val activeBridge = bridge
        val needsRestart = activeBridge == null ||
            !activeBridge.receiveChatEnabled ||
            oldSettings.botToken != settings.botToken ||
            oldSettings.guildId != settings.guildId

        if (needsRestart) {
            activeBridge?.shutdown(offlineSnapshot = null)
            bridge = null
            startBridge()
        } else {
            activeBridge.updateConfig(settings, discordTexts, loadStatusBinding(dataConfig))
            pushCurrentStatus()
        }

        sendMessage(ctx.source.sender, "reloaded")
        return Command.SINGLE_SUCCESS
    }

    private fun sendMessage(sender: CommandSender, key: String, vararg placeholders: Pair<String, String>) {
        val template = messages.getString(key) ?: key
        val prefix = messages.getString("prefix") ?: ""
        sender.sendMessage(renderTemplate(template, prefix, emptyMap(), *placeholders))
    }
}
