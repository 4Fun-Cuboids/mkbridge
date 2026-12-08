package com.mkbridge

import com.mojang.brigadier.Command
import io.papermc.paper.command.brigadier.Commands
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.command.CommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.time.Instant
import java.util.concurrent.CompletableFuture

private val MINI_MESSAGE: MiniMessage = MiniMessage.miniMessage()
private const val JOIN_QUIT_DEBOUNCE_TICKS = 20L
private const val TICKS_PER_SECOND = 20L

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
    val lines = ArrayList<Component>(6)
    lines.add(renderTemplate(messages.getString("help-header") ?: "MkBridge v<version>", prefix, emptyMap(), "version" to version))
    lines.add(renderTemplate(messages.getString("help-divider") ?: "---", prefix))
    lines.add(renderTemplate(messages.getString("help-discord-setup") ?: "[Discord] /mkbridge status setup", prefix))
    if (isAdmin) {
        lines.add(renderTemplate(messages.getString("help-status") ?: "/mkbridge status", prefix))
        lines.add(renderTemplate(messages.getString("help-refresh") ?: "/mkbridge refresh", prefix))
        lines.add(renderTemplate(messages.getString("help-reload") ?: "/mkbridge reload", prefix))
    }
    return lines
}

class MkBridgePlugin : JavaPlugin(), Listener {

    private lateinit var settings: BridgeSettings
    private lateinit var messages: YamlConfiguration
    private lateinit var discordTexts: DiscordTexts
    private lateinit var dataFile: File
    private lateinit var dataConfig: YamlConfiguration
    private var bridge: DiscordBridge? = null

    private var periodicTask: BukkitTask? = null
    private var pendingDebounceTask: BukkitTask? = null

    override fun onEnable() {
        loadSettings()
        loadMessages()
        loadData()
        startBridge()
        schedulePeriodicRefresh()

        server.pluginManager.registerEvents(this, this)
        lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            registerCommands(event.registrar())
        }
    }

    override fun onDisable() {
        cancelTasks()
        val activeBridge = bridge
        bridge = null
        if (activeBridge != null) {
            activeBridge.shutdown(captureSnapshot(online = false))
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerJoin(event: PlayerJoinEvent) {
        scheduleDebouncedUpdate()
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerQuit(event: PlayerQuitEvent) {
        scheduleDebouncedUpdate()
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
    }

    private fun saveData() {
        try {
            dataConfig.save(dataFile)
        } catch (e: IOException) {
            logger.warning("Nie udało się zapisać data.yml: ${e.message}")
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
        ).apply { start() }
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
        val activeBridge = bridge ?: return
        activeBridge.requestPublish(captureSnapshot(online = true))
    }

    private fun registerCommands(registrar: Commands) {
        registrar.register(
            Commands.literal("mkbridge")
                .requires { it.sender.hasPermission("mkbridge.help") || it.sender.hasPermission("mkbridge.admin") }
                .executes(::handleHelp)
                .then(
                    Commands.literal("help")
                        .requires { it.sender.hasPermission("mkbridge.help") || it.sender.hasPermission("mkbridge.admin") }
                        .executes(::handleHelp)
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
        schedulePeriodicRefresh()

        val activeBridge = bridge
        val needsRestart = activeBridge == null ||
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
