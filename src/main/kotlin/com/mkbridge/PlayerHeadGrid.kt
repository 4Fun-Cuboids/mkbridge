package com.mkbridge

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

internal const val GRID_CANVAS_SIZE = 256
internal const val GRID_LINE_WIDTH = 2
internal const val MAX_GRID_SIDE = 8
internal const val MAX_GRID_SLOTS = MAX_GRID_SIDE * MAX_GRID_SIDE
internal const val GRID_EMPTY_CELL_BG = 0x1A000000
internal const val GRID_LINE_COLOR = 0x5980848E
internal val DEFAULT_HEAD_FAILURE_COOLDOWN: Duration = Duration.ofSeconds(60)

private const val HEAD_SIZE = 8
private val HTTP_TIMEOUT: Duration = Duration.ofSeconds(3)
private val SAFE_NAME_REGEX = Regex("^[A-Za-z0-9_]{1,32}$")
private const val OVERFLOW_BADGE_BG = 0xFF2B2D31.toInt()
private const val OVERFLOW_BADGE_BORDER = 0xFF5865F2.toInt()
private const val WHITE_ARGB = 0xFFFFFFFF.toInt()

// 3x5 bitmap pixel glyphs (each row is 3 bits MSB-left) to render "+N" without java.awt fonts.
private val PIXEL_GLYPHS: Map<Char, IntArray> = mapOf(
    '+' to intArrayOf(0b000, 0b010, 0b111, 0b010, 0b000),
    '0' to intArrayOf(0b111, 0b101, 0b101, 0b101, 0b111),
    '1' to intArrayOf(0b010, 0b110, 0b010, 0b010, 0b111),
    '2' to intArrayOf(0b111, 0b001, 0b111, 0b100, 0b111),
    '3' to intArrayOf(0b111, 0b001, 0b111, 0b001, 0b111),
    '4' to intArrayOf(0b101, 0b101, 0b111, 0b001, 0b001),
    '5' to intArrayOf(0b111, 0b100, 0b111, 0b001, 0b111),
    '6' to intArrayOf(0b111, 0b100, 0b111, 0b101, 0b111),
    '7' to intArrayOf(0b111, 0b001, 0b001, 0b001, 0b001),
    '8' to intArrayOf(0b111, 0b101, 0b111, 0b101, 0b111),
    '9' to intArrayOf(0b111, 0b101, 0b111, 0b001, 0b111),
)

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
    val image: PixelImage,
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
    private val fetcher: (PlayerInfo) -> PixelImage? = ::fetchPlayerHeadFromNetwork,
) {
    private val capacity = maxEntries.coerceAtLeast(1)
    private val lock = Any()
    private val cache = object : LinkedHashMap<String, PixelImage>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PixelImage>?): Boolean =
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

internal fun fetchPlayerHeadFromNetwork(player: PlayerInfo): PixelImage? {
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

private fun downloadImage(url: String): PixelImage? {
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
        decodePng(response.body())
    } catch (_: Exception) {
        null
    }
}

internal fun extractHeadFromSkin(skin: PixelImage): PixelImage {
    val head = PixelImage(HEAD_SIZE, HEAD_SIZE, hasAlpha = true)
    if (skin.width >= 16 && skin.height >= 16) {
        head.blitNearest(skin, dstX = 0, dstY = 0, dstW = HEAD_SIZE, dstH = HEAD_SIZE, srcX = 8, srcY = 8, srcW = 8, srcH = 8)
    } else {
        head.blitNearest(skin, dstX = 0, dstY = 0, dstW = HEAD_SIZE, dstH = HEAD_SIZE)
    }
    if (skin.width >= 64 && skin.height >= 32 && skin.hasAlpha) {
        head.blitNearest(
            skin,
            dstX = 0,
            dstY = 0,
            dstW = HEAD_SIZE,
            dstH = HEAD_SIZE,
            srcX = 40,
            srcY = 8,
            srcW = 8,
            srcH = 8,
            alphaBlend = true,
        )
    }
    return head
}

