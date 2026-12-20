package com.edenwood.deepsound.calibration

import com.edenwood.deepsound.protocol.RsrBleProtocol
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Resultat brut d'une mesure micro pour un canal donne.
 */
data class ChannelMeasurement(
    val channel: RsrBleProtocol.SpeakerChannel,
    val levelDbfs: Double,
    val snrDb: Double,
    val arrivalSample: Double?,
    val correlationConfidence: Double
)

/**
 * Correction calculee prete a etre envoyee via BLE.
 */
data class ChannelCalibrationSuggestion(
    val channel: RsrBleProtocol.SpeakerChannel,
    val measuredDbfs: Double,
    val snrDb: Double,
    val recommendedGainDb: Int,
    val recommendedDistanceM: Float,
    val deltaMsFromRef: Double?,
    val lowSnrWarning: Boolean
)

/**
 * Plan complet de calibration multi-canal.
 */
data class CalibrationPlan(
    val ambientNoiseDbfs: Double,
    val targetLevelDbfs: Double,
    val referenceChannel: RsrBleProtocol.SpeakerChannel,
    val baseDistanceMeters: Float,
    val suggestions: List<ChannelCalibrationSuggestion>
)

/**
 * Moteur mathematique pur (sans dependance Android) pour l'auto-calibration acoustique :
 * - FFT radix-2
 * - Generation de chirp logarithmique & bruit rose (Paul Kellet)
 * - Mesure RMS limitee en bande (separe satellites 250-4000 Hz et caisson 35-120 Hz)
 * - Mesure de temps d'arrivee relatif par correlation croisee GCC-PHAT + interpolation parabolique
 *   (annule automatiquement la latence fixe Android / Bluetooth / HDMI / 5,8 GHz).
 */
object CalibrationMath {

    fun nextPowerOfTwo(n: Int): Int {
        var p = 1
        while (p < n) p = p shl 1
        return p
    }

