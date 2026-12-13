package com.mkbridge

import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.JDABuilder
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import net.dv8tion.jda.api.events.session.ReadyEvent
import net.dv8tion.jda.api.events.session.SessionDisconnectEvent
import net.dv8tion.jda.api.events.session.SessionInvalidateEvent
import net.dv8tion.jda.api.events.session.SessionRecreateEvent
import net.dv8tion.jda.api.events.session.SessionResumeEvent
import net.dv8tion.jda.api.events.session.ShutdownEvent
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.InvalidTokenException
import net.dv8tion.jda.api.exceptions.PermissionException
import net.dv8tion.jda.api.hooks.ListenerAdapter
import net.dv8tion.jda.api.interactions.InteractionContextType
import net.dv8tion.jda.api.interactions.commands.DefaultMemberPermissions
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandGroupData
import net.dv8tion.jda.api.requests.CloseCode
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.utils.FileUpload
import java.time.Duration
import java.time.Instant
import java.util.EnumSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Logger

// Joins lines with newlines, starting a new message whenever the next line would not fit.
internal fun joinChatLines(lines: List<String>, maxLength: Int): List<String> {
    val messages = mutableListOf<String>()
    val current = StringBuilder()
    for (line in lines) {
        if (current.isNotEmpty() && current.length + 1 + line.length > maxLength) {
            messages += current.toString()
            current.clear()
        }
        if (current.isNotEmpty()) current.append('\n')
        current.append(line)
    }
    if (current.isNotEmpty()) messages += current.toString()
    return messages
}

private val REQUIRED_CHANNEL_PERMISSIONS = EnumSet.of(
    Permission.VIEW_CHANNEL,
    Permission.MESSAGE_SEND,
    Permission.MESSAGE_EMBED_LINKS,
)

private val REQUIRED_CHAT_PERMISSIONS = EnumSet.of(
    Permission.VIEW_CHANNEL,
    Permission.MESSAGE_SEND,
)

private val NO_ALLOWED_MENTIONS: Set<Message.MentionType> = emptySet()

private const val SNAPSHOT_TIMEOUT_SECONDS = 5L
private const val SHUTDOWN_EDIT_TIMEOUT_SECONDS = 4L
private const val JDA_SHUTDOWN_TIMEOUT_SECONDS = 3L

internal fun isCleanEmbeddedThumbnail(attachmentsEmpty: Boolean, thumbnailUrl: String?): Boolean =
    attachmentsEmpty && !thumbnailUrl.isNullOrBlank()

enum class ConnectionState {
    UNCONFIGURED,
    CONNECTING,
    CONNECTED,
    DISCONNECTED,
}

data class BridgeRuntimeStatus(
    val state: ConnectionState,
    val botTag: String?,
    val channelId: Long?,
    val messageId: Long?,
    val chatChannelId: Long? = null,
)

