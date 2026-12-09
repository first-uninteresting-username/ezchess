package de.ezchess

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** An ARGB image (pure Kotlin so the vision code can be unit-tested on the JVM). */
class Img(val px: IntArray, val w: Int, val h: Int) {
    fun at(x: Int, y: Int): Int = px[min(max(y, 0), h - 1) * w + min(max(x, 0), w - 1)]
}

/** Board square in screen pixels: top-left corner and side length. */
data class BoardRect(val x: Float, val y: Float, val size: Float) {
    val sq get() = size / 8f
}

private fun r(c: Int) = (c shr 16) and 255
private fun g(c: Int) = (c shr 8) and 255
private fun b(c: Int) = c and 255
private fun lum(c: Int) = (r(c) * 299 + g(c) * 587 + b(c) * 114) / 1000
private fun dist(a: Int, c: Int) = abs(r(a) - r(c)) + abs(g(a) - g(c)) + abs(b(a) - b(c))

/** Locates an 8x8 checkered board anywhere on the screen. */
object BoardFinder {

    /** Average colour of a small patch (smooths out wood/marble textures). */
    private fun patch(img: Img, cx: Int, cy: Int, rad: Int): Int {
        if (rad <= 0) return img.at(cx, cy)
        val step = max(1, rad / 2)
        var rr = 0; var gg = 0; var bb = 0; var n = 0
        var y = -rad
        while (y <= rad) {
            var x = -rad
            while (x <= rad) { val c = img.at(cx + x, cy + y); rr += r(c); gg += g(c); bb += b(c); n++; x += step }
            y += step
        }
        return ((rr / n) shl 16) or ((gg / n) shl 8) or (bb / n)
    }

    /** Median (by luminance) of the 4 inset corner patches of a square: robust to labels in one corner. */
    private fun squareColor(img: Img, x: Float, y: Float, sq: Float, inset: Float, rad: Int): Int {
        val i = sq * inset
        val c0 = patch(img, (x + i).toInt(), (y + i).toInt(), rad)
        val c1 = patch(img, (x + sq - i).toInt(), (y + i).toInt(), rad)
        val c2 = patch(img, (x + i).toInt(), (y + sq - i).toInt(), rad)
        val c3 = patch(img, (x + sq - i).toInt(), (y + sq - i).toInt(), rad)
        val l0 = lum(c0); val l1 = lum(c1); val l2 = lum(c2); val l3 = lum(c3)
        // pick the 2nd darkest: the one with exactly one darker (ties broken by index)
        fun rank(l: Int, idx: Int): Int {
            var r = 0
            if (l0 < l || (l0 == l && 0 < idx)) r++
            if (l1 < l || (l1 == l && 1 < idx)) r++
            if (l2 < l || (l2 == l && 2 < idx)) r++
            if (l3 < l || (l3 == l && 3 < idx)) r++
            return r
        }
        return when (1) { rank(l0, 0) -> c0; rank(l1, 1) -> c1; rank(l2, 2) -> c2; else -> c3 }
    }

    /**
     * Checkerboard-ness of a candidate. Higher is better; ~>60 means a real board.
     * Robust: the quarter of squares that fit worst (pieces in corners, highlights) is ignored.
     */
    /** Scratch arrays for [score]: it runs thousands of times per search, so it must not allocate. */
    private class Scratch {
        val cols = IntArray(64)
        val dA = IntArray(32)
        val dB = IntArray(32)
    }
    private val scratch = ThreadLocal.withInitial { Scratch() }

