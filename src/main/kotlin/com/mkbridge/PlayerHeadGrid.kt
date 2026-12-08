package com.mkbridge

import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.imageio.ImageIO

internal const val GRID_CANVAS_SIZE = 256
internal const val GRID_GAP = 8
internal const val MAX_GRID_SIDE = 4
internal const val MAX_GRID_SLOTS = MAX_GRID_SIDE * MAX_GRID_SIDE
internal val DEFAULT_HEAD_FAILURE_COOLDOWN: Duration = Duration.ofSeconds(60)

private const val HEAD_SIZE = 8
private val HTTP_TIMEOUT: Duration = Duration.ofSeconds(3)
private val SAFE_NAME_REGEX = Regex("^[A-Za-z0-9_]{1,32}$")
private val OVERFLOW_BADGE_BG = Color(0x2B, 0x2D, 0x31)
private val OVERFLOW_BADGE_BORDER = Color(0x58, 0x65, 0xF2)

private val SHARED_HTTP_CLIENT: HttpClient by lazy {
    HttpClient.newBuilder()
        .connectTimeout(HTTP_TIMEOUT)
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
}

data class PlayerInfo(
    val uuid: UUID,
    val name: String,
    val skinUrl: String? = null,
) {
    val headCacheKey: String
        get() = if (!skinUrl.isNullOrBlank()) "skin:$skinUrl" else "player:$uuid"
}

data class HeadLookupResult(
    val image: BufferedImage,
    val isFallback: Boolean,
)

data class RenderedHeadGrid(
    val pngBytes: ByteArray,
    val usedFallback: Boolean,
)

class PlayerHeadCache(
    maxEntries: Int = DEFAULT_HEAD_CACHE_SIZE,
    private val failureCooldown: Duration = DEFAULT_HEAD_FAILURE_COOLDOWN,
    private val clock: () -> Instant = Instant::now,
    private val fetcher: (PlayerInfo) -> BufferedImage? = ::fetchPlayerHeadFromNetwork,
) {
    private val capacity = maxEntries.coerceAtLeast(1)
    private val lock = Any()
    private val cache = object : LinkedHashMap<String, BufferedImage>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BufferedImage>?): Boolean =
            size > capacity
    }
    private val failedUntil = HashMap<String, Instant>()

    fun size(): Int = synchronized(lock) { cache.size }

    fun getOrFetch(player: PlayerInfo): HeadLookupResult {
        val key = player.headCacheKey
        val now = clock()

        synchronized(lock) {
            cache[key]?.let { return HeadLookupResult(it, isFallback = false) }
            val blockedUntil = failedUntil[key]
            if (blockedUntil != null) {
                if (blockedUntil.isAfter(now)) {
                    return HeadLookupResult(createFallbackHead(key), isFallback = true)
                }
                failedUntil.remove(key)
            }
        }

        val fetched = try {
            fetcher(player)
        } catch (_: Exception) {
            null
        }

        synchronized(lock) {
            cache[key]?.let { return HeadLookupResult(it, isFallback = false) }
            if (fetched != null) {
                cache[key] = fetched
                failedUntil.remove(key)
                return HeadLookupResult(fetched, isFallback = false)
            }
            if (failedUntil.size >= capacity * 2) {
                val afterFetch = clock()
                failedUntil.entries.removeIf { !it.value.isAfter(afterFetch) }
                if (failedUntil.size >= capacity * 2) {
                    failedUntil.clear()
                }
            }
            failedUntil[key] = clock().plus(failureCooldown)
            return HeadLookupResult(createFallbackHead(key), isFallback = true)
        }
    }
}

internal fun fetchPlayerHeadFromNetwork(player: PlayerInfo): BufferedImage? {
    val rawSkinUrl = player.skinUrl?.trim()?.takeIf { it.isNotEmpty() }
    if (rawSkinUrl != null) {
        val normalizedUrl = if (rawSkinUrl.startsWith("http://textures.minecraft.net/")) {
            "https://" + rawSkinUrl.removePrefix("http://")
        } else {
            rawSkinUrl
        }
        return downloadImage(normalizedUrl)?.let(::extractHeadFromSkin)
    }

    val safeName = player.name.trim().takeIf { SAFE_NAME_REGEX.matches(it) } ?: return null
    return downloadImage("https://mc-heads.net/avatar/$safeName/64")
}

private fun downloadImage(url: String): BufferedImage? {
    val uri = try {
        URI.create(url)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null

    return try {
        val request = HttpRequest.newBuilder(uri)
            .timeout(HTTP_TIMEOUT)
            .header("User-Agent", "MkBridge/1.0")
            .GET()
            .build()
        val response = SHARED_HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray())
        if (response.statusCode() !in 200..299) return null
        ByteArrayInputStream(response.body()).use { ImageIO.read(it) }
    } catch (_: Exception) {
        null
    }
}

internal fun extractHeadFromSkin(skin: BufferedImage): BufferedImage {
    val head = BufferedImage(HEAD_SIZE, HEAD_SIZE, BufferedImage.TYPE_INT_ARGB)
    val g = head.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
        if (skin.width >= 16 && skin.height >= 16) {
            g.drawImage(skin, 0, 0, HEAD_SIZE, HEAD_SIZE, 8, 8, 16, 16, null)
        } else {
            g.drawImage(skin, 0, 0, HEAD_SIZE, HEAD_SIZE, null)
        }
        if (skin.width >= 64 && skin.height >= 32 && skin.colorModel.hasAlpha()) {
            g.composite = AlphaComposite.SrcOver
            g.drawImage(skin, 0, 0, HEAD_SIZE, HEAD_SIZE, 40, 8, 48, 16, null)
        }
    } finally {
        g.dispose()
    }
    return head
}