    /**
     * Transformee de Fourier Rapide (Cooley-Tukey radix-2 en place).
     */
    fun fft(real: DoubleArray, imag: DoubleArray, inverse: Boolean = false) {
        val n = real.size
        require(n > 0 && (n and (n - 1)) == 0) { "La taille FFT doit etre une puissance de 2" }

        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        val sign = if (inverse) 1.0 else -1.0
        while (len <= n) {
            val ang = sign * 2.0 * PI / len
            val wLenR = cos(ang)
            val wLenI = sin(ang)
            for (i in 0 until n step len) {
                var wR = 1.0
                var wI = 0.0
                val half = len shr 1
                for (k in 0 until half) {
                    val uR = real[i + k]
                    val uI = imag[i + k]
                    val vR = real[i + k + half] * wR - imag[i + k + half] * wI
                    val vI = real[i + k + half] * wI + imag[i + k + half] * wR
                    real[i + k] = uR + vR
                    imag[i + k] = uI + vI
                    real[i + k + half] = uR - vR
                    imag[i + k + half] = uI - vI
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
            }
            len = len shl 1
        }

        if (inverse) {
            for (i in 0 until n) {
                real[i] /= n.toDouble()
                imag[i] /= n.toDouble()
            }
        }
    }

    /**
     * Genere un chirp exponentiel (sweep logarithmique) avec fenetre d'attaque/relachement Hann.
     */
    fun generateLogChirp(
        sampleRate: Int = 48_000,
        durationSec: Double = 0.65,
        fStartHz: Double = 220.0,
        fEndHz: Double = 5_500.0,
        amplitude: Double = 0.55
    ): DoubleArray {
        val count = (sampleRate * durationSec).roundToInt().coerceAtLeast(64)
        val out = DoubleArray(count)
        val kRatio = ln(fEndHz / fStartHz)
        val fadeSamples = min(count / 10, (sampleRate * 0.025).roundToInt()).coerceAtLeast(1)

        for (n in 0 until count) {
            val t = n.toDouble() / sampleRate
            val phase = 2.0 * PI * fStartHz * durationSec / kRatio * (exp(t * kRatio / durationSec) - 1.0)
            var env = 1.0
            if (n < fadeSamples) {
                env = 0.5 * (1.0 - cos(PI * n / fadeSamples))
            } else if (n > count - fadeSamples) {
                env = 0.5 * (1.0 - cos(PI * (count - n) / fadeSamples))
            }
            out[n] = amplitude * env * sin(phase)
        }
        return out
    }

    /**
     * Genere du bruit rose normalise (filtre 7 poles Paul Kellet) pour mesure SPL confortable.
     */
    fun generatePinkNoise(
        sampleRate: Int = 48_000,
        durationSec: Double = 1.2,
        amplitude: Double = 0.35,
        seed: Long = 0x5EED42L
    ): DoubleArray {
        val count = (sampleRate * durationSec).roundToInt().coerceAtLeast(64)
        val out = DoubleArray(count)
        val rng = java.util.Random(seed)
        var b0 = 0.0; var b1 = 0.0; var b2 = 0.0
        var b3 = 0.0; var b4 = 0.0; var b5 = 0.0; var b6 = 0.0
        var peak = 1e-9

        for (i in 0 until count) {
            val white = rng.nextDouble() * 2.0 - 1.0
            b0 = 0.99886 * b0 + white * 0.0555179
            b1 = 0.99332 * b1 + white * 0.0750759
            b2 = 0.96900 * b2 + white * 0.1538520
            b3 = 0.86650 * b3 + white * 0.3104856
            b4 = 0.55000 * b4 + white * 0.5329522
            b5 = -0.7616 * b5 - white * 0.0168980
            val pink = b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362
            b6 = white * 0.115926
            out[i] = pink
            peak = max(peak, kotlin.math.abs(pink))
        }

        val fade = min(count / 10, (sampleRate * 0.04).roundToInt()).coerceAtLeast(1)
        for (i in 0 until count) {
            var env = 1.0
            if (i < fade) env = 0.5 * (1.0 - cos(PI * i / fade))
            else if (i > count - fade) env = 0.5 * (1.0 - cos(PI * (count - i) / fade))
            out[i] = (out[i] / peak) * amplitude * env
        }
        return out
    }

    /**
     * Calcule le niveau RMS dans une bande de frequences [lowHz, highHz] en dBFS.
     */
    fun measureBandLevelDbfs(
        samples: DoubleArray,
        sampleRate: Int,
        lowHz: Double,
        highHz: Double
    ): Double {
        if (samples.isEmpty()) return -90.0
        val nFft = nextPowerOfTwo(samples.size)
        val re = DoubleArray(nFft)
        val im = DoubleArray(nFft)

        // Fenetre de Hann pour eviter les fuites spectrales
        var winSqSum = 0.0
        for (i in samples.indices) {
            val w = 0.5 * (1.0 - cos(2.0 * PI * i / max(1, samples.size - 1)))
            re[i] = samples[i] * w
            winSqSum += w * w
        }

        fft(re, im, inverse = false)

        val binHz = sampleRate.toDouble() / nFft
        val kMin = max(1, (lowHz / binHz).toInt())
        val kMax = min(nFft / 2 - 1, (highHz / binHz).toInt())
        if (kMax < kMin) return -90.0

        // Parseval sur les bins positifs + negatifs (facteur 2 hors DC/Nyquist)
        var energy = 0.0
        for (k in kMin..kMax) {
            val magSq = re[k] * re[k] + im[k] * im[k]
            energy += 2.0 * magSq
        }
        val meanSquare = energy / (nFft.toDouble() * max(1e-9, winSqSum))
        val rms = sqrt(max(1e-18, meanSquare))
        return max(-90.0, 20.0 * log10(rms))
    }

    fun shortPcmToNormalizedDouble(pcm: ShortArray): DoubleArray =
        DoubleArray(pcm.size) { pcm[it].toDouble() / 32768.0 }

    /**
     * Estime l'indice fractionnaire d'arrivee du chirp de reference dans l'enregistrement
     * via GCC-PHAT (Generalized Cross-Correlation with Phase Transform).
     * Retourne Pair(sampleIndex, peakOverMedianRatio).
     */
    fun estimateArrivalSampleGccPhat(
        recording: DoubleArray,
        referenceChirp: DoubleArray
    ): Pair<Double, Double> {
        if (recording.size < referenceChirp.size || referenceChirp.isEmpty()) {
            return Pair(0.0, 0.0)
        }
        val nFft = nextPowerOfTwo(recording.size + referenceChirp.size)
        val recR = DoubleArray(nFft)
        val recI = DoubleArray(nFft)
        val refR = DoubleArray(nFft)
        val refI = DoubleArray(nFft)

        for (i in recording.indices) recR[i] = recording[i]
        for (i in referenceChirp.indices) refR[i] = referenceChirp[i]

        fft(recR, recI, inverse = false)
        fft(refR, refI, inverse = false)

        val prodR = DoubleArray(nFft)
        val prodI = DoubleArray(nFft)
        for (k in 0 until nFft) {
            // X_rec * conj(X_ref)
            val r = recR[k] * refR[k] + recI[k] * refI[k]
            val im = recI[k] * refR[k] - recR[k] * refI[k]
            val mag = hypot(r, im) + 1e-10
            prodR[k] = r / mag
            prodI[k] = im / mag
        }

        fft(prodR, prodI, inverse = true)

        val validLimit = recording.size - referenceChirp.size
        var bestIdx = 0
        var bestVal = -1.0
        var absSum = 0.0
        for (i in 0..validLimit) {
            val v = prodR[i]
            absSum += kotlin.math.abs(v)
            if (v > bestVal) {
                bestVal = v
                bestIdx = i
            }
        }
        val avgAbs = absSum / max(1, validLimit + 1)
        val confidence = bestVal / max(1e-9, avgAbs)

        // Interpolation parabolique autour du pic pour resolution sub-echantillon (< 0,7 cm a 48 kHz)
        var refined = bestIdx.toDouble()
        if (bestIdx in 1 until validLimit) {
            val y0 = prodR[bestIdx - 1]
            val y1 = prodR[bestIdx]
            val y2 = prodR[bestIdx + 1]
            val denom = y0 - 2.0 * y1 + y2
            if (kotlin.math.abs(denom) > 1e-12) {
                val delta = 0.5 * (y0 - y2) / denom
                if (delta in -0.5..0.5) refined += delta
            }
        }
        return Pair(refined, confidence)
    }

    /**
     * Calcule les gains et distances recommandes pour tous les canaux mesures.
     */
    fun computeCalibrationResult(
        measurements: List<ChannelMeasurement>,
        ambientNoiseDbfs: Double,
        sampleRate: Int = 48_000,
        referenceChannel: RsrBleProtocol.SpeakerChannel = RsrBleProtocol.SpeakerChannel.FL,
        baseDistanceMeters: Float = 2.5f,
        speedOfSoundMps: Double = 343.0
    ): CalibrationPlan {
        if (measurements.isEmpty()) {
            return CalibrationPlan(ambientNoiseDbfs, -20.0, referenceChannel, baseDistanceMeters, emptyList())
        }

        val refMeasurement = measurements.find { it.channel == referenceChannel } ?: measurements.first()
        val satLevels = measurements.filter { !it.channel.isSubwoofer }.map { it.levelDbfs }
        val targetDbfs = if (satLevels.isNotEmpty()) satLevels.average() else refMeasurement.levelDbfs
        val refSample = refMeasurement.arrivalSample

        val suggestions = measurements.map { m ->
            val rawDiff = targetDbfs - m.levelDbfs
            val recGain = rawDiff.roundToInt().coerceIn(RsrBleProtocol.MIN_CH_VOL_DB, RsrBleProtocol.MAX_CH_VOL_DB)

            val deltaMs: Double?
            val recDist: Float
            if (refSample != null && m.arrivalSample != null) {
                val deltaSec = (m.arrivalSample - refSample) / sampleRate.toDouble()
                deltaMs = deltaSec * 1000.0
                val rawMeters = baseDistanceMeters + deltaSec * speedOfSoundMps
                val quantized = ((rawMeters * 10.0).roundToInt() / 10.0f)
                recDist = quantized.coerceIn(RsrBleProtocol.MIN_DIST_M, RsrBleProtocol.MAX_DIST_M)
            } else {
                deltaMs = null
                recDist = baseDistanceMeters.coerceIn(RsrBleProtocol.MIN_DIST_M, RsrBleProtocol.MAX_DIST_M)
            }

            ChannelCalibrationSuggestion(
                channel = m.channel,
                measuredDbfs = m.levelDbfs,
                snrDb = m.snrDb,
                recommendedGainDb = recGain,
                recommendedDistanceM = recDist,
                deltaMsFromRef = deltaMs,
                lowSnrWarning = m.snrDb < 8.0
            )
        }

        return CalibrationPlan(
            ambientNoiseDbfs = ambientNoiseDbfs,
            targetLevelDbfs = targetDbfs,
            referenceChannel = refMeasurement.channel,
            baseDistanceMeters = baseDistanceMeters,
            suggestions = suggestions
        )
    }
}