    fun score(img: Img, x: Float, y: Float, size: Float, inset: Float = 0.1f, rad: Int = -1): Float {
        val sq = size / 8f
        val pr = if (rad >= 0) rad else max(0, (sq * 0.05f).toInt())
        val st = scratch.get()
        val cols = st.cols; val dA = st.dA; val dB = st.dB
        for (rr in 0 until 8) for (cc in 0 until 8) cols[rr * 8 + cc] = squareColor(img, x + cc * sq, y + rr * sq, sq, inset, pr)
        val ma = meanOf(cols, 0, 0, Int.MAX_VALUE); val mb = meanOf(cols, 1, 0, Int.MAX_VALUE)
        var ia = 0; var ib = 0
        for (i in 0 until 64) {
            if (((i shr 3) + (i and 7)) and 1 == 0) dA[ia++] = min(dist(cols[i], ma), 90)
            else dB[ib++] = min(dist(cols[i], mb), 90)
        }
        // ignore the worst quarter of each colour (pieces reaching into corners, highlights, coordinates)
        dA.sort(); dB.sort()
        val cutA = dA[23]; val cutB = dB[23]
        val ma2 = meanOf(cols, 0, ma, cutA); val mb2 = meanOf(cols, 1, mb, cutB)
        ia = 0; ib = 0
        for (i in 0 until 64) {
            if (((i shr 3) + (i and 7)) and 1 == 0) dA[ia++] = min(dist(cols[i], ma2), 90) else dB[ib++] = min(dist(cols[i], mb2), 90)
        }
        dA.sort(); dB.sort()
        var tA = 0; var tB = 0
        for (k in 0 until 24) { tA += dA[k]; tB += dB[k] }
        // the remaining quarter still costs a bit, so it can't hide structure that isn't there
        var oA = 0; var oB = 0
        for (k in 24 until 32) { oA += dA[k]; oB += dB[k] }
        val contrast = dist(ma2, mb2).toFloat()
        if (contrast < 18) return -1f
        // scale-free: deviation relative to the light/dark contrast (low-contrast themes are still boards)
        val rel = (tA + tB) / 48f / contrast; val relOut = (oA + oB) / 16f / contrast
        // each outer row/column must really alternate: rejects candidates shifted off the board by whole squares
        var badEdges = 0
        for (e in 0 until 4) {
            var okA = 0; var okB = 0
            for (k in 0 until 8) {
                val i = when (e) { 0 -> k; 1 -> 56 + k; 2 -> k * 8; else -> k * 8 + 7 }
                val c = cols[i]
                val nearA = dist(c, ma2) < dist(c, mb2)
                if (((i shr 3) + (i and 7)) and 1 == 0) { if (nearA) okA++ } else { if (!nearA) okB++ }
            }
            if (okA < 2 || okB < 2) badEdges++
        }
        if (badEdges > 0) return -1f
        return 100f * (1f - 2.5f * rel - 0.3f * relOut) * min(1f, contrast / 60f)
    }

    /** Mean colour of the squares of one parity that lie within [cut] of [ref] (cut = MAX_VALUE: all of them). */
    private fun meanOf(cols: IntArray, parity: Int, ref: Int, cut: Int): Int {
        var rr = 0; var gg = 0; var bb = 0; var n = 0
        for (i in 0 until 64) {
            if ((((i shr 3) + (i and 7)) and 1) != parity) continue
            val c = cols[i]
            if (cut != Int.MAX_VALUE && dist(c, ref) > cut) continue
            rr += r(c); gg += g(c); bb += b(c); n++
        }
        if (n == 0) return 0
        return ((rr / n) shl 16) or ((gg / n) shl 8) or (bb / n)
    }