internal fun createFallbackHead(seed: String): PixelImage {
    val hue = (seed.hashCode() and 0xFF) / 255.0f
    val base = hsvToArgb(hue, 0.45f, 0.72f)
    val hair = hsvToArgb(hue, 0.50f, 0.50f)
    val eye = 0xFF1E1F22.toInt()

    return PixelImage(HEAD_SIZE, HEAD_SIZE, hasAlpha = true).apply {
        fillRect(0, 0, HEAD_SIZE, HEAD_SIZE, base)
        fillRect(0, 0, HEAD_SIZE, 2, hair)
        fillRect(1, 4, 2, 1, eye)
        fillRect(5, 4, 2, 1, eye)
    }
}

private fun hsvToArgb(hue: Float, sat: Float, value: Float): Int {
    val h = ((hue % 1.0f) + 1.0f) % 1.0f * 6.0f
    val sector = h.toInt() % 6
    val f = h - h.toInt()
    val p = value * (1.0f - sat)
    val q = value * (1.0f - f * sat)
    val t = value * (1.0f - (1.0f - f) * sat)
    val (rf, gf, bf) = when (sector) {
        0 -> Triple(value, t, p)
        1 -> Triple(q, value, p)
        2 -> Triple(p, value, t)
        3 -> Triple(p, q, value)
        4 -> Triple(t, p, value)
        else -> Triple(value, p, q)
    }
    val r = (rf * 255.0f).roundToInt().coerceIn(0, 255)
    val g = (gf * 255.0f).roundToInt().coerceIn(0, 255)
    val b = (bf * 255.0f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

internal data class GridLayout(
    val side: Int,
    val cellSize: Int,
    val lineWidth: Int,
    val origin: Int,
    val gridExtent: Int,
) {
    fun cellX(col: Int): Int = origin + lineWidth + col * (cellSize + lineWidth)
    fun cellY(row: Int): Int = origin + lineWidth + row * (cellSize + lineWidth)
}

internal fun gridSideForSlots(slotCount: Int): Int {
    val clamped = slotCount.coerceAtLeast(1)
    for (side in 1 until MAX_GRID_SIDE) {
        if (clamped <= side * side) return side
    }
    return MAX_GRID_SIDE
}

internal fun computeGridLayout(side: Int): GridLayout {
    val safeSide = side.coerceIn(1, MAX_GRID_SIDE)
    val cellSize = (GRID_CANVAS_SIZE - (safeSide + 1) * GRID_LINE_WIDTH) / safeSide
    val gridExtent = safeSide * cellSize + (safeSide + 1) * GRID_LINE_WIDTH
    val origin = (GRID_CANVAS_SIZE - gridExtent) / 2
    return GridLayout(
        side = safeSide,
        cellSize = cellSize,
        lineWidth = GRID_LINE_WIDTH,
        origin = origin,
        gridExtent = gridExtent,
    )
}

internal fun renderHeadGridImage(
    heads: List<PixelImage>,
    totalPlayers: Int,
    maxPlayers: Int = totalPlayers,
): PixelImage {
    val canvas = PixelImage(GRID_CANVAS_SIZE, GRID_CANVAS_SIZE, hasAlpha = true)
    val side = gridSideForSlots(maxOf(maxPlayers, totalPlayers))
    val layout = computeGridLayout(side)
    val cell = layout.cellSize
    val totalCells = side * side

    canvas.fillRect(layout.origin, layout.origin, layout.gridExtent, layout.gridExtent, GRID_EMPTY_CELL_BG)
    for (i in 0..side) {
        val pos = layout.origin + i * (cell + layout.lineWidth)
        canvas.fillRect(pos, layout.origin, layout.lineWidth, layout.gridExtent, GRID_LINE_COLOR)
        canvas.fillRect(layout.origin, pos, layout.gridExtent, layout.lineWidth, GRID_LINE_COLOR)
    }

    val hasOverflow = totalPlayers > totalCells
    val visibleLimit = if (hasOverflow) totalCells - 1 else totalCells
    val visibleHeads = heads.take(visibleLimit)

    visibleHeads.forEachIndexed { index, head ->
        val col = index % side
        val row = index / side
        canvas.blitNearest(
            head,
            dstX = layout.cellX(col),
            dstY = layout.cellY(row),
            dstW = cell,
            dstH = cell,
            alphaBlend = true,
        )
    }

    if (hasOverflow) {
        val slotIndex = totalCells - 1
        val col = slotIndex % side
        val row = slotIndex / side
        drawOverflowBadge(canvas, layout.cellX(col), layout.cellY(row), cell, totalPlayers - visibleLimit)
    }

    return canvas
}

private fun drawOverflowBadge(canvas: PixelImage, x: Int, y: Int, size: Int, overflowCount: Int) {
    canvas.fillRect(x, y, size, size, OVERFLOW_BADGE_BG)
    canvas.fillRect(x, y, size, 2, OVERFLOW_BADGE_BORDER)
    canvas.fillRect(x, y + size - 2, size, 2, OVERFLOW_BADGE_BORDER)
    canvas.fillRect(x, y, 2, size, OVERFLOW_BADGE_BORDER)
    canvas.fillRect(x + size - 2, y, 2, size, OVERFLOW_BADGE_BORDER)

    val label = "+$overflowCount"
    val rawUnitsW = label.length * 3 + maxOf(0, label.length - 1)
    val innerSize = (size - 6).coerceAtLeast(5)
    val scale = minOf(innerSize / rawUnitsW, innerSize / 5).coerceIn(1, 3)
    val glyphWidth = 3 * scale
    val glyphHeight = 5 * scale
    val spacing = scale
    val totalWidth = label.length * glyphWidth + maxOf(0, label.length - 1) * spacing

    var cursorX = x + (size - totalWidth) / 2
    val startY = y + (size - glyphHeight) / 2

    for (ch in label) {
        val glyph = PIXEL_GLYPHS[ch]
        if (glyph != null) {
            for (gy in 0 until 5) {
                val bits = glyph[gy]
                for (gx in 0 until 3) {
                    if ((bits and (1 shl (2 - gx))) != 0) {
                        canvas.fillRect(cursorX + gx * scale, startY + gy * scale, scale, scale, WHITE_ARGB)
                    }
                }
            }
        }
        cursorX += glyphWidth + spacing
    }
}

internal fun renderHeadGrid(players: List<PlayerInfo>, maxPlayers: Int, cache: PlayerHeadCache): RenderedHeadGrid {
    val side = gridSideForSlots(maxOf(maxPlayers, players.size))
    val totalCells = side * side
    val visibleLimit = if (players.size > totalCells) totalCells - 1 else totalCells
    val visiblePlayers = players.take(visibleLimit)
    var usedFallback = false
    val heads = visiblePlayers.map { player ->
        val result = cache.getOrFetch(player)
        if (result.isFallback) usedFallback = true
        result.image
    }
    val gridImage = renderHeadGridImage(heads, players.size, maxPlayers)
    return RenderedHeadGrid(encodePng(gridImage), usedFallback)
}

internal fun gridCacheKey(players: List<PlayerInfo>, maxPlayers: Int): String {
    val side = gridSideForSlots(maxOf(maxPlayers, players.size))
    val totalCells = side * side
    val visibleLimit = if (players.size > totalCells) totalCells - 1 else totalCells
    val visiblePart = players.take(visibleLimit).joinToString("|") { it.headCacheKey }
    return "$side:${players.size}:$visiblePart"
}

internal fun shortHash(input: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
    return digest.take(4).joinToString("") { "%02x".format(it) }
}
