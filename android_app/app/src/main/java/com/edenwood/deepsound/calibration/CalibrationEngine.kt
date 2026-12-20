package com.edenwood.deepsound.calibration

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.edenwood.deepsound.protocol.RsrBleProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class CalibrationSourceMode(val label: String, val description: String) {
    AUTO_PHONE_STIMULUS(
        "Auto (Chirp + Bruit rose via Telephone)",
        "Le telephone joue le signal de mesure (BT/USB vers le dongle) et mesure au micro."
    ),
    GUIDED_EXTERNAL_TONE(
        "Guide (Piste test TV 5.1 / Atmos)",
        "Tu lances chaque canal sur ta TV/PC ou via un test 5.1, l'app mesure SPL + retard."
    )
}

data class CalibrationUiState(
    val isBusy: Boolean = false,
    val statusMessage: String = "Pret. Place le telephone a hauteur d'ecoute (point d'ecoute principal).",
    val liveLevelDbfs: Double = -80.0,
    val ambientNoiseDbfs: Double? = null,
    val mode: CalibrationSourceMode = CalibrationSourceMode.AUTO_PHONE_STIMULUS,
    val baseDistanceMeters: Float = 2.5f,
    val selectedChannels: Set<RsrBleProtocol.SpeakerChannel> = RsrBleProtocol.SpeakerChannel.entries.toSet(),
    val activeChannel: RsrBleProtocol.SpeakerChannel? = null,
    val measurements: Map<RsrBleProtocol.SpeakerChannel, ChannelMeasurement> = emptyMap(),
    val plan: CalibrationPlan? = null,
    val lastError: String? = null
)

/**
 * Moteur de capture AudioRecord (48 kHz brut sans AGC) et de lecture AudioTrack
 * pour calibrer tous les canaux du home cinema SP7412.
 */
class CalibrationEngine {

    companion object {
        const val SAMPLE_RATE = 48_000
    }

    private val _state = MutableStateFlow(CalibrationUiState())
    val state: StateFlow<CalibrationUiState> = _state.asStateFlow()

    fun setMode(mode: CalibrationSourceMode) {
        _state.value = _state.value.copy(mode = mode)
    }

    fun setBaseDistanceMeters(meters: Float) {
        val clamped = meters.coerceIn(0.5f, 8.0f)
        _state.value = _state.value.copy(baseDistanceMeters = clamped)
        recomputePlan()
    }

    fun toggleChannelSelection(channel: RsrBleProtocol.SpeakerChannel) {
        val cur = _state.value.selectedChannels
        val updated = if (cur.contains(channel)) cur - channel else cur + channel
        if (updated.isNotEmpty()) {
            _state.value = _state.value.copy(selectedChannels = updated)
        }
    }

    fun resetMeasurements() {
        _state.value = _state.value.copy(
            ambientNoiseDbfs = null,
            measurements = emptyMap(),
            plan = null,
            lastError = null,
            statusMessage = "Mesures reinitialisees."
        )
    }