    fun find(img: Img): BoardRect? {
        // 1) coarse search on a ~270px wide downscaled copy
        val f = max(1, img.w / 270)
        val sw = img.w / f; val sh = img.h / f
        val small = IntArray(sw * sh)
        // box-average downscale: also smooths board textures
        for (y in 0 until sh) for (x in 0 until sw) {
            var rr = 0; var gg = 0; var bb = 0
            for (dy in 0 until f) for (dx in 0 until f) { val c = img.px[(y * f + dy) * img.w + x * f + dx]; rr += r(c); gg += g(c); bb += b(c) }
            val n = f * f
            small[y * sw + x] = ((rr / n) shl 16) or ((gg / n) shl 8) or (bb / n)
        }
        val s = Img(small, sw, sh)
        // 1) coarse search, keeping the few best distinct candidates
        val K = 5
        val kEff = FloatArray(K) { -1f }; val kx = IntArray(K); val ky = IntArray(K); val ks = IntArray(K)
        val norm = min(sw, sh).toFloat()
        val minSize = (norm * 0.45f).toInt()
        var size = min(sw, sh)
        while (size >= minSize) {
            var y = 0
            while (y + size <= sh) {
                var x = 0
                while (x + size <= sw) {
                    val sc = score(s, x.toFloat(), y.toFloat(), size.toFloat(), 0.1f, 0)
                    if (sc > 20) {
                        // slight preference for bigger candidates: a quarter of a board is also a checkerboard
                        val eff = sc + 15f * size / norm
                        var slot = -1
                        for (k in 0 until K) if (abs(kx[k] - x) <= 6 && abs(ky[k] - y) <= 6 && abs(ks[k] - size) <= 6 && kEff[k] >= 0) { slot = k; break }
                        if (slot < 0) { slot = 0; for (k in 1 until K) if (kEff[k] < kEff[slot]) slot = k }
                        if (eff > kEff[slot]) { kEff[slot] = eff; kx[slot] = x; ky[slot] = y; ks[slot] = size }
                    }
                    x += 4
                }
                y += 4
            }
            size -= 4
        }
        // 2) local refinement of each candidate on the small image
        var bestEff = -1f; var cx = 0f; var cy = 0f; var cs = 0f; var rb = -1f
        for (k in 0 until K) {
            if (kEff[k] < 0) continue
            for (ds in -4..4) for (dy in -3..3) for (dx in -3..3) {
                val sz = ks[k] + ds
                val sc = score(s, (kx[k] + dx).toFloat(), (ky[k] + dy).toFloat(), sz.toFloat(), 0.08f, 0)
                val eff = sc + 15f * sz / norm
                if (eff > bestEff) { bestEff = eff; rb = sc; cx = (kx[k] + dx).toFloat(); cy = (ky[k] + dy).toFloat(); cs = sz.toFloat() }
            }
        }
        if (rb < 30) return null
        // 3) precise grid fit at full resolution using square-boundary gradients, then verify there
        val r = refine(img, BoardRect(cx * f, cy * f, cs * f), f.toFloat() * 4f)
        val v = verify(img, r)
        return if (v > 30) r else null
    }

    /** Fits the 7 inner grid lines in x and y to gradient peaks. */
    fun refine(img: Img, est: BoardRect, slack: Float): BoardRect {
        val sq = est.sq
        val x0 = max(0, (est.x - slack - 2).toInt()); val x1 = min(img.w - 1, (est.x + est.size + slack + 2).toInt())
        val y0 = max(0, (est.y - slack - 2).toInt()); val y1 = min(img.h - 1, (est.y + est.size + slack + 2).toInt())
        // column gradient profile (sum over rows near square corners, where pieces rarely are)
        val gx = FloatArray(img.w); val gy = FloatArray(img.h)
        for (rr in 0 until 8) for (t in listOf(0.06f, 0.94f)) {
            val y = (est.y + (rr + t) * sq).toInt().coerceIn(0, img.h - 1)
            for (x in max(1, x0)..x1) gx[x] += dist(img.at(x, y), img.at(x - 1, y)).toFloat()
        }
        for (cc in 0 until 8) for (t in listOf(0.06f, 0.94f)) {
            val x = (est.x + (cc + t) * sq).toInt().coerceIn(0, img.w - 1)
            for (y in max(1, y0)..y1) gy[y] += dist(img.at(x, y), img.at(x, y - 1)).toFloat()
        }
        fun fit(prof: FloatArray, start: Float): Pair<Float, Float> {
            var best = -1f; var bo = start; var bq = sq
            var q = sq - slack / 6f
            while (q <= sq + slack / 6f) {
                var o = start - slack
                while (o <= start + slack) {
                    var sum = 0f
                    for (k in 1..7) {
                        val p = (o + k * q).roundToInt()
                        if (p in 1 until prof.size) sum += max(prof[p], max(prof[p - 1], if (p + 1 < prof.size) prof[p + 1] else 0f) * 0.5f)
                    }
                    if (sum > best) { best = sum; bo = o; bq = q }
                    o += 0.5f
                }
                q += 0.1f
            }
            return bo to bq
        }
        val (fx, qx) = fit(gx, est.x)
        val (fy, qy) = fit(gy, est.y)
        val q = (qx + qy) / 2f
        // a boundary pixel p means the new square starts at p, so the grid origin is fx
        return BoardRect(fx, fy, q * 8f)
    }

