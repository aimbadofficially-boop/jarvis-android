package com.jarvis.assistant

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A basic voiceprint: the average shape and pitch of your voice, learned from a few sentences.
 * It can tell you apart from most other people in a quiet room, but it is not a security lock.
 */
object VoicePrint {
    private const val RATE = 16000
    private const val FRAME = 400
    private const val HOP = 160
    private const val NFFT = 512
    private const val MELS = 26
    private const val COEFS = 13
    private const val DIMS = COEFS * 2 + 2

    private val window = DoubleArray(FRAME) { 0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1)) }
    private val filters: Array<DoubleArray> by lazy { melBank() }

    private fun hz2mel(f: Double) = 2595.0 * log10(1.0 + f / 700.0)
    private fun mel2hz(m: Double) = 700.0 * (10.0.pow(m / 2595.0) - 1.0)

    private fun melBank(): Array<DoubleArray> {
        val low = hz2mel(80.0)
        val high = hz2mel(7600.0)
        val pts = DoubleArray(MELS + 2) { mel2hz(low + (high - low) * it / (MELS + 1)) }
        val bins = IntArray(MELS + 2) { ((NFFT + 1) * pts[it] / RATE).toInt().coerceIn(0, NFFT / 2) }
        return Array(MELS) { m ->
            val f = DoubleArray(NFFT / 2 + 1)
            for (k in bins[m] until bins[m + 1]) f[k] = (k - bins[m]).toDouble() / max(1, bins[m + 1] - bins[m])
            for (k in bins[m + 1] until bins[m + 2]) f[k] = (bins[m + 2] - k).toDouble() / max(1, bins[m + 2] - bins[m + 1])
            f
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang)
            val wi = kotlin.math.sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val ur = re[i + k]; val ui = im[i + k]
                    val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                    val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                    re[i + k] = ur + vr; im[i + k] = ui + vi
                    re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Pitch of one frame in Hz by autocorrelation, or 0 if the frame isn't clearly voiced. */
    private fun pitch(x: DoubleArray): Double {
        var ac0 = 0.0
        for (v in x) ac0 += v * v
        if (ac0 < 1e-6) return 0.0
        var best = 0.0
        var bestLag = 0
        for (lag in RATE / 400..RATE / 70) {
            var s = 0.0
            for (i in 0 until x.size - lag) s += x[i] * x[i + lag]
            if (s > best) { best = s; bestLag = lag }
        }
        return if (bestLag > 0 && best / ac0 > 0.45) RATE.toDouble() / bestLag else 0.0
    }

    /** Seconds of clear speech in a recording (rough). */
    fun voicedSeconds(pcm: ShortArray): Double = pcm.size.toDouble() / RATE

    /** The voice's feature vector, or null if there isn't enough speech. */
    fun features(pcm: ShortArray): DoubleArray? {
        if (pcm.size < RATE / 2) return null
        val x = DoubleArray(pcm.size) { pcm[it] / 32768.0 }
        for (i in x.size - 1 downTo 1) x[i] -= 0.97 * x[i - 1]
        val frames = (x.size - FRAME) / HOP
        if (frames < 20) return null
        val rms = DoubleArray(frames) { f ->
            var s = 0.0
            for (i in 0 until FRAME) s += x[f * HOP + i] * x[f * HOP + i]
            sqrt(s / FRAME)
        }
        val thr = max(0.004, 0.6 * rms.average())
        val coefs = ArrayList<DoubleArray>()
        val f0 = ArrayList<Double>()
        for (f in 0 until frames) {
            if (rms[f] < thr) continue
            val re = DoubleArray(NFFT)
            val im = DoubleArray(NFFT)
            val frame = DoubleArray(FRAME)
            for (i in 0 until FRAME) { frame[i] = x[f * HOP + i]; re[i] = frame[i] * window[i] }
            fft(re, im)
            val mel = DoubleArray(MELS) { m ->
                var e = 0.0
                for (k in 0..NFFT / 2) e += filters[m][k] * (re[k] * re[k] + im[k] * im[k])
                ln(e + 1e-10)
            }
            coefs.add(DoubleArray(COEFS) { c ->
                var s = 0.0
                for (m in 0 until MELS) s += mel[m] * cos(PI * (c + 1) * (m + 0.5) / MELS)
                s
            })
            val p = pitch(frame)
            if (p > 0) f0.add(ln(p))
        }
        if (coefs.size < 15) return null
        val v = DoubleArray(DIMS)
        for (c in 0 until COEFS) {
            val col = coefs.map { it[c] }
            val mean = col.average()
            v[c] = mean
            v[COEFS + c] = sqrt(col.sumOf { (it - mean) * (it - mean) } / col.size)
        }
        if (f0.size >= 5) {
            val m = f0.average()
            v[COEFS * 2] = m
            v[COEFS * 2 + 1] = sqrt(f0.sumOf { (it - m) * (it - m) } / f0.size)
        }
        return v
    }

    private fun weight(i: Int) = when {
        i < COEFS -> 1.0
        i < COEFS * 2 -> 0.5
        i == COEFS * 2 -> 3.0
        else -> 1.0
    }

    private fun floorFor(i: Int, mu: Double) = when {
        i < COEFS -> 0.2 * abs(mu) + 0.8
        i < COEFS * 2 -> 0.15 * abs(mu) + 0.5
        i == COEFS * 2 -> 0.05
        else -> 0.04
    }

    private fun distance(x: DoubleArray, mu: DoubleArray, sigma: DoubleArray): Double {
        var s = 0.0
        var w = 0.0
        for (i in x.indices) {
            val z = (x[i] - mu[i]) / sigma[i]
            s += weight(i) * z * z
            w += weight(i)
        }
        return sqrt(s / w)
    }

    /** Builds and saves a voiceprint from enrollment samples. Returns the acceptance threshold. */
    fun enroll(prefs: SharedPreferences, samples: List<DoubleArray>): Double {
        val n = samples.size
        val mu = DoubleArray(DIMS) { i -> samples.sumOf { it[i] } / n }
        val sigma = DoubleArray(DIMS) { i ->
            val sd = sqrt(samples.sumOf { (it[i] - mu[i]) * (it[i] - mu[i]) } / n)
            max(sd, floorFor(i, mu[i]))
        }
        // How far each sample is from the others tells us how much your own voice varies.
        var worst = 0.0
        for (k in 0 until n) {
            val others = samples.filterIndexed { idx, _ -> idx != k }
            val m2 = DoubleArray(DIMS) { i -> others.sumOf { it[i] } / others.size }
            worst = max(worst, distance(samples[k], m2, sigma))
        }
        val threshold = (worst * 1.6).coerceIn(1.8, 3.5)
        val o = JSONObject()
            .put("mu", JSONArray(mu.toList()))
            .put("sigma", JSONArray(sigma.toList()))
            .put("threshold", threshold)
        prefs.edit().putString("voiceprint", o.toString()).apply()
        return threshold
    }

    fun isEnrolled(prefs: SharedPreferences) = prefs.getString("voiceprint", "").orEmpty().isNotEmpty()

    /** Returns (matches, score). Lower scores are closer to your voice. */
    fun check(prefs: SharedPreferences, pcm: ShortArray): Pair<Boolean, Double> {
        val raw = prefs.getString("voiceprint", "").orEmpty()
        if (raw.isEmpty()) return Pair(true, 0.0)
        val x = features(pcm) ?: return Pair(false, 99.0)
        val o = JSONObject(raw)
        val mu = DoubleArray(DIMS) { o.getJSONArray("mu").getDouble(it) }
        val sigma = DoubleArray(DIMS) { o.getJSONArray("sigma").getDouble(it) }
        val strict = prefs.getFloat("vl_strict", 1f).toDouble()
        val d = distance(x, mu, sigma)
        val limit = o.getDouble("threshold") * strict
        // A clear match nudges the saved voice slightly toward how you sound now (different rooms, tired, a cold).
        if (d <= limit * 0.55) {
            val ma = o.getJSONArray("mu")
            for (i in 0 until DIMS) ma.put(i, mu[i] * 0.97 + x[i] * 0.03)
            o.put("mu", ma)
            prefs.edit().putString("voiceprint", o.toString()).apply()
        }
        return Pair(d <= limit, d)
    }

    fun toWav(pcm: ShortArray): ByteArray {
        val data = ByteArrayOutputStream()
        for (s in pcm) { data.write(s.toInt() and 0xFF); data.write((s.toInt() shr 8) and 0xFF) }
        val d = data.toByteArray()
        val h = ByteArrayOutputStream()
        fun int(v: Int) { for (i in 0 until 4) h.write((v shr (8 * i)) and 0xFF) }
        fun short(v: Int) { for (i in 0 until 2) h.write((v shr (8 * i)) and 0xFF) }
        h.write("RIFF".toByteArray()); int(36 + d.size); h.write("WAVEfmt ".toByteArray())
        int(16); short(1); short(1); int(RATE); int(RATE * 2); short(2); short(16)
        h.write("data".toByteArray()); int(d.size)
        h.write(d)
        return h.toByteArray()
    }
}

/** The settings behind "activate voice recognition", changed only by voice. */
object VoiceLock {
    @Volatile
    var enrollRequested = false

    @Volatile
    var cancelRequested = false

    /** True when the voice is being learned only to be remembered, without switching voice recognition on. */
    @Volatile
    var keepOff = false

    fun active(p: SharedPreferences) = p.getBoolean("vl_enabled", false) && VoicePrint.isEnrolled(p)
}

/** Which sounds wake Jarvis, changed by voice ("only listen for claps"). */
object Triggers {
    fun wake(p: SharedPreferences) = p.getBoolean("trig_wake", true)
    fun clap(p: SharedPreferences) = p.getBoolean("trig_clap", true)
}