internal fun createFallbackHead(seed: String): BufferedImage {
    val hash = seed.hashCode()
    val hue = ((hash and 0xFF) / 255.0f)
    val base = Color.getHSBColor(hue, 0.45f, 0.72f)
    val hair = base.darker()
    val eye = Color(0x1E, 0x1F, 0x22)

    val head = BufferedImage(HEAD_SIZE, HEAD_SIZE, BufferedImage.TYPE_INT_ARGB)
    val g = head.createGraphics()
    try {
        g.color = base
        g.fillRect(0, 0, HEAD_SIZE, HEAD_SIZE)
        g.color = hair
        g.fillRect(0, 0, HEAD_SIZE, 2)
        g.color = eye
        g.fillRect(1, 4, 2, 1)
        g.fillRect(5, 4, 2, 1)
    } finally {
        g.dispose()
    }
    return head
}

internal fun gridSideForCount(playerCount: Int): Int = when {
    playerCount <= 1 -> 1
    playerCount <= 4 -> 2
    playerCount <= 9 -> 3
    else -> MAX_GRID_SIDE
}

internal fun renderHeadGridImage(heads: List<BufferedImage>, totalPlayers: Int): BufferedImage {
    val canvas = BufferedImage(GRID_CANVAS_SIZE, GRID_CANVAS_SIZE, BufferedImage.TYPE_INT_ARGB)
    val g = canvas.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

        val side = gridSideForCount(totalPlayers)
        val (cell, gap, offset) = when (side) {
            1 -> Triple(GRID_CANVAS_SIZE, 0, 0)
            2 -> Triple(120, GRID_GAP, 4)
            3 -> Triple(80, GRID_GAP, 0)
            else -> Triple(56, GRID_GAP, 4)
        }

        val hasOverflow = totalPlayers > MAX_GRID_SLOTS
        val visibleLimit = if (hasOverflow) MAX_GRID_SLOTS - 1 else MAX_GRID_SLOTS
        val visibleHeads = heads.take(visibleLimit)

        visibleHeads.forEachIndexed { index, head ->
            val col = index % side
            val row = index / side
            val x = offset + col * (cell + gap)
            val y = offset + row * (cell + gap)
            g.drawImage(head, x, y, cell, cell, null)
        }

        if (hasOverflow) {
            val slotIndex = MAX_GRID_SLOTS - 1
            val col = slotIndex % side
            val row = slotIndex / side
            val x = offset + col * (cell + gap)
            val y = offset + row * (cell + gap)
            drawOverflowBadge(g, x, y, cell, totalPlayers - visibleLimit)
        }
    } finally {
        g.dispose()
    }
    return canvas
}

private fun drawOverflowBadge(g: Graphics2D, x: Int, y: Int, size: Int, overflowCount: Int) {
    g.color = OVERFLOW_BADGE_BG
    g.fillRoundRect(x, y, size, size, 10, 10)
    g.color = OVERFLOW_BADGE_BORDER
    g.stroke = BasicStroke(2f)
    g.drawRoundRect(x + 1, y + 1, size - 2, size - 2, 10, 10)

    val label = "+$overflowCount"
    val drawnText = runCatching {
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        val fontSize = if (label.length >= 4) 14 else 18
        g.font = Font(Font.SANS_SERIF, Font.BOLD, fontSize)
        val fm = g.fontMetrics
        val textX = x + (size - fm.stringWidth(label)) / 2
        val textY = y + ((size - fm.height) / 2) + fm.ascent
        g.color = Color.WHITE
        g.drawString(label, textX, textY)
    }.isSuccess

    if (!drawnText) {
        // Fallback pixel '+' if the host OS has no fonts installed at all.
        g.color = Color.WHITE
        val thickness = maxOf(4, size / 8)
        val span = size / 2
        val cx = x + size / 2
        val cy = y + size / 2
        g.fillRect(cx - span / 2, cy - thickness / 2, span, thickness)
        g.fillRect(cx - thickness / 2, cy - span / 2, thickness, span)
    }
}

internal fun encodePng(image: BufferedImage): ByteArray {
    val out = ByteArrayOutputStream()
    ImageIO.write(image, "png", out)
    return out.toByteArray()
}

internal fun renderHeadGrid(players: List<PlayerInfo>, cache: PlayerHeadCache): RenderedHeadGrid {
    val visibleLimit = if (players.size > MAX_GRID_SLOTS) MAX_GRID_SLOTS - 1 else MAX_GRID_SLOTS
    val visiblePlayers = players.take(visibleLimit)
    var usedFallback = false
    val heads = visiblePlayers.map { player ->
        val result = cache.getOrFetch(player)
        if (result.isFallback) usedFallback = true
        result.image
    }
    val gridImage = renderHeadGridImage(heads, players.size)
    return RenderedHeadGrid(encodePng(gridImage), usedFallback)
}

internal fun gridCacheKey(players: List<PlayerInfo>): String {
    val visibleLimit = if (players.size > MAX_GRID_SLOTS) MAX_GRID_SLOTS - 1 else MAX_GRID_SLOTS
    val visiblePart = players.take(visibleLimit).joinToString("|") { it.headCacheKey }
    return "${players.size}:$visiblePart"
}

internal fun shortHash(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    return digest.take(4).joinToString("") { "%02x".format(it) }
}