    /** Quick check that a previously found board is still there. */
    /** Full-resolution check; deeper inset too, for themes with gaps/borders between squares. */
    fun verify(img: Img, r: BoardRect) = max(score(img, r.x, r.y, r.size, 0.08f), score(img, r.x, r.y, r.size, 0.18f))

    fun stillThere(img: Img, r: BoardRect) = verify(img, r) > 30
}

/** Shape + colour features of a piece inside one square. */
class Feat(val grid: FloatArray, val h: Float, val w: Float, val area: Float, val bright: Float) {
    fun serialize() = (listOf(h, w, area, bright) + grid.toList()).joinToString(",") { "%.4f".format(java.util.Locale.US, it) }

    companion object {
        const val G = 12
        fun parse(s: String): Feat {
            val v = s.split(",").map { it.toFloat() }
            return Feat(v.drop(4).toFloatArray(), v[0], v[1], v[2], v[3])
        }
        fun average(list: List<Feat>): Feat {
            val gr = FloatArray(G * G)
            for (f in list) for (i in gr.indices) gr[i] += f.grid[i] / list.size
            return Feat(gr, list.map { it.h }.average().toFloat(), list.map { it.w }.average().toFloat(),
                list.map { it.area }.average().toFloat(), list.map { it.bright }.average().toFloat())
        }
    }
}

/**
 * A set of 12 piece templates (keys 'P','N',...,'k').
 * [absolute] = templates come from a real board (sizes are comparable), else they are generic glyph shapes.
 */
class TemplateSet(val t: Map<Char, Feat>, val absolute: Boolean, val brightThreshold: Float) {
    fun distance(f: Feat, piece: Char): Float {
        val tp = t[piece] ?: return 99f
        var d = 0f
        for (i in f.grid.indices) d += abs(f.grid[i] - tp.grid[i])
        d /= f.grid.size
        d += 0.6f * abs(f.w / f.h - tp.w / tp.h)
        if (absolute) d += 1.2f * (abs(f.h - tp.h) + abs(f.w - tp.w)) + 1.5f * abs(f.area - tp.area)
        return d
    }

    fun serialize() = buildString {
        append(brightThreshold).append('\n')
        for ((k, v) in t) append(k).append(':').append(v.serialize()).append('\n')
    }

    companion object {
        fun parse(s: String): TemplateSet {
            val lines = s.trim().lines()
            val th = lines[0].toFloat()
            val m = lines.drop(1).associate { it[0] to Feat.parse(it.substring(2)) }
            return TemplateSet(m, true, th)
        }
    }
}

class Recognition(
    val rect: BoardRect,
    val board: CharArray,        // indexed by chess square
    val whiteBottom: Boolean,
    val isStart: Boolean,
    val confidence: Float,       // mean template distance (lower = better)
    val lastMoverWhite: Boolean? = null, // from last-move highlight squares, if visible
)

/**
 * Turns a located board into a piece placement.
 * [sets] = piece sets learned on this device (newest first), [builtin] = shipped library.
 */
class PieceReader(var sets: MutableList<TemplateSet>, val builtin: List<TemplateSet> = emptyList()) {
    companion object {
        const val N = 48 // resample each square to NxN
        val PIECES = "PNBRQKpnbrqk"
    }

    var lastWhiteBottom = true

    fun squarePixels(img: Img, rect: BoardRect, row: Int, col: Int): IntArray {
        val sq = rect.sq
        val out = IntArray(N * N)
        for (y in 0 until N) for (x in 0 until N) {
            out[y * N + x] = img.at((rect.x + (col + (x + 0.5f) / N) * sq).toInt(), (rect.y + (row + (y + 0.5f) / N) * sq).toInt())
        }
        return out
    }

    private fun blur3(p: IntArray): IntArray {
        val o = IntArray(N * N)
        for (y in 0 until N) for (x in 0 until N) {
            var rr = 0; var gg = 0; var bb = 0; var n = 0
            for (dy in -1..1) for (dx in -1..1) {
                val xx = x + dx; val yy = y + dy
                if (xx < 0 || yy < 0 || xx >= N || yy >= N) continue
                val c = p[yy * N + xx]; rr += r(c); gg += g(c); bb += b(c); n++
            }
            o[y * N + x] = ((rr / n) shl 16) or ((gg / n) shl 8) or (bb / n)
        }
        return o
    }

