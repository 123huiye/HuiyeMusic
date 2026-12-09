package com.songguomusic.app.player

import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 极简迭代式 radix-2 复数 FFT（原地计算）。
 * re/im 长度必须是 2 的幂。
 */
object Fft {
    // Common analysis lengths retain at most 128 KiB of swap indices in total.
    // Larger supported transforms use the original preparation without retaining a plan.
    private const val MAX_CACHED_POWER = 14
    private val plans = AtomicReferenceArray<Plan>(MAX_CACHED_POWER + 1)

    fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        require(n == im.size && n > 1 && (n and (n - 1)) == 0) { "FFT size must be a power of two" }
        val plan = planFor(n)

        // 位反转重排
        if (plan != null) {
            var swap = 0
            while (swap < plan.swapCount) {
                val i = plan.swaps[swap]
                val j = plan.swaps[swap + 1]
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
                swap += 2
            }
        } else {
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = re[i]; re[i] = re[j]; re[j] = tr
                    val ti = im[i]; im[i] = im[j]; im[j] = ti
                }
            }
        }

        // 蝶形运算
        var stage = 0
        val stages = Integer.numberOfTrailingZeros(n)
        var len = 2
        while (stage < stages) {
            val wRe: Float
            val wIm: Float
            if (plan != null) {
                wRe = plan.real[stage]
                wIm = plan.imaginary[stage]
            } else {
                val ang = (2.0 * PI / len).toFloat()
                wRe = cos(ang)
                wIm = -sin(ang)
            }
            var i = 0
            while (i < n) {
                var curRe = 1f
                var curIm = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * curRe - im[i + k + half] * curIm
                    val vIm = re[i + k + half] * curIm + im[i + k + half] * curRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val t = curRe * wRe - curIm * wIm
                    curIm = curRe * wIm + curIm * wRe
                    curRe = t
                }
                i += len
            }
            len = len shl 1
            stage++
        }
    }

    private fun planFor(size: Int): Plan? {
        val power = Integer.numberOfTrailingZeros(size)
        if (power > MAX_CACHED_POWER) return null
        plans.get(power)?.let { return it }
        return synchronized(plans) {
            plans.get(power) ?: Plan(size).also { plans.set(power, it) }
        }
    }

    /** Immutable preparation only. Butterfly arithmetic keeps its original Float order. */
    private class Plan(size: Int) {
        val swaps = IntArray(size)
        val swapCount: Int
        val real = FloatArray(Integer.numberOfTrailingZeros(size))
        val imaginary = FloatArray(real.size)

        init {
            var count = 0
            var j = 0
            for (i in 1 until size) {
                var bit = size shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    swaps[count++] = i
                    swaps[count++] = j
                }
            }
            swapCount = count
            var len = 2
            for (stage in real.indices) {
                val angle = (2.0 * PI / len).toFloat()
                real[stage] = cos(angle)
                imaginary[stage] = -sin(angle)
                len = len shl 1
            }
        }
    }
}
