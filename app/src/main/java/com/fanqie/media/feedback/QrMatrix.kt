package com.fanqie.media.feedback

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1..6,
 * single-block/multi-block RS with GF(256) poly 0x11D, mask 0..7 penalty selection).
 * Handles URLs up to 106 UTF-8 bytes with zero third-party dependencies.
 */
class QrMatrix(val size: Int, private val modules: BooleanArray) {
    fun get(x: Int, y: Int): Boolean = modules[y * size + x]

    companion object {
        private data class VersionSpec(
            val version: Int,
            val totalCodewords: Int,
            val ecPerBlock: Int,
            val blocks: Int,
            val alignPos: IntArray,
        ) {
            val dataCodewords: Int get() = totalCodewords - ecPerBlock * blocks
            val dataCapacityBytes: Int get() = dataCodewords - 2 // 4-bit mode + 8-bit len + 4-bit term = 2 bytes
        }

        // ISO 18004 Table 9 for Error Correction Level M, versions 1..6 (all equal-size blocks!)
        private val SPECS = listOf(
            VersionSpec(1, 26, 10, 1, intArrayOf()),
            VersionSpec(2, 44, 16, 1, intArrayOf(6, 18)),
            VersionSpec(3, 70, 26, 1, intArrayOf(6, 22)),
            VersionSpec(4, 100, 18, 2, intArrayOf(6, 26)),
            VersionSpec(5, 134, 24, 2, intArrayOf(6, 30)),
            VersionSpec(6, 172, 16, 4, intArrayOf(6, 34)),
        )

        // Precomputed 15-bit BCH(15,5) format strings for ECC Level M (00) + mask 0..7, XORed with 0x5412
        private val FORMAT_BITS_M = intArrayOf(
            0x5412, 0x5125, 0x5E7C, 0x5B4B,
            0x45F9, 0x40CE, 0x4F97, 0x4AA0,
        )

        fun encode(text: String): QrMatrix {
            val data = text.toByteArray(Charsets.UTF_8)
            val spec = SPECS.firstOrNull { data.size <= it.dataCapacityBytes }
                ?: SPECS.last()
            val payload = if (data.size <= spec.dataCapacityBytes) data else data.copyOf(spec.dataCapacityBytes)
            val codewords = buildCodewords(payload, spec)
            val size = spec.version * 4 + 17

            val isFunction = BooleanArray(size * size)
            val baseModules = BooleanArray(size * size)
            drawFunctionPatterns(size, spec.alignPos, baseModules, isFunction)
            placeDataBits(size, codewords, baseModules, isFunction)

            var bestMask = 0
            var bestPenalty = Int.MAX_VALUE
            var bestModules = baseModules
            for (mask in 0..7) {
                val candidate = baseModules.copyOf()
                applyMask(size, candidate, isFunction, mask)
                drawFormatBits(size, candidate, FORMAT_BITS_M[mask])
                val penalty = penaltyScore(size, candidate)
                if (penalty < bestPenalty) {
                    bestPenalty = penalty
                    bestMask = mask
                    bestModules = candidate
                }
            }
            // Keep bestMask referenced cleanly
            if (bestMask < 0) error("unreachable")
            return QrMatrix(size, bestModules)
        }

        private fun buildCodewords(payload: ByteArray, spec: VersionSpec): ByteArray {
            val bits = ArrayList<Boolean>(spec.dataCodewords * 8)
            fun appendBits(value: Int, count: Int) {
                for (i in (count - 1) downTo 0) bits.add(((value ushr i) and 1) != 0)
            }
            // Byte mode indicator 0100
            appendBits(0b0100, 4)
            // 8-bit character count (valid for versions 1..9)
            appendBits(payload.size, 8)
            for (b in payload) appendBits(b.toInt() and 0xFF, 8)
            // Terminator up to 4 zeros
            val maxBits = spec.dataCodewords * 8
            val term = minOf(4, maxBits - bits.size)
            appendBits(0, term)
            while (bits.size % 8 != 0) bits.add(false)
            // Pad codewords 0xEC, 0x11
            var padIdx = 0
            while (bits.size < maxBits) {
                appendBits(if (padIdx % 2 == 0) 0xEC else 0x11, 8)
                padIdx++
            }
            val dataBytes = ByteArray(spec.dataCodewords) { i ->
                var v = 0
                for (b in 0..7) {
                    v = (v shl 1) or if (bits[i * 8 + b]) 1 else 0
                }
                v.toByte()
            }
            val blockDataLen = spec.dataCodewords / spec.blocks
            val dataBlocks = Array(spec.blocks) { b ->
                dataBytes.copyOfRange(b * blockDataLen, (b + 1) * blockDataLen)
            }
            val gen = rsGenerator(spec.ecPerBlock)
            val ecBlocks = Array(spec.blocks) { b -> rsRemainder(dataBlocks[b], gen) }

            val result = ByteArray(spec.totalCodewords)
            var out = 0
            for (i in 0 until blockDataLen) {
                for (b in 0 until spec.blocks) result[out++] = dataBlocks[b][i]
            }
            for (i in 0 until spec.ecPerBlock) {
                for (b in 0 until spec.blocks) result[out++] = ecBlocks[b][i]
            }
            return result
        }

        private fun rsGenerator(degree: Int): IntArray {
            var poly = intArrayOf(1)
            var root = 1
            repeat(degree) {
                val next = IntArray(poly.size + 1)
                for (i in poly.indices) {
                    next[i] = next[i] xor poly[i]
                    next[i + 1] = next[i + 1] xor gfMul(poly[i], root)
                }
                poly = next
                root = gfMul(root, 2)
            }
            return poly
        }

        private fun rsRemainder(data: ByteArray, gen: IntArray): ByteArray {
            val deg = gen.size - 1
            val rem = IntArray(deg)
            for (byte in data) {
                val factor = (byte.toInt() and 0xFF) xor rem[0]
                System.arraycopy(rem, 1, rem, 0, deg - 1)
                rem[deg - 1] = 0
                for (i in 0 until deg) {
                    rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
                }
            }
            return ByteArray(deg) { rem[it].toByte() }
        }

        private fun gfMul(a: Int, b: Int): Int {
            var x = a
            var y = b
            var res = 0
            repeat(8) {
                if ((y and 1) != 0) res = res xor x
                val hi = (x and 0x80) != 0
                x = (x shl 1) and 0xFF
                if (hi) x = x xor 0x1D
                y = y ushr 1
            }
            return res
        }

        private fun drawFunctionPatterns(size: Int, alignPos: IntArray, modules: BooleanArray, isFunc: BooleanArray) {
            fun setFunc(x: Int, y: Int, dark: Boolean) {
                if (x in 0 until size && y in 0 until size) {
                    modules[y * size + x] = dark
                    isFunc[y * size + x] = true
                }
            }
            // Timing patterns
            for (i in 0 until size) {
                setFunc(6, i, i % 2 == 0)
                setFunc(i, 6, i % 2 == 0)
            }
            // Finder patterns + separators
            fun drawFinder(cx: Int, cy: Int) {
                for (dy in -4..4) {
                    for (dx in -4..4) {
                        val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                        setFunc(cx + dx, cy + dy, dist != 2 && dist != 4)
                    }
                }
            }
            drawFinder(3, 3)
            drawFinder(size - 4, 3)
            drawFinder(3, size - 4)

            // Alignment patterns
            for (ay in alignPos) {
                for (ax in alignPos) {
                    val overlapsTopLeft = ax == alignPos.first() && ay == alignPos.first()
                    val overlapsTopRight = ax == alignPos.last() && ay == alignPos.first()
                    val overlapsBottomLeft = ax == alignPos.first() && ay == alignPos.last()
                    if (overlapsTopLeft || overlapsTopRight || overlapsBottomLeft) continue
                    for (dy in -2..2) {
                        for (dx in -2..2) {
                            setFunc(ax + dx, ay + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
                        }
                    }
                }
            }

            // Reserve format info areas + dark module
            for (i in 0..8) {
                if (i != 6) {
                    setFunc(8, i, false)
                    setFunc(i, 8, false)
                }
            }
            for (i in 0..7) {
                setFunc(size - 1 - i, 8, false)
                setFunc(8, size - 1 - i, false)
            }
            setFunc(8, size - 8, true) // Always-dark module
        }

        private fun placeDataBits(size: Int, codewords: ByteArray, modules: BooleanArray, isFunc: BooleanArray) {
            var bitIdx = 0
            val totalBits = codewords.size * 8
            var upward = true
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (step in 0 until size) {
                    val y = if (upward) size - 1 - step else step
                    for (dx in 0..1) {
                        val x = right - dx
                        val pos = y * size + x
                        if (!isFunc[pos]) {
                            val dark = if (bitIdx < totalBits) {
                                ((codewords[bitIdx ushr 3].toInt() ushr (7 - (bitIdx and 7))) and 1) != 0
                            } else false
                            modules[pos] = dark
                            bitIdx++
                        }
                    }
                }
                upward = !upward
                right -= 2
            }
        }

        private fun applyMask(size: Int, modules: BooleanArray, isFunc: BooleanArray, mask: Int) {
            for (y in 0 until size) {
                for (x in 0 until size) {
                    val pos = y * size + x
                    if (isFunc[pos]) continue
                    val invert = when (mask) {
                        0 -> (x + y) % 2 == 0
                        1 -> y % 2 == 0
                        2 -> x % 3 == 0
                        3 -> (x + y) % 3 == 0
                        4 -> (y / 2 + x / 3) % 2 == 0
                        5 -> (x * y) % 2 + (x * y) % 3 == 0
                        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                    }
                    if (invert) modules[pos] = !modules[pos]
                }
            }
        }

        private fun drawFormatBits(size: Int, modules: BooleanArray, bits: Int) {
            fun bit(i: Int): Boolean = ((bits ushr i) and 1) != 0
            // Around top-left finder
            for (i in 0..5) modules[i * size + 8] = bit(i)
            modules[7 * size + 8] = bit(6)
            modules[8 * size + 8] = bit(7)
            modules[8 * size + 7] = bit(8)
            for (i in 9..14) modules[8 * size + (14 - i)] = bit(i)
            // Split across top-right and bottom-left finders
            for (i in 0..7) modules[8 * size + (size - 1 - i)] = bit(i)
            for (i in 8..14) modules[(size - 15 + i) * size + 8] = bit(i)
            modules[(size - 8) * size + 8] = true
        }

        private fun penaltyScore(size: Int, modules: BooleanArray): Int {
            var score = 0
            // Rule 1: runs of >= 5 same-color modules
            for (y in 0 until size) {
                var runColor = modules[y * size]
                var runLen = 1
                for (x in 1 until size) {
                    val c = modules[y * size + x]
                    if (c == runColor) {
                        runLen++
                        if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                    } else {
                        runColor = c
                        runLen = 1
                    }
                }
            }
            for (x in 0 until size) {
                var runColor = modules[x]
                var runLen = 1
                for (y in 1 until size) {
                    val c = modules[y * size + x]
                    if (c == runColor) {
                        runLen++
                        if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                    } else {
                        runColor = c
                        runLen = 1
                    }
                }
            }
            // Rule 2: 2x2 blocks
            for (y in 0 until size - 1) {
                for (x in 0 until size - 1) {
                    val c = modules[y * size + x]
                    if (c == modules[y * size + x + 1] &&
                        c == modules[(y + 1) * size + x] &&
                        c == modules[(y + 1) * size + x + 1]
                    ) score += 3
                }
            }
            return score
        }
    }
}