    /** Square background colour = median-luminance of the 4 corner patches. */
    fun background(p: IntArray): Int {
        fun patch(cx: Int, cy: Int): Int {
            var rr = 0; var gg = 0; var bb = 0
            for (dy in -1..1) for (dx in -1..1) { val c = p[(cy + dy) * N + cx + dx]; rr += r(c); gg += g(c); bb += b(c) }
            return ((rr / 9) shl 16) or ((gg / 9) shl 8) or (bb / 9)
        }
        val corners = listOf(patch(3, 3), patch(N - 4, 3), patch(3, N - 4), patch(N - 4, N - 4)).sortedBy { lum(it) }
        return corners[1]
    }

    /** Returns null for an empty square. */
    fun features(p0: IntArray): Feat? {
        val p = p0
        val bg = background(p)
        // textured boards (wood, marble): raise the threshold to the square's own noise level,
        // measured on the outer ring where pieces almost never are
        val ring = ArrayList<Int>(8 * N)
        for (i in 0 until N) for (j in intArrayOf(N + i, (N - 2) * N + i, i * N + 1, i * N + N - 2)) ring.add(dist(p[j], bg))
        ring.sort()
        val th = max(55, (ring[ring.size * 8 / 10] * 1.4f + 20).toInt())
        // ignore the 4 corners: apps print coordinate labels (a-h, 1-8) there, pieces never reach them
        val cw = (N * 0.17f).toInt(); val ch = (N * 0.28f).toInt()
        val raw = BooleanArray(N * N) {
            val x = it % N; val y = it / N
            val corner = (x < cw || x >= N - cw) && (y < ch || y >= N - ch)
            !corner && dist(p[it], bg) > th
        }
        // dilate by 1px so thin outlines (white piece on light square) are closed
        val diff = BooleanArray(N * N) { j ->
            val x = j % N; val y = j / N
            raw[j] || (x > 0 && raw[j - 1]) || (x < N - 1 && raw[j + 1]) || (y > 0 && raw[j - N]) || (y < N - 1 && raw[j + N])
        }
        // flood fill background from the border
        val bgm = BooleanArray(N * N)
        val stack = IntArray(N * N * 4); var sp = 0
        for (i in 0 until N) for (j in intArrayOf(i, (N - 1) * N + i, i * N, i * N + N - 1)) if (!diff[j] && !bgm[j]) { bgm[j] = true; stack[sp++] = j }
        while (sp > 0) {
            val j = stack[--sp]; val x = j % N; val y = j / N
            if (x > 0) { val k = j - 1; if (!diff[k] && !bgm[k]) { bgm[k] = true; stack[sp++] = k } }
            if (x < N - 1) { val k = j + 1; if (!diff[k] && !bgm[k]) { bgm[k] = true; stack[sp++] = k } }
            if (y > 0) { val k = j - N; if (!diff[k] && !bgm[k]) { bgm[k] = true; stack[sp++] = k } }
            if (y < N - 1) { val k = j + N; if (!diff[k] && !bgm[k]) { bgm[k] = true; stack[sp++] = k } }
        }
        // connected components of the foreground; drop small corner blobs (coordinate labels, dots)
        val label = IntArray(N * N)
        val keep = BooleanArray(N * N)
        var nl = 0
        for (s in 0 until N * N) {
            if (bgm[s] || label[s] != 0) continue
            nl++
            sp = 0; stack[sp++] = s; label[s] = nl
            val members = ArrayList<Int>()
            var minX = N; var maxX = 0; var minY = N; var maxY = 0
            while (sp > 0) {
                val j = stack[--sp]; members.add(j)
                val x = j % N; val y = j / N
                minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
                for (k in intArrayOf(if (x > 0) j - 1 else -1, if (x < N - 1) j + 1 else -1, if (y > 0) j - N else -1, if (y < N - 1) j + N else -1)) {
                    if (k >= 0 && !bgm[k] && label[k] == 0) { label[k] = nl; stack[sp++] = k }
                }
            }
            val cx = (minX + maxX) / 2f / N; val cy = (minY + maxY) / 2f / N
            val central = cx in 0.25f..0.75f && cy in 0.2f..0.8f
            if (central && members.size >= N * N / 60) for (j in members) keep[j] = true
        }
        var area = 0; var bright = 0L
        var minX = N; var maxX = -1; var minY = N; var maxY = -1
        for (j in 0 until N * N) if (keep[j]) {
            area++
            bright += lum(p[j])
            val x = j % N; val y = j / N
            minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
        }
        if (area < N * N * 0.12f || maxY - minY < N * 0.42f) return null
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        val G = Feat.G
        val grid = FloatArray(G * G)
        val cnt = FloatArray(G * G)
        for (y in minY..maxY) for (x in minX..maxX) {
            val gi = min(G - 1, (y - minY) * G / bh) * G + min(G - 1, (x - minX) * G / bw)
            cnt[gi]++
            if (keep[y * N + x]) grid[gi]++
        }
        for (i in grid.indices) grid[i] = if (cnt[i] > 0) grid[i] / cnt[i] else 0f
        return Feat(grid, bh.toFloat() / N, bw.toFloat() / N, area.toFloat() / (N * N), bright.toFloat() / area / 255f)
    }

