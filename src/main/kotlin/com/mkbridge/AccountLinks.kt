package com.mkbridge

import org.bukkit.configuration.ConfigurationSection
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Random
import java.util.UUID

internal val LINK_CODE_TTL: Duration = Duration.ofMinutes(5)
internal const val LINK_CODE_LENGTH = 6

// No 0/O or 1/I, so a code read from the chat is never ambiguous.
private const val LINK_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

data class AccountLink(
    val playerId: UUID,
    val playerName: String,
    val discordId: Long,
    val guildId: Long,
)

sealed interface LinkResult {
    data class Linked(val link: AccountLink) : LinkResult
    data class DiscordAlreadyLinked(val existing: AccountLink) : LinkResult
    data object InvalidCode : LinkResult
}

internal fun normalizeLinkCode(raw: String): String = raw.uppercase().filter(Char::isLetterOrDigit)

// One-to-one Minecraft ↔ Discord links and their short-lived codes.
// Synchronized: codes are issued on the server thread and redeemed on JDA threads.
class AccountLinks(
    private val clock: () -> Instant = Instant::now,
    private val random: Random = SecureRandom(),
) {
    private data class PendingCode(val playerId: UUID, val playerName: String, val expiresAt: Instant)

    private val pendingCodes = HashMap<String, PendingCode>()
    private val byPlayer = HashMap<UUID, AccountLink>()
    private val byDiscord = HashMap<Long, AccountLink>()

    // Issues a fresh code for the player; any earlier code of theirs stops working.
    @Synchronized
    fun issueCode(playerId: UUID, playerName: String): String {
        val now = clock()
        pendingCodes.values.removeIf { it.playerId == playerId || !it.expiresAt.isAfter(now) }
        var code: String
        do {
            code = String(CharArray(LINK_CODE_LENGTH) { LINK_CODE_ALPHABET[random.nextInt(LINK_CODE_ALPHABET.length)] })
        } while (code in pendingCodes)
        pendingCodes[code] = PendingCode(playerId, playerName, now.plus(LINK_CODE_TTL))
        return code
    }

    @Synchronized
    fun redeem(rawCode: String, discordId: Long, guildId: Long): LinkResult {
        byDiscord[discordId]?.let { return LinkResult.DiscordAlreadyLinked(it) }
        val pending = pendingCodes.remove(normalizeLinkCode(rawCode))
        if (pending == null || !pending.expiresAt.isAfter(clock()) || pending.playerId in byPlayer) {
            return LinkResult.InvalidCode
        }
        val link = AccountLink(pending.playerId, pending.playerName, discordId, guildId)
        byPlayer[link.playerId] = link
        byDiscord[link.discordId] = link
        return LinkResult.Linked(link)
    }

    @Synchronized
    fun findByPlayer(playerId: UUID): AccountLink? = byPlayer[playerId]

    @Synchronized
    fun findByDiscord(discordId: Long): AccountLink? = byDiscord[discordId]

    @Synchronized
    fun unlinkPlayer(playerId: UUID): AccountLink? = byPlayer.remove(playerId)?.also { byDiscord.remove(it.discordId) }

    @Synchronized
    fun unlinkDiscord(discordId: Long): AccountLink? = byDiscord.remove(discordId)?.also { byPlayer.remove(it.playerId) }

    // Records a Minecraft name change; returns the updated link only when the name actually changed.
    @Synchronized
    fun updatePlayerName(playerId: UUID, playerName: String): AccountLink? {
        val existing = byPlayer[playerId] ?: return null
        if (existing.playerName == playerName) return null
        val updated = existing.copy(playerName = playerName)
        byPlayer[playerId] = updated
        byDiscord[updated.discordId] = updated
        return updated
    }

    @Synchronized
    fun linksInGuild(guildId: Long): List<AccountLink> = byPlayer.values.filter { it.guildId == guildId }

    @Synchronized
    fun load(data: ConfigurationSection) {
        byPlayer.clear()
        byDiscord.clear()
        val section = data.getConfigurationSection("links") ?: return
        for (key in section.getKeys(false)) {
            val playerId = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
            val name = section.getString("$key.name")?.takeIf { it.isNotBlank() } ?: continue
            val discordId = parseSnowflake(section.get("$key.discord-id")) ?: continue
            val guildId = parseSnowflake(section.get("$key.guild-id")) ?: continue
            if (discordId in byDiscord) continue
            val link = AccountLink(playerId, name, discordId, guildId)
            byPlayer[playerId] = link
            byDiscord[discordId] = link
        }
    }

    @Synchronized
    fun save(data: ConfigurationSection) {
        data.set("links", null)
        for (link in byPlayer.values) {
            val key = "links.${link.playerId}"
            data.set("$key.name", link.playerName)
            data.set("$key.discord-id", link.discordId.toString())
            data.set("$key.guild-id", link.guildId.toString())
        }
    }
}