    suspend fun measureAmbientNoise(): Double? = withContext(Dispatchers.Default) {
        _state.value = _state.value.copy(
            isBusy = true,
            lastError = null,
            statusMessage = "Mesure du bruit ambiant (silence pendant 1,2 s)..."
        )
        return@withContext try {
            val pcm = recordPcm(durationMs = 1200)
            val d = CalibrationMath.shortPcmToNormalizedDouble(pcm)
            val level = CalibrationMath.measureBandLevelDbfs(d, SAMPLE_RATE, 60.0, 6000.0)
            _state.value = _state.value.copy(
                isBusy = false,
                ambientNoiseDbfs = level,
                liveLevelDbfs = level,
                statusMessage = "Bruit ambiant mesure : ${"%.1f".format(level)} dBFS"
            )
            recomputePlan()
            level
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                isBusy = false,
                lastError = "Erreur micro : ${e.message}",
                statusMessage = "Impossible d'ouvrir le microphone."
            )
            null
        }
    }

    /**
     * Mesure un canal individuel : SPL bande limitee + temps d'arrivee par chirp GCC-PHAT.
     */
    suspend fun measureChannel(
        channel: RsrBleProtocol.SpeakerChannel,
        onBeforePlayBleTrigger: (() -> Unit)? = null
    ): ChannelMeasurement? = coroutineScope {
        val mode = _state.value.mode
        val ambient = _state.value.ambientNoiseDbfs ?: measureAmbientNoise() ?: -65.0

        _state.value = _state.value.copy(
            isBusy = true,
            activeChannel = channel,
            lastError = null,
            statusMessage = "Mesure de ${channel.frenchLabel}..."
        )

        return@coroutineScope try {
            onBeforePlayBleTrigger?.invoke()
            delay(150)

            val fLow = if (channel.isSubwoofer) 38.0 else 220.0
            val fHigh = if (channel.isSubwoofer) 125.0 else 4800.0
            val chirp = CalibrationMath.generateLogChirp(
                sampleRate = SAMPLE_RATE,
                durationSec = 0.65,
                fStartHz = if (channel.isSubwoofer) 38.0 else 250.0,
                fEndHz = if (channel.isSubwoofer) 130.0 else 5500.0,
                amplitude = 0.55
            )
            val pink = CalibrationMath.generatePinkNoise(
                sampleRate = SAMPLE_RATE,
                durationSec = 0.90,
                amplitude = 0.35
            )

            // Capture pendant 2.3 secondes pendant que le signal est joue
            val recJob = async(Dispatchers.IO) { recordPcm(durationMs = 2300) }
            if (mode == CalibrationSourceMode.AUTO_PHONE_STIMULUS) {
                delay(200)
                withContext(Dispatchers.IO) {
                    val panLeft = channel == RsrBleProtocol.SpeakerChannel.FL || channel == RsrBleProtocol.SpeakerChannel.SL
                    val panRight = channel == RsrBleProtocol.SpeakerChannel.FR || channel == RsrBleProtocol.SpeakerChannel.SR
                    val lGain = if (panLeft || !panRight) 1.0f else 0.0f
                    val rGain = if (panRight || !panLeft) 1.0f else 0.0f
                    playSignalStereo(chirp, lGain, rGain)
                    delay(150)
                    playSignalStereo(pink, lGain, rGain)
                }
            }

            val pcm = recJob.await()
            val samples = CalibrationMath.shortPcmToNormalizedDouble(pcm)
            val bandDbfs = CalibrationMath.measureBandLevelDbfs(samples, SAMPLE_RATE, fLow, fHigh)
            val snr = bandDbfs - ambient

            val arrivalResult = if (mode == CalibrationSourceMode.AUTO_PHONE_STIMULUS) {
                CalibrationMath.estimateArrivalSampleGccPhat(samples, chirp)
            } else null

            val measurement = ChannelMeasurement(
                channel = channel,
                levelDbfs = bandDbfs,
                snrDb = snr,
                arrivalSample = arrivalResult?.first,
                correlationConfidence = arrivalResult?.second ?: 0.0
            )

            val updated = _state.value.measurements + (channel to measurement)
            _state.value = _state.value.copy(
                isBusy = false,
                activeChannel = null,
                liveLevelDbfs = bandDbfs,
                measurements = updated,
                statusMessage = "${channel.shortLabel} : ${"%.1f".format(bandDbfs)} dBFS (SNR ${"%.1f".format(snr)} dB)"
            )
            recomputePlan()
            measurement
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                isBusy = false,
                activeChannel = null,
                lastError = "Erreur mesure ${channel.shortLabel} : ${e.message}",
                statusMessage = "Echec de la mesure sur ${channel.shortLabel}."
            )
            null
        }
    }

    private fun recomputePlan() {
        val st = _state.value
        val list = st.selectedChannels.mapNotNull { st.measurements[it] }
        if (list.isEmpty()) return
        val ambient = st.ambientNoiseDbfs ?: -65.0
        val refCh = if (st.measurements.containsKey(RsrBleProtocol.SpeakerChannel.FL)) {
            RsrBleProtocol.SpeakerChannel.FL
        } else list.first().channel
        val plan = CalibrationMath.computeCalibrationResult(
            measurements = list,
            ambientNoiseDbfs = ambient,
            sampleRate = SAMPLE_RATE,
            referenceChannel = refCh,
            baseDistanceMeters = st.baseDistanceMeters
        )
        _state.value = _state.value.copy(plan = plan)
    }

    @SuppressLint("MissingPermission")
    private fun recordPcm(durationMs: Int): ShortArray {
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE / 4)

        val sources = listOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )

        var recorder: AudioRecord? = null
        for (src in sources) {
            try {
                val candidate = AudioRecord(
                    src,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    recorder = candidate
                    break
                } else {
                    candidate.release()
                }
            } catch (_: Exception) {
            }
        }
        val activeRec = recorder ?: throw IllegalStateException("Microphone non disponible (verifier permission RECORD_AUDIO)")

        val out = ShortArray(totalSamples)
        var offset = 0
        try {
            activeRec.startRecording()
            val chunk = ShortArray(2048)
            while (offset < totalSamples) {
                val toRead = minOf(chunk.size, totalSamples - offset)
                val read = activeRec.read(chunk, 0, toRead)
                if (read <= 0) break
                System.arraycopy(chunk, 0, out, offset, read)
                offset += read

                // Mise a jour du VU-metre en temps reel
                val dbl = DoubleArray(read) { chunk[it].toDouble() / 32768.0 }
                val lvl = CalibrationMath.measureBandLevelDbfs(dbl, SAMPLE_RATE, 60.0, 6000.0)
                _state.value = _state.value.copy(liveLevelDbfs = lvl)
            }
        } finally {
            try {
                activeRec.stop()
            } catch (_: Exception) {
            }
            activeRec.release()
        }
        return if (offset == totalSamples) out else out.copyOf(offset)
    }

    private fun playSignalStereo(monoSamples: DoubleArray, leftGain: Float, rightGain: Float) {
        val stereo = ShortArray(monoSamples.size * 2)
        for (i in monoSamples.indices) {
            val s = monoSamples[i].coerceIn(-1.0, 1.0)
            stereo[2 * i] = (s * leftGain * 32767.0).roundToInt().toShort()
            stereo[2 * i + 1] = (s * rightGain * 32767.0).roundToInt().toShort()
        }
        val byteLen = stereo.size * 2
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(byteLen.coerceAtLeast(8192))
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(stereo, 0, stereo.size)
            track.play()
            val durMs = (monoSamples.size * 1000L) / SAMPLE_RATE
            Thread.sleep(durMs + 60L)
        } finally {
            try {
                track.stop()
            } catch (_: Exception) {
            }
            track.release()
        }
    }
}