    fun read(img: Img, rect: BoardRect): Recognition? {
        val feats = arrayOfNulls<Feat>(64) // screen order: row*8+col
        val bgs = IntArray(64)
        for (row in 0 until 8) for (col in 0 until 8) {
            val px = squarePixels(img, rect, row, col)
            bgs[row * 8 + col] = background(px)
            feats[row * 8 + col] = features(px)
        }
        // highlighted squares (last move / selection): background far from the usual light/dark colour
        fun medianColor(par: Int): Int {
            val l = (0 until 64).filter { ((it / 8 + it % 8) and 1) == par }.map { bgs[it] }.sortedBy { lum(it) }
            return l[l.size / 2]
        }
        val light = medianColor(0); val dark = medianColor(1)
        val highlighted = (0 until 64).filter { dist(bgs[it], if (((it / 8 + it % 8) and 1) == 0) light else dark) > 45 }
        val n = feats.count { it != null }
        if (n < 2 || n > 32) return null

        // starting position? (occupancy + colour split are enough, no shape knowledge needed)
        val startLike = (0 until 64).all { (it / 8 in listOf(0, 1, 6, 7)) == (feats[it] != null) }

        if (startLike) {
            // the two armies differ in brightness; which one is white doesn't depend on any threshold
            val top = (0 until 16).map { feats[it]!!.bright }; val bot = (48 until 64).map { feats[it]!!.bright }
            val split = (top.average() + bot.average()).toFloat() / 2f
            val consistent = if (bot.average() > top.average()) bot.count { it > split } >= 14 && top.count { it < split } >= 14
                             else bot.count { it < split } >= 14 && top.count { it > split } >= 14
            if (abs(top.average() - bot.average()) > 0.12 && consistent) {
                val wb = bot.average() > top.average()
                lastWhiteBottom = wb
                learn(feats, wb)
                return Recognition(rect, Chess.START.copyOf(), wb, true, 0f)
            }
        }
        val allSets = sets + builtin
        if (allSets.isEmpty()) return null
        var bestSet: TemplateSet? = null; var bestTotal = Float.MAX_VALUE
        for (set in allSets) {
            var tot = 0f
            for (f in feats) if (f != null) {
                val white = f.bright > set.brightThreshold
                tot += (if (white) "PNBRQK" else "pnbrqk").minOf { set.distance(f, it) }
            }
            if (tot < bestTotal) { bestTotal = tot; bestSet = set }
        }
        val set = bestSet!!
        val pieces = CharArray(64) { Chess.EMPTY }
        val dists = HashMap<Int, FloatArray>()
        for (i in 0 until 64) {
            val f = feats[i] ?: continue
            val white = f.bright > set.brightThreshold
            val cand = if (white) "PNBRQK" else "pnbrqk"
            val d = FloatArray(6) { set.distance(f, cand[it]) }
            dists[i] = d
            pieces[i] = cand[d.indices.minBy { d[it] }]
        }

        // orientation: which colour sits mostly at the bottom
        var score = 0
        for (i in 0 until 64) if (pieces[i] != Chess.EMPTY) {
            val bottom = i / 8 >= 4
            score += if (Chess.isWhite(pieces[i]) == bottom) 1 else -1
            val k = pieces[i]
            if (k == 'K') score += if (bottom) 3 else -3
            if (k == 'k') score += if (bottom) -3 else 3
        }
        val whiteBottom = if (score == 0) lastWhiteBottom else score > 0
        lastWhiteBottom = whiteBottom
        fun toSq(i: Int): Int { val row = i / 8; val col = i % 8; return if (whiteBottom) Chess.sq(col, 7 - row) else Chess.sq(7 - col, row) }

        // legality fixes: exactly one king per side, no pawns on the back ranks
        fun fixColor(white: Boolean) {
            val king = if (white) 'K' else 'k'
            val cand = if (white) "PNBRQK" else "pnbrqk"
            val mine = dists.keys.filter { Chess.isWhite(pieces[it]) == white }
            if (mine.isEmpty()) return
            val kings = mine.filter { pieces[it] == king }
            val keepKing = if (kings.isEmpty()) mine.minBy { dists[it]!![5] - dists[it]!![cand.indexOf(pieces[it])] }
                           else kings.minBy { dists[it]!![5] }
            for (i in mine) {
                val d = dists[i]!!
                val backRank = (i / 8 == 0 || i / 8 == 7)
                if (i == keepKing) { pieces[i] = king; continue }
                if (pieces[i] == king || (backRank && pieces[i].lowercaseChar() == 'p')) {
                    var bi = -1
                    for (t in 0 until 5) if (!(backRank && t == 0) && (bi < 0 || d[t] < d[bi])) bi = t
                    pieces[i] = cand[bi]
                }
            }
        }
        fixColor(true); fixColor(false)

        val board = CharArray(64) { Chess.EMPTY }
        for (i in 0 until 64) if (pieces[i] != Chess.EMPTY) board[toSq(i)] = pieces[i]
        // the highlighted square(s) holding a piece show who moved last
        val hp = highlighted.filter { pieces[it] != Chess.EMPTY }.map { Chess.isWhite(pieces[it]) }.distinct()
        val lastMover = if (highlighted.size in 2..3 && hp.size == 1) hp[0] else null
        return Recognition(rect, board, whiteBottom, false, bestTotal / n, lastMover)
    }