class DiscordBridge(
    initialSettings: BridgeSettings,
    initialTexts: DiscordTexts,
    initialBinding: StatusMessageBinding?,
    private val logger: Logger,
    private val snapshotProvider: () -> CompletableFuture<ServerSnapshot>,
    private val onBindingChanged: (channelId: Long?, binding: StatusMessageBinding?) -> Unit,
    private val onMessageIdChanged: (binding: StatusMessageBinding?) -> Unit,
    private val onChatChannelChanged: (channelId: Long?) -> Unit = {},
    private val onDiscordChatMessage: (author: String, message: String, linkedPlayer: String?) -> Unit = { _, _, _ -> },
    private val links: AccountLinks = AccountLinks(),
    private val onLinkChanged: (link: AccountLink, linked: Boolean) -> Unit = { _, _ -> },
    private val onLinkSettingsChanged: (roleIds: List<Long>, syncNickname: Boolean) -> Unit = { _, _ -> },
) {
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "MkBridge-Discord").apply { isDaemon = true }
    }
    private val pendingPublish = AtomicReference<Pair<ServerSnapshot, CompletableFuture<Boolean>>?>(null)

    // Only touched on the executor thread.
    private val chatBuffer = mutableListOf<String>()
    private var chatFlush: ScheduledFuture<*>? = null

    @Volatile
    private var settings: BridgeSettings = initialSettings

    @Volatile
    private var texts: DiscordTexts = initialTexts

    @Volatile
    private var headCache: PlayerHeadCache = PlayerHeadCache(initialSettings.headCacheSize)

    @Volatile
    private var state: ConnectionState = if (initialSettings.hasConfiguredToken) {
        ConnectionState.DISCONNECTED
    } else {
        ConnectionState.UNCONFIGURED
    }

    @Volatile
    private var botTag: String? = null

    @Volatile
    private var currentChannelId: Long? = initialSettings.statusChannelId

    @Volatile
    private var currentMessageId: Long? = initialSettings.statusChannelId?.let { initialBinding.messageIdFor(it) }

    @Volatile
    private var currentChatChannelId: Long? = initialSettings.chatChannelId

    @Volatile
    private var currentLinkRoleIds: List<Long> = initialSettings.linkRoleIds

    @Volatile
    private var currentSyncNickname: Boolean = initialSettings.syncNickname

    @Volatile
    var receiveChatEnabled: Boolean = true
        private set

    @Volatile
    private var jda: JDA? = null

    @Volatile
    private var shuttingDown = false

    private var lastPresenceText: String? = null
    private var lastChannelError: String? = null

    @Volatile
    private var lastChatChannelError: String? = null

    // Serialized on the single-thread executor so thumbnail reuse/upload never races.
    private var lastGridKey: String? = null
    private var lastGridFilename: String? = null
    private var lastGridPngBytes: ByteArray? = null
    private var lastThumbnailUploadedAt: Instant? = null
    private var lastGridHadFallback: Boolean = false
    private var attachmentsKnownEmpty: Boolean = false
    private var canReuseAttachmentWithoutUpload: Boolean = true
    private var warnedMissingAttachFiles: Boolean = false

    fun runtimeStatus(): BridgeRuntimeStatus = BridgeRuntimeStatus(
        state = state,
        botTag = botTag,
        channelId = currentChannelId,
        messageId = currentMessageId,
        chatChannelId = currentChatChannelId,
    )

    fun start() {
        val currentSettings = settings
        if (!currentSettings.hasConfiguredToken) {
            state = ConnectionState.UNCONFIGURED
            logger.warning("Brak tokena bota Discord. Uzupełnij discord.token w plugins/MkBridge/config.yml i wykonaj /mkbridge reload.")
            return
        }
        connectJda(withMessageIntents = true)
    }

    private fun connectJda(withMessageIntents: Boolean) {
        val currentSettings = settings
        receiveChatEnabled = withMessageIntents
        state = ConnectionState.CONNECTING
        executor.execute {
            if (shuttingDown) return@execute
            try {
                val intents = if (withMessageIntents) {
                    EnumSet.of(GatewayIntent.GUILD_MESSAGES, GatewayIntent.MESSAGE_CONTENT)
                } else {
                    EnumSet.noneOf(GatewayIntent::class.java)
                }
                val built = JDABuilder.createLight(currentSettings.botToken, intents)
                    .setEnableShutdownHook(false)
                    .addEventListeners(DiscordListener())
                    .build()
                if (shuttingDown) {
                    built.shutdownNow()
                } else {
                    jda = built
                }
            } catch (_: InvalidTokenException) {
                state = ConnectionState.DISCONNECTED
                logger.warning("Nieprawidłowy token bota Discord w config.yml.")
            } catch (e: Exception) {
                state = ConnectionState.DISCONNECTED
                logger.warning("Nie udało się uruchomić bota Discord: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun updateConfig(newSettings: BridgeSettings, newTexts: DiscordTexts, binding: StatusMessageBinding?) {
        val oldHeadCacheSize = settings.headCacheSize
        settings = newSettings
        texts = newTexts
        if (newSettings.headCacheSize != oldHeadCacheSize) {
            headCache = PlayerHeadCache(newSettings.headCacheSize)
        }
        val channelChanged = newSettings.statusChannelId != currentChannelId
        if (channelChanged) {
            currentChannelId = newSettings.statusChannelId
            currentMessageId = newSettings.statusChannelId?.let { binding.messageIdFor(it) }
            lastChannelError = null
        } else if (currentMessageId == null && currentChannelId != null) {
            currentMessageId = binding.messageIdFor(currentChannelId!!)
        }
        currentLinkRoleIds = newSettings.linkRoleIds
        currentSyncNickname = newSettings.syncNickname
        if (newSettings.chatChannelId != currentChatChannelId) {
            currentChatChannelId = newSettings.chatChannelId
            lastChatChannelError = null
        }
        lastPresenceText = null
        if (channelChanged) {
            executor.execute {
                resetThumbnailState(attachmentsEmpty = false)
                warnedMissingAttachFiles = false
            }
        }
    }

    fun sendChatMessage(content: String) {
        if (shuttingDown || state != ConnectionState.CONNECTED) return
        val groupSeconds = settings.chatGroupSeconds
        if (groupSeconds == 0) {
            postChatMessage(content)
            return
        }
        try {
            executor.execute {
                chatBuffer += content
                if (chatFlush == null) {
                    chatFlush = executor.schedule(::flushChatBuffer, groupSeconds.toLong(), TimeUnit.SECONDS)
                }
            }
        } catch (_: Exception) {
            // Executor already stopped during shutdown.
        }
    }

    private fun flushChatBuffer() {
        chatFlush = null
        for (message in joinChatLines(chatBuffer, Message.MAX_CONTENT_LENGTH)) {
            postChatMessage(message)
        }
        chatBuffer.clear()
    }

    private fun postChatMessage(content: String) {
        if (state != ConnectionState.CONNECTED) return
        val api = jda ?: return
        val channelId = currentChatChannelId ?: return
        val channel = api.getChannelById(GuildMessageChannel::class.java, channelId)
        if (channel == null) {
            warnChatChannelOnce("Nie znaleziono kanału czatu Discord o ID $channelId (sprawdź chat.channel-id lub uprawnienia bota).")
            return
        }
        val missing = missingChatPermissions(channel)
        if (missing.isNotEmpty()) {
            warnChatChannelOnce("Brak uprawnień czatu na kanale #${channel.name}: ${missing.joinToString(", ") { it.getName() }}.")
            return
        }
        try {
            lastChatChannelError = null
            channel.sendMessage(content)
                .setAllowedMentions(NO_ALLOWED_MENTIONS)
                .queue(null) { err ->
                    if (!shuttingDown) {
                        warnChatChannelOnce("Nie udało się wysłać wiadomości czatu na #${channel.name}: ${err.message ?: err.javaClass.simpleName}")
                    }
                }
        } catch (e: Exception) {
            if (!shuttingDown) {
                warnChatChannelOnce("Nie udało się wysłać wiadomości czatu na #${channel.name}: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun revokeLinkPerks(link: AccountLink) {
        runLinkTask { revokeLinkPerksBlocking(link) }
    }

    fun grantLinkPerks(link: AccountLink) {
        runLinkTask { grantLinkPerksBlocking(link) }
    }

    private fun runLinkTask(task: () -> Unit) {
        if (shuttingDown || jda == null) return
        try {
            executor.execute { if (!shuttingDown) task() }
        } catch (_: Exception) {
            // Executor already stopped during shutdown.
        }
    }

    fun requestPublish(snapshot: ServerSnapshot): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        if (shuttingDown || jda == null || state != ConnectionState.CONNECTED) {
            result.complete(false)
            return result
        }
        // While a publish is still queued, a newer snapshot replaces it, so a rate-limited Discord never builds a backlog.
        val replaced = pendingPublish.getAndSet(snapshot to result)
        if (replaced != null) {
            result.thenAccept { replaced.second.complete(it) }
            return result
        }
        try {
            executor.execute {
                val (latest, latestResult) = pendingPublish.getAndSet(null) ?: return@execute
                latestResult.complete(publishSnapshot(latest))
            }
        } catch (_: Exception) {
            pendingPublish.set(null)
            result.complete(false)
        }
        return result
    }

    fun shutdown(offlineSnapshot: ServerSnapshot?) {
        shuttingDown = true
        val activeJda = jda
        val channelId = currentChannelId
        val messageId = currentMessageId

        try {
            // Grouped chat lines must go out before JDA stops.
            executor.submit(::flushChatBuffer).get(SHUTDOWN_EDIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: Exception) {
            // Best-effort; never delay server stop beyond the bounded timeout.
        }

        if (offlineSnapshot != null && activeJda != null && state == ConnectionState.CONNECTED && channelId != null && messageId != null) {
            try {
                val finalEdit = executor.submit<Unit> {
                    editExistingMessageOnly(activeJda, channelId, messageId, offlineSnapshot)
                }
                finalEdit.get(SHUTDOWN_EDIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (_: Exception) {
                // Best-effort offline update; never delay server stop beyond the bounded timeout.
            }
        }

        if (activeJda != null) {
            activeJda.shutdown()
            try {
                if (!activeJda.awaitShutdown(JDA_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    activeJda.shutdownNow()
                }
            } catch (_: InterruptedException) {
                activeJda.shutdownNow()
                Thread.currentThread().interrupt()
            }
            jda = null
        }

        state = if (settings.hasConfiguredToken) ConnectionState.DISCONNECTED else ConnectionState.UNCONFIGURED
        executor.shutdownNow()
    }

    private fun registerSlashCommands(api: JDA) {
        val setupCmd = SubcommandData("setup", "Ustaw kanał embeda ze statusem serwera")
            .addOptions(
                OptionData(OptionType.CHANNEL, "channel", "Docelowy kanał (domyślnie bieżący)", false)
                    .setChannelTypes(ChannelType.TEXT, ChannelType.NEWS)
            )
        val removeCmd = SubcommandData("remove", "Wyłącz i usuń kanał statusu serwera")
        val refreshCmd = SubcommandData("refresh", "Natychmiast odśwież embed statusu serwera")

        val statusGroup = SubcommandGroupData("status", "Konfiguracja i obsługa embeda statusu")
            .addSubcommands(setupCmd, removeCmd, refreshCmd)

        val chatSetupCmd = SubcommandData("setup", "Ustaw kanał Discord do przekazywania czatu z gry")
            .addOptions(
                OptionData(OptionType.CHANNEL, "channel", "Docelowy kanał (domyślnie bieżący)", false)
                    .setChannelTypes(ChannelType.TEXT, ChannelType.NEWS)
            )
        val chatRemoveCmd = SubcommandData("remove", "Wyłącz przekazywanie czatu z gry na Discord")

        val chatGroup = SubcommandGroupData("chat", "Konfiguracja kanału czatu z gry")
            .addSubcommands(chatSetupCmd, chatRemoveCmd)

        val linkRoleCmd = SubcommandData("role", "Dodaj lub usuń rolę nadawaną po połączeniu konta")
            .addOptions(OptionData(OptionType.ROLE, "role", "Rola dla połączonych kont", true))
        val linkNicknameCmd = SubcommandData("nickname", "Włącz lub wyłącz ustawianie pseudonimu na nazwę z gry")
            .addOptions(OptionData(OptionType.BOOLEAN, "enabled", "Czy ustawiać pseudonim", true))

        val linkGroup = SubcommandGroupData("link", "Konfiguracja łączenia kont Minecraft")
            .addSubcommands(linkRoleCmd, linkNicknameCmd)
        val unlinkCmd = SubcommandData("unlink", "Odłącz konto Minecraft wybranego użytkownika")
            .addOptions(OptionData(OptionType.USER, "user", "Użytkownik Discord", true))

        val rootCommand = Commands.slash("mkbridge", "Zarządzanie mostem MkBridge")
            .setContexts(InteractionContextType.GUILD)
            .setDefaultPermissions(DefaultMemberPermissions.enabledFor(Permission.MANAGE_SERVER))
            .addSubcommandGroups(statusGroup, chatGroup, linkGroup)
            .addSubcommands(unlinkCmd)
        val linkCommand = Commands.slash("link", "Połącz konto Discord z kontem Minecraft")
            .setContexts(InteractionContextType.GUILD)
            .addOptions(
                OptionData(OptionType.STRING, "code", "Kod z komendy /mkbridge link w grze", true)
                    .setMaxLength(16)
            )
        val commands = listOf(rootCommand, linkCommand)

        val configuredGuildId = settings.guildId
        if (configuredGuildId != null) {
            val guild = api.getGuildById(configuredGuildId)
            if (guild != null) {
                guild.updateCommands().addCommands(commands).queue(
                    { logger.info("Zarejestrowano komendy slash MkBridge na serwerze Discord (${guild.name}).") },
                    { err -> logger.warning("Nie udało się zarejestrować komend slash na serwerze Discord: ${err.message}") },
                )
                api.updateCommands().queue()
                return
            }
            logger.warning("Nie znaleziono serwera Discord o ID $configuredGuildId, rejestruję komendy globalnie.")
        }

        api.updateCommands().addCommands(commands).queue(
            { logger.info("Zarejestrowano globalne komendy slash MkBridge.") },
            { err -> logger.warning("Nie udało się zarejestrować globalnych komend slash: ${err.message}") },
        )
    }

    private fun publishSnapshot(snapshot: ServerSnapshot): Boolean {
        val api = jda ?: return false
        if (shuttingDown || state != ConnectionState.CONNECTED) return false

        val currentSettings = settings
        val currentTexts = texts
        updatePresenceIfNeeded(api, snapshot, currentSettings, currentTexts)

        val channelId = currentChannelId ?: return true
        val channel = api.getChannelById(GuildMessageChannel::class.java, channelId)
        if (channel == null) {
            warnChannelOnce("Nie znaleziono kanału Discord o ID $channelId (sprawdź status.channel-id lub uprawnienia bota).")
            return false
        }

        val missing = missingPermissions(channel)
        if (missing.isNotEmpty()) {
            warnChannelOnce("Brak uprawnień na kanale #${channel.name}: ${missing.joinToString(", ") { it.getName() }}.")
            return false
        }

        val canAttachFiles = checkAttachFilesPermission(channel, snapshot)
        val existingMessageId = currentMessageId
        if (existingMessageId != null) {
            try {
                editStatusMessage(channel, existingMessageId, snapshot, currentSettings, currentTexts, canAttachFiles)
                lastChannelError = null
                return true
            } catch (e: ErrorResponseException) {
                if (e.errorResponse == ErrorResponse.UNKNOWN_MESSAGE) {
                    currentMessageId = null
                    resetThumbnailState(attachmentsEmpty = true)
                    onMessageIdChanged(null)
                } else {
                    warnChannelOnce("Błąd aktualizacji embeda na #${channel.name}: ${e.meaning}")
                    return false
                }
            } catch (e: PermissionException) {
                warnChannelOnce("Brak uprawnień do edycji embeda na #${channel.name}: ${e.permission.getName()}")
                return false
            } catch (e: Exception) {
                warnChannelOnce("Nie udało się zaktualizować embeda na #${channel.name}: ${e.message ?: e.javaClass.simpleName}")
                return false
            }
        }

        return try {
            val sent = sendStatusMessage(channel, snapshot, currentSettings, currentTexts, canAttachFiles)
            currentMessageId = sent.idLong
            onMessageIdChanged(StatusMessageBinding(channelId, sent.idLong))
            lastChannelError = null
            true
        } catch (e: ErrorResponseException) {
            warnChannelOnce("Błąd wysyłania embeda na #${channel.name}: ${e.meaning}")
            false
        } catch (e: PermissionException) {
            warnChannelOnce("Brak uprawnień do wysłania embeda na #${channel.name}: ${e.permission.getName()}")
            false
        } catch (e: Exception) {
            warnChannelOnce("Nie udało się wysłać embeda na #${channel.name}: ${e.message ?: e.javaClass.simpleName}")
            false
        }
    }

    private fun checkAttachFilesPermission(channel: GuildMessageChannel, snapshot: ServerSnapshot): Boolean {
        val canAttach = channel.guild.selfMember.hasPermission(channel, Permission.MESSAGE_ATTACH_FILES)
        if (canAttach) {
            warnedMissingAttachFiles = false
            return true
        }
        if (snapshot.online && snapshot.players.isNotEmpty() && !warnedMissingAttachFiles) {
            warnedMissingAttachFiles = true
            logger.warning("Brak uprawnienia Attach Files na kanale #${channel.name} — pomijam siatkę głów graczy.")
        }
        return false
    }

    private fun editStatusMessage(
        channel: GuildMessageChannel,
        messageId: Long,
        snapshot: ServerSnapshot,
        currentSettings: BridgeSettings,
        currentTexts: DiscordTexts,
        canAttachFiles: Boolean,
    ) {
        val shouldShowGrid = snapshot.online && snapshot.players.isNotEmpty() && canAttachFiles
        if (!shouldShowGrid) {
            val embed = buildStatusEmbed(snapshot, currentSettings, currentTexts, thumbnailUrl = null)
            val request = channel.editMessageEmbedsById(messageId, embed)
            if (!attachmentsKnownEmpty) {
                request.setAttachments(emptyList())
            }
            val edited = request.complete()
            resetThumbnailState(attachmentsEmpty = edited.attachments.isEmpty())
            return
        }

        val key = gridCacheKey(snapshot.players)
        val now = Instant.now()
        val uploadedAt = lastThumbnailUploadedAt
        val retryFallback = lastGridHadFallback &&
            uploadedAt != null &&
            Duration.between(uploadedAt, now) >= DEFAULT_HEAD_FAILURE_COOLDOWN

        val cachedFilename = lastGridFilename
        val cachedPngBytes = lastGridPngBytes
        if (key == lastGridKey && cachedFilename != null && cachedPngBytes != null && !retryFallback) {
            val embed = buildStatusEmbed(snapshot, currentSettings, currentTexts, thumbnailUrl = "attachment://$cachedFilename")
            if (canReuseAttachmentWithoutUpload) {
                val reusedCleanly = try {
                    val edited = channel.editMessageEmbedsById(messageId, embed).complete()
                    isCleanEmbeddedThumbnail(edited.attachments.isEmpty(), edited.embeds.firstOrNull()?.thumbnail?.url)
                } catch (e: ErrorResponseException) {
                    if (e.errorResponse == ErrorResponse.UNKNOWN_MESSAGE) throw e
                    false
                }
                if (reusedCleanly) return
                canReuseAttachmentWithoutUpload = false
            }

            channel.editMessageEmbedsById(messageId, embed)
                .setFiles(FileUpload.fromData(cachedPngBytes, cachedFilename))
                .complete()
            attachmentsKnownEmpty = false
            lastThumbnailUploadedAt = now
            return
        }

        val rendered = renderHeadGrid(snapshot.players, headCache)
        val filename = "heads-${shortHash(key)}.png"
        val embed = buildStatusEmbed(snapshot, currentSettings, currentTexts, thumbnailUrl = "attachment://$filename")
        channel.editMessageEmbedsById(messageId, embed)
            .setFiles(FileUpload.fromData(rendered.pngBytes, filename))
            .complete()
        recordUploadedThumbnail(key, filename, rendered.pngBytes, rendered.usedFallback, now)
    }

    private fun sendStatusMessage(
        channel: GuildMessageChannel,
        snapshot: ServerSnapshot,
        currentSettings: BridgeSettings,
        currentTexts: DiscordTexts,
        canAttachFiles: Boolean,
    ): Message {
        val shouldShowGrid = snapshot.online && snapshot.players.isNotEmpty() && canAttachFiles
        if (!shouldShowGrid) {
            val embed = buildStatusEmbed(snapshot, currentSettings, currentTexts, thumbnailUrl = null)
            val sent = channel.sendMessageEmbeds(embed).complete()
            resetThumbnailState(attachmentsEmpty = true)
            return sent
        }

        val key = gridCacheKey(snapshot.players)
        val rendered = renderHeadGrid(snapshot.players, headCache)
        val filename = "heads-${shortHash(key)}.png"
        val embed = buildStatusEmbed(snapshot, currentSettings, currentTexts, thumbnailUrl = "attachment://$filename")
        val sent = channel.sendMessageEmbeds(embed)
            .setFiles(FileUpload.fromData(rendered.pngBytes, filename))
            .complete()
        recordUploadedThumbnail(key, filename, rendered.pngBytes, rendered.usedFallback, Instant.now())
        return sent
    }

    private fun recordUploadedThumbnail(
        key: String,
        filename: String,
        pngBytes: ByteArray,
        usedFallback: Boolean,
        uploadedAt: Instant,
    ) {
        lastGridKey = key
        lastGridFilename = filename
        lastGridPngBytes = pngBytes
        lastThumbnailUploadedAt = uploadedAt
        lastGridHadFallback = usedFallback
        attachmentsKnownEmpty = false
    }

    private fun resetThumbnailState(attachmentsEmpty: Boolean) {
        lastGridKey = null
        lastGridFilename = null
        lastGridPngBytes = null
        lastThumbnailUploadedAt = null
        lastGridHadFallback = false
        attachmentsKnownEmpty = attachmentsEmpty
    }

    private fun editExistingMessageOnly(
        api: JDA,
        channelId: Long,
        messageId: Long,
        snapshot: ServerSnapshot,
    ) {
        val channel = api.getChannelById(GuildMessageChannel::class.java, channelId) ?: return
        if (missingPermissions(channel).isNotEmpty()) return
        val embed = buildStatusEmbed(snapshot, settings, texts, thumbnailUrl = null)
        try {
            channel.editMessageEmbedsById(messageId, embed)
                .setAttachments(emptyList())
                .complete()
            resetThumbnailState(attachmentsEmpty = true)
        } catch (_: Exception) {
            // Shutdown must stay fast and never spam errors if Discord is unreachable.
        }
    }

    private fun updatePresenceIfNeeded(
        api: JDA,
        snapshot: ServerSnapshot,
        currentSettings: BridgeSettings,
        currentTexts: DiscordTexts,
    ) {
        if (!currentSettings.updateBotPresence) {
            if (lastPresenceText != null) {
                api.presence.activity = null
                lastPresenceText = null
            }
            return
        }
        if (!snapshot.online) return
        val presenceText = formatBotPresence(snapshot, currentTexts)
        if (presenceText != lastPresenceText) {
            api.presence.activity = Activity.playing(presenceText)
            lastPresenceText = presenceText
        }
    }

    private fun handleSetupCommand(event: SlashCommandInteractionEvent) {
        val currentTexts = texts
        val optionChannel = event.getOption("channel")?.asChannel
        val targetChannel: GuildMessageChannel? = if (optionChannel != null) {
            optionChannel as? GuildMessageChannel
        } else {
            event.channel as? GuildMessageChannel
        }

        if (targetChannel == null || targetChannel.type !in SUPPORTED_TEXT_TYPES) {
            event.hook.editOriginal(currentTexts.cmdSetupInvalidChannel).queue()
            return
        }

        val missing = missingPermissions(targetChannel)
        if (missing.isNotEmpty()) {
            val permsText = missing.joinToString(", ") { it.getName() }
            event.hook.editOriginal(
                formatDiscordTemplate(
                    currentTexts.cmdSetupNoPerms,
                    "channel_id" to targetChannel.id,
                    "permissions" to permsText,
                )
            ).queue()
            return
        }

        val snapshot = captureSnapshotBlocking()
        if (snapshot == null) {
            event.hook.editOriginal(
                formatDiscordTemplate(currentTexts.cmdSetupFailed, "channel_id" to targetChannel.id)
            ).queue()
            return
        }

        executor.execute {
            if (shuttingDown) return@execute
            val api = jda ?: return@execute
            val previousChannelId = currentChannelId
            val previousMessageId = currentMessageId

            try {
                resetThumbnailState(attachmentsEmpty = true)
                warnedMissingAttachFiles = false
                val canAttachFiles = checkAttachFilesPermission(targetChannel, snapshot)
                val sent = sendStatusMessage(targetChannel, snapshot, settings, texts, canAttachFiles)
                val newBinding = StatusMessageBinding(targetChannel.idLong, sent.idLong)

                if (previousChannelId != null && previousMessageId != null) {
                    deleteMessageQuietly(api, previousChannelId, previousMessageId)
                }

                currentChannelId = targetChannel.idLong
                currentMessageId = sent.idLong
                lastChannelError = null
                onBindingChanged(targetChannel.idLong, newBinding)
                updatePresenceIfNeeded(api, snapshot, settings, texts)

                event.hook.editOriginal(
                    formatDiscordTemplate(texts.cmdSetupSuccess, "channel_id" to targetChannel.id)
                ).queue()
            } catch (e: Exception) {
                logger.warning("Nie udało się ustawić kanału statusu #${targetChannel.name}: ${e.message ?: e.javaClass.simpleName}")
                event.hook.editOriginal(
                    formatDiscordTemplate(texts.cmdSetupFailed, "channel_id" to targetChannel.id)
                ).queue()
            }
        }
    }

    private fun handleRemoveCommand(event: SlashCommandInteractionEvent) {
        val existingChannelId = currentChannelId
        if (existingChannelId == null) {
            event.hook.editOriginal(texts.cmdRemoveNotSet).queue()
            return
        }

        executor.execute {
            val api = jda
            val existingMessageId = currentMessageId
            if (api != null && existingMessageId != null) {
                deleteMessageQuietly(api, existingChannelId, existingMessageId)
            }
            currentChannelId = null
            currentMessageId = null
            lastChannelError = null
            resetThumbnailState(attachmentsEmpty = true)
            onBindingChanged(null, null)
            event.hook.editOriginal(texts.cmdRemoveSuccess).queue()
        }
    }

    private fun handleRefreshCommand(event: SlashCommandInteractionEvent) {
        if (currentChannelId == null) {
            event.hook.editOriginal(texts.cmdRefreshNotSet).queue()
            return
        }

        val snapshot = captureSnapshotBlocking()
        if (snapshot == null) {
            event.hook.editOriginal(texts.cmdRefreshFailed).queue()
            return
        }

        executor.execute {
            val ok = publishSnapshot(snapshot)
            val reply = if (ok) texts.cmdRefreshSuccess else texts.cmdRefreshFailed
            event.hook.editOriginal(reply).queue()
        }
    }

    private fun handleChatSetupCommand(event: SlashCommandInteractionEvent) {
        val currentTexts = texts
        val optionChannel = event.getOption("channel")?.asChannel
        val targetChannel: GuildMessageChannel? = if (optionChannel != null) {
            optionChannel as? GuildMessageChannel
        } else {
            event.channel as? GuildMessageChannel
        }

        if (targetChannel == null || targetChannel.type !in SUPPORTED_TEXT_TYPES) {
            event.hook.editOriginal(currentTexts.cmdChatSetupInvalidChannel).queue()
            return
        }

        val missing = missingChatPermissions(targetChannel)
        if (missing.isNotEmpty()) {
            val permsText = missing.joinToString(", ") { it.getName() }
            event.hook.editOriginal(
                formatDiscordTemplate(
                    currentTexts.cmdSetupNoPerms,
                    "channel_id" to targetChannel.id,
                    "permissions" to permsText,
                )
            ).queue()
            return
        }

        currentChatChannelId = targetChannel.idLong
        lastChatChannelError = null
        onChatChannelChanged(targetChannel.idLong)
        event.hook.editOriginal(
            formatDiscordTemplate(currentTexts.cmdChatSetupSuccess, "channel_id" to targetChannel.id)
        ).queue()
    }

    private fun handleChatRemoveCommand(event: SlashCommandInteractionEvent) {
        if (currentChatChannelId == null) {
            event.hook.editOriginal(texts.cmdChatRemoveNotSet).queue()
            return
        }
        currentChatChannelId = null
        lastChatChannelError = null
        onChatChannelChanged(null)
        event.hook.editOriginal(texts.cmdChatRemoveSuccess).queue()
    }

    private fun handleLinkCommand(event: SlashCommandInteractionEvent) {
        val guild = event.guild ?: return
        val code = event.getOption("code")?.asString.orEmpty()
        val currentTexts = texts
        when (val result = links.redeem(code, event.user.idLong, guild.idLong)) {
            LinkResult.InvalidCode -> event.hook.editOriginal(currentTexts.linkInvalidCode).queue()
            is LinkResult.DiscordAlreadyLinked -> event.hook.editOriginal(
                formatDiscordTemplate(currentTexts.linkAlreadyLinked, "player" to result.existing.playerName)
            ).queue()
            is LinkResult.Linked -> {
                onLinkChanged(result.link, true)
                executor.execute {
                    val warnings = grantLinkPerksBlocking(result.link)
                    val reply = formatDiscordTemplate(currentTexts.linkSuccess, "player" to result.link.playerName)
                    event.hook.editOriginal((listOf(reply) + warnings).joinToString("\n")).queue()
                }
            }
        }
    }

    private fun handleUnlinkCommand(event: SlashCommandInteractionEvent) {
        val discordId = event.getOption("user")?.asUser?.idLong ?: return
        val currentTexts = texts
        val link = links.unlinkDiscord(discordId)
        if (link == null) {
            event.hook.editOriginal(
                formatDiscordTemplate(currentTexts.cmdUnlinkNotLinked, "user_id" to discordId.toString())
            ).queue()
            return
        }
        onLinkChanged(link, false)
        executor.execute {
            revokeLinkPerksBlocking(link)
            event.hook.editOriginal(
                formatDiscordTemplate(
                    currentTexts.cmdUnlinkSuccess,
                    "user_id" to discordId.toString(),
                    "player" to link.playerName,
                )
            ).queue()
        }
    }

    // Toggles the role: adds it to the link roles, or removes it when it is already one of them.
    private fun handleLinkRoleCommand(event: SlashCommandInteractionEvent) {
        val guild = event.guild ?: return
        val role = event.getOption("role")?.asRole ?: return
        val currentTexts = texts
        val adding = role.idLong !in currentLinkRoleIds
        if (adding && !canAssignRole(guild, role.idLong)) {
            event.hook.editOriginal(formatDiscordTemplate(currentTexts.cmdLinkRoleUnmanageable, "role_id" to role.id)).queue()
            return
        }
        val roleIds = if (adding) currentLinkRoleIds + role.idLong else currentLinkRoleIds - role.idLong
        currentLinkRoleIds = roleIds
        onLinkSettingsChanged(roleIds, currentSyncNickname)
        val rolesText = roleIds.joinToString(" ") { "<@&$it>" }.ifEmpty { currentTexts.valueUnavailable }
        val template = if (adding) currentTexts.cmdLinkRoleAdded else currentTexts.cmdLinkRoleRemoved
        event.hook.editOriginal(formatDiscordTemplate(template, "role_id" to role.id, "roles" to rolesText)).queue()
        executor.execute { updateLinkedMembersRole(guild, role.idLong, adding) }
    }

    private fun handleLinkNicknameCommand(event: SlashCommandInteractionEvent) {
        val enabled = event.getOption("enabled")?.asBoolean ?: return
        currentSyncNickname = enabled
        onLinkSettingsChanged(currentLinkRoleIds, enabled)
        event.hook.editOriginal(if (enabled) texts.cmdLinkNicknameOn else texts.cmdLinkNicknameOff).queue()
    }

    // Moves already linked members from the old link role to the new one, so a role change applies to everyone.
    private fun updateLinkedMembersRole(guild: Guild, roleId: Long, add: Boolean) {
        if (!canAssignRole(guild, roleId)) return
        val role = guild.getRoleById(roleId) ?: return
        for (link in links.linksInGuild(guild.idLong)) {
            if (shuttingDown) return
            val member = retrieveMember(guild, link.discordId) ?: continue
            try {
                if (add) {
                    guild.addRoleToMember(member, role).complete()
                } else {
                    guild.removeRoleFromMember(member, role).complete()
                }
            } catch (e: Exception) {
                logger.warning("Nie udało się zmienić roli połączonego konta ${link.playerName}: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    // Gives the member the link role and Minecraft nickname; returns Discord-facing warnings for what failed.
    private fun grantLinkPerksBlocking(link: AccountLink): List<String> {
        val guild = jda?.getGuildById(link.guildId) ?: return emptyList()
        val member = retrieveMember(guild, link.discordId) ?: return emptyList()
        val warnings = ArrayList<String>()
        for (roleId in currentLinkRoleIds) {
            val role = guild.getRoleById(roleId)
            val granted = role != null && canAssignRole(guild, roleId) && runCatching {
                guild.addRoleToMember(member, role).complete()
            }.isSuccess
            if (!granted) warnings += formatDiscordTemplate(texts.linkRoleFailed, "role_id" to roleId.toString())
        }
        if (currentSyncNickname && member.nickname != link.playerName) {
            val renamed = canRename(guild, member) && runCatching {
                guild.modifyNickname(member, link.playerName).complete()
            }.isSuccess
            if (!renamed) warnings += texts.linkNicknameFailed
        }
        return warnings
    }

    private fun revokeLinkPerksBlocking(link: AccountLink) {
        val guild = jda?.getGuildById(link.guildId)
        val member = guild?.let { retrieveMember(it, link.discordId) }
        if (guild == null || member == null) {
            logger.warning("Nie znaleziono konta Discord ${link.discordId} (${link.playerName}) na serwerze ${link.guildId}, role nie zostały odebrane.")
            return
        }
        try {
            for (roleId in currentLinkRoleIds) {
                val role = guild.getRoleById(roleId) ?: continue
                if (!canAssignRole(guild, roleId)) {
                    logger.warning("Bot nie może odebrać roli ${role.name} kontu ${link.playerName} (brak Zarządzania rolami lub rola bota jest niżej).")
                    continue
                }
                guild.removeRoleFromMember(member, role).complete()
            }
            // Only clear a nickname we set; a nickname the member picked later stays.
            if (member.nickname == link.playerName && canRename(guild, member)) {
                guild.modifyNickname(member, null).complete()
            }
        } catch (e: Exception) {
            logger.warning("Nie udało się cofnąć roli lub pseudonimu konta ${link.playerName}: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun retrieveMember(guild: Guild, discordId: Long): Member? = try {
        guild.retrieveMemberById(discordId).complete()
    } catch (_: Exception) {
        null // The member left the server.
    }

    private fun canAssignRole(guild: Guild, roleId: Long): Boolean {
        val role = guild.getRoleById(roleId) ?: return false
        val self = guild.selfMember
        return !role.isPublicRole && !role.isManaged &&
            self.hasPermission(Permission.MANAGE_ROLES) && self.canInteract(role)
    }

    private fun canRename(guild: Guild, member: Member): Boolean {
        val self = guild.selfMember
        return self.hasPermission(Permission.NICKNAME_MANAGE) && self.canInteract(member)
    }

    private fun captureSnapshotBlocking(): ServerSnapshot? = try {
        snapshotProvider().get(SNAPSHOT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    } catch (_: Exception) {
        null
    }

    private fun deleteMessageQuietly(api: JDA, channelId: Long, messageId: Long) {
        try {
            val oldChannel = api.getChannelById(GuildMessageChannel::class.java, channelId) ?: return
            oldChannel.deleteMessageById(messageId).complete()
        } catch (_: Exception) {
            // Message may already be deleted or in a channel the bot no longer sees.
        }
    }

    private fun missingPermissions(channel: GuildMessageChannel): List<Permission> {
        val selfMember = channel.guild.selfMember
        return REQUIRED_CHANNEL_PERMISSIONS.filter { !selfMember.hasPermission(channel, it) }
    }

    private fun missingChatPermissions(channel: GuildMessageChannel): List<Permission> {
        val selfMember = channel.guild.selfMember
        return REQUIRED_CHAT_PERMISSIONS.filter { !selfMember.hasPermission(channel, it) }
    }

    private fun warnChannelOnce(message: String) {
        if (message != lastChannelError) {
            lastChannelError = message
            logger.warning(message)
        }
    }

    private fun warnChatChannelOnce(message: String) {
        if (message != lastChatChannelError) {
            lastChatChannelError = message
            logger.warning(message)
        }
    }

    private inner class DiscordListener : ListenerAdapter() {

        override fun onReady(event: ReadyEvent) {
            val selfUser = event.jda.selfUser
            botTag = if (selfUser.discriminator == "0000") "@${selfUser.name}" else selfUser.asTag
            state = ConnectionState.CONNECTED
            logger.info("Połączono z Discordem jako $botTag.")

            registerSlashCommands(event.jda)
            snapshotProvider().thenAccept { snapshot ->
                requestPublish(snapshot)
            }
        }

        override fun onSessionResume(event: SessionResumeEvent) {
            state = ConnectionState.CONNECTED
        }

        override fun onSessionRecreate(event: SessionRecreateEvent) {
            state = ConnectionState.CONNECTED
        }

        override fun onSessionDisconnect(event: SessionDisconnectEvent) {
            if (!shuttingDown) {
                state = ConnectionState.CONNECTING
            }
        }

        override fun onSessionInvalidate(event: SessionInvalidateEvent) {
            if (!shuttingDown) {
                state = ConnectionState.CONNECTING
            }
        }

        override fun onShutdown(event: ShutdownEvent) {
            if (!shuttingDown && receiveChatEnabled && event.closeCode == CloseCode.DISALLOWED_INTENTS) {
                logger.warning("Brak włączonego 'Message Content Intent' w Discord Developer Portal (zakładka Bot) — odbieranie wiadomości z Discorda jest wyłączone. Włącz ten intent i wykonaj /mkbridge reload.")
                connectJda(withMessageIntents = false)
                return
            }
            if (event.jda === jda) {
                state = if (settings.hasConfiguredToken) ConnectionState.DISCONNECTED else ConnectionState.UNCONFIGURED
            }
        }

        override fun onMessageReceived(event: MessageReceivedEvent) {
            if (shuttingDown || event.author.isBot || event.isWebhookMessage || event.message.type.isSystem) return
            val targetChannelId = currentChatChannelId ?: return
            if (event.channel.idLong != targetChannelId) return

            val author = sanitizeIncomingAuthor(event.member?.effectiveName ?: event.author.effectiveName)
            val attachments = event.message.attachments.mapNotNull { it.fileName.takeIf(String::isNotBlank) }
            val text = formatIncomingDiscordMessage(event.message.contentDisplay, attachments) ?: return
            onDiscordChatMessage(author, text, links.findByDiscord(event.author.idLong)?.playerName)
        }

        override fun onSlashCommandInteraction(event: SlashCommandInteractionEvent) {
            if (event.name == "link") {
                event.deferReply(true).queue(
                    { handleLinkCommand(event) },
                    { err -> logger.warning("Nie udało się odpowiedzieć na interakcję Discord: ${err.message}") },
                )
                return
            }
            if (event.name != "mkbridge") return
            val group = event.subcommandGroup
            val isUnlink = group == null && event.subcommandName == "unlink"
            if (group != "status" && group != "chat" && group != "link" && !isUnlink) return

            event.deferReply(true).queue(
                {
                    when (group) {
                        null -> handleUnlinkCommand(event)
                        "link" -> when (event.subcommandName) {
                            "role" -> handleLinkRoleCommand(event)
                            "nickname" -> handleLinkNicknameCommand(event)
                        }
                        "status" -> when (event.subcommandName) {
                            "setup" -> handleSetupCommand(event)
                            "remove" -> handleRemoveCommand(event)
                            "refresh" -> handleRefreshCommand(event)
                        }
                        "chat" -> when (event.subcommandName) {
                            "setup" -> handleChatSetupCommand(event)
                            "remove" -> handleChatRemoveCommand(event)
                        }
                    }
                },
                { err -> logger.warning("Nie udało się odpowiedzieć na interakcję Discord: ${err.message}") },
            )
        }
    }

    companion object {
        private val SUPPORTED_TEXT_TYPES = EnumSet.of(
            ChannelType.TEXT,
            ChannelType.NEWS,
            ChannelType.GUILD_PUBLIC_THREAD,
            ChannelType.GUILD_NEWS_THREAD,
            ChannelType.GUILD_PRIVATE_THREAD,
        )
    }
}