    /** Learn templates from a starting position seen on screen. */
    var onLearned: ((TemplateSet) -> Unit)? = null

    private fun buildSet(groups: Map<Char, List<Feat>>): TemplateSet {
        val t = groups.mapValues { Feat.average(it.value) }
        val wb = PIECES.take(6).map { t[it]!!.bright }.average().toFloat()
        val bb = PIECES.drop(6).map { t[it]!!.bright }.average().toFloat()
        return TemplateSet(t, true, (wb + bb) / 2f)
    }

    /** Builds a template set from an image of the starting position (for the built-in library). */
    fun setFromStart(img: Img, rect: BoardRect): TemplateSet? {
        val before = sets.toList()
        val rec = read(img, rect) ?: return null
        if (!rec.isStart) return null
        val learned = sets.firstOrNull { it !in before } ?: sets.first()
        sets.clear(); sets.addAll(before)
        return learned
    }

    private fun learn(feats: Array<Feat?>, whiteBottom: Boolean) {
        val groups = HashMap<Char, MutableList<Feat>>()
        for (i in 0 until 64) {
            val f = feats[i] ?: continue
            val row = i / 8; val col = i % 8
            val s = if (whiteBottom) Chess.sq(col, 7 - row) else Chess.sq(7 - col, row)
            groups.getOrPut(Chess.START[s]) { ArrayList() }.add(f)
        }
        val set = buildSet(groups)
        val t = set.t
        // replace a near-identical existing set, else add (keep at most 6)
        val same = sets.indexOfFirst { s -> PIECES.all { s.distance(t[it]!!, it) < 0.08f } }
        if (same >= 0) sets[same] = set else { sets.add(0, set); while (sets.size > 6) sets.removeAt(sets.size - 1) }
        onLearned?.invoke(set)
    }
}
