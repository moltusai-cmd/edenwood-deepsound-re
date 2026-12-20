package com.edenwood.deepsound.protocol

import java.util.UUID
import kotlin.math.roundToInt

/**
 * Protocole BLE GATT reel de l'Edenwood Deep Sound (dongle "RC-B").
 *
 * Verifie sur materiel reel (reference : Bluicie/ha-edenwood-deepsound) :
 * - Nom BLE : "RC-B", Manufacturer ID 0x5352 ("RS"), payload "RRC2405"
 * - Service : 8283822d-1992-9364-6566-2d6676698267
 * - Caract. : 82838219-9293-6465-6667-738350524951 (write, write-no-resp, notify, CCCD 0x2902)
 * - Trame   : [0x5A, LEN, TYPE, ...payload, SUM]
 *   ou LEN = nombre d'octets apres LEN (= TYPE + payload + SUM)
 *   et SUM = somme de tous les octets precedents & 0xFF.
 */
object RsrBleProtocol {

    val SERVICE_UUID: UUID = UUID.fromString("8283822d-1992-9364-6566-2d6676698267")
    val CHAR_UUID: UUID = UUID.fromString("82838219-9293-6465-6667-738350524951")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val MANUFACTURER_ID: Int = 0x5352 // "RS"
    const val DEVICE_BLE_NAME: String = "RC-B"
    const val SYNC_BYTE: Int = 0x5A

    // Commandes client -> dongle
    const val CMD_GET_STATUS: Int = 0x10      // reponse : trame 0x40 (25 octets)
    const val CMD_KEY: Int = 0x11             // touche telecommande (03 08 = power toggle)
    const val CMD_SET_SOURCE: Int = 0x12      // 1 octet source (systeme allume uniquement)
    const val CMD_SET_SETTING: Int = 0x13     // 2 octets : <id, valeur>
    const val CMD_SET_CH_VOL: Int = 0x14      // 2 octets : <ch 1..6, val+5>
    const val CMD_SET_CH_DISTANCE: Int = 0x15 // 2 octets : <ch 1..6, dm>
    const val CMD_GET_SW_VERSION: Int = 0x16

    // Reponses dongle -> client
    const val MSG_STATUS: Int = 0x40          // statut complet (payload 25 octets)
    const val MSG_REPORT_LAST: Int = 0x5F     // 0x41..0x5F : mise a jour 1 octet (idx = type - 0x40)
    const val RESP_CH_VOL: Int = 0x60         // echo [ch, val]
    const val RESP_CH_DISTANCE: Int = 0x61    // echo [ch, val]

    // Sous-identifiants pour CMD_SET_SETTING (0x13)
    object SoundSettingId {
        const val VOLUME: Int = 0x01          // VOL / 2 (0..50)
        const val MUTE: Int = 0x02            // 0 = off, 1 = on
        const val BASS: Int = 0x04            // level + 5 (0..10)
        const val SURROUND: Int = 0x07        // level + 5 (0..10), lie au canal 4
        const val MODE: Int = 0x08            // 0x00 Cinema, 0x01 Music, 0x03 Standard
    }

    // Index dans le payload de 25 octets de la trame 0x40 (octet de trame = index + 3)
    const val STATUS_LEN = 25
    const val IDX_SOURCE = 1
    const val IDX_BT_CONNECTED = 2
    const val IDX_VOLUME = 4
    const val IDX_BASS = 5
    const val IDX_MUTE = 7
    const val IDX_SURROUND = 8
    const val IDX_MODE = 9

    const val SOURCE_STANDBY: Int = 0x02
    const val VOLUME_MAX: Int = 100
    const val LEVEL_OFFSET: Int = 5
    const val MIN_CH_VOL_DB: Int = -5
    const val MAX_CH_VOL_DB: Int = 5
    const val MIN_DIST_M: Float = 0.0f
    const val MAX_DIST_M: Float = 10.0f

    enum class SpeakerChannel(
        val index: Int,
        val shortLabel: String,
        val frenchLabel: String,
        val isSubwoofer: Boolean = false
    ) {
        FL(1, "FL", "Canal 1 (FL)"),
        FR(2, "FR", "Canal 2 (FR)"),
        SL(3, "SL", "Canal 3 (SL)"),
        SR(4, "SR", "Canal 4 (SR / SUR)"),
        SW(5, "SW", "Canal 5 (SW)", isSubwoofer = true),
        HEIGHT(6, "H/C", "Canal 6 (Hauteur / Centre)");

        companion object {
            fun fromIndex(idx: Int): SpeakerChannel? = entries.find { it.index == idx }
        }
    }

    enum class InputSource(val code: Int, val label: String) {
        BLUETOOTH(0x03, "Bluetooth"),
        LINE_IN(0x05, "Line In"),
        USB(0x06, "USB"),
        HDMI(0x07, "HDMI eARC");

        companion object {
            fun fromCode(code: Int): InputSource? = entries.find { it.code == code }
        }
    }

    enum class SoundMode(val value: Int, val label: String) {
        CINEMA(0x00, "Cinema"),
        MUSIC(0x01, "Musique"),
        STANDARD(0x03, "Standard");

        companion object {
            fun fromValue(v: Int): SoundMode? = entries.find { it.value == v }
        }
    }

    data class SystemState(
        val statusValid: Boolean = false,
        val powerOn: Boolean = false,
        val btAudioConnected: Boolean = false,
        val masterVolume: Int = 0,
        val muted: Boolean = false,
        val source: InputSource = InputSource.HDMI,
        val soundMode: SoundMode = SoundMode.CINEMA,
        val bassDb: Int = 0,
        val surroundDb: Int = 0,
        val channelVolumesDb: Map<SpeakerChannel, Int> = SpeakerChannel.entries.associateWith { 0 },
        val channelDistancesM: Map<SpeakerChannel, Float> = SpeakerChannel.entries.associateWith { 0.0f },
        val rawStatusPayload: ByteArray = ByteArray(STATUS_LEN)
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SystemState) return false
            return statusValid == other.statusValid &&
                powerOn == other.powerOn &&
                btAudioConnected == other.btAudioConnected &&
                masterVolume == other.masterVolume &&
                muted == other.muted &&
                source == other.source &&
                soundMode == other.soundMode &&
                bassDb == other.bassDb &&
                surroundDb == other.surroundDb &&
                channelVolumesDb == other.channelVolumesDb &&
                channelDistancesM == other.channelDistancesM &&
                rawStatusPayload.contentEquals(other.rawStatusPayload)
        }

        override fun hashCode(): Int {
            var result = statusValid.hashCode()
            result = 31 * result + powerOn.hashCode()
            result = 31 * result + btAudioConnected.hashCode()
            result = 31 * result + masterVolume
            result = 31 * result + muted.hashCode()
            result = 31 * result + source.hashCode()
            result = 31 * result + soundMode.hashCode()
            result = 31 * result + bassDb
            result = 31 * result + surroundDb
            result = 31 * result + channelVolumesDb.hashCode()
            result = 31 * result + channelDistancesM.hashCode()
            result = 31 * result + rawStatusPayload.contentHashCode()
            return result
        }
    }

    data class ParsedFrame(
        val cmd: Int,
        val payload: ByteArray,
        val rawBytes: ByteArray,
        val checksumValid: Boolean
    )

    /**
     * Construit une trame BLE :
     * [0x5A, LEN, TYPE, ...payload, SUM] avec LEN = len(TYPE + payload + SUM) = payload.size + 2.
     */
    fun buildFrame(cmd: Int, payload: ByteArray = byteArrayOf()): ByteArray {
        val len = 1 + payload.size + 1
        val out = ByteArray(2 + len)
        out[0] = SYNC_BYTE.toByte()
        out[1] = (len and 0xFF).toByte()
        out[2] = (cmd and 0xFF).toByte()
        for (i in payload.indices) {
            out[3 + i] = payload[i]
        }
        var sum = 0
        for (i in 0 until out.size - 1) {
            sum += out[i].toInt() and 0xFF
        }
        out[out.size - 1] = (sum and 0xFF).toByte()
        return out
    }

    fun getStatusFrame(): ByteArray = buildFrame(CMD_GET_STATUS)

    fun powerToggleFrame(): ByteArray = buildFrame(CMD_KEY, byteArrayOf(0x03, 0x08))

    fun setSourceFrame(source: InputSource): ByteArray =
        buildFrame(CMD_SET_SOURCE, byteArrayOf(source.code.toByte()))

    fun setVolumeFrame(volume0to100: Int): ByteArray {
        val v = volume0to100.coerceIn(0, VOLUME_MAX)
        return buildFrame(CMD_SET_SETTING, byteArrayOf(SoundSettingId.VOLUME.toByte(), (v / 2).toByte()))
    }

    fun setMuteFrame(muted: Boolean): ByteArray =
        buildFrame(CMD_SET_SETTING, byteArrayOf(SoundSettingId.MUTE.toByte(), (if (muted) 1 else 0).toByte()))

    fun setBassFrame(level: Int): ByteArray {
        val clamped = level.coerceIn(MIN_CH_VOL_DB, MAX_CH_VOL_DB)
        return buildFrame(CMD_SET_SETTING, byteArrayOf(SoundSettingId.BASS.toByte(), (clamped + LEVEL_OFFSET).toByte()))
    }

    fun setSurroundFrame(level: Int): ByteArray {
        val clamped = level.coerceIn(MIN_CH_VOL_DB, MAX_CH_VOL_DB)
        return buildFrame(CMD_SET_SETTING, byteArrayOf(SoundSettingId.SURROUND.toByte(), (clamped + LEVEL_OFFSET).toByte()))
    }

    fun setSoundModeFrame(mode: SoundMode): ByteArray =
        buildFrame(CMD_SET_SETTING, byteArrayOf(SoundSettingId.MODE.toByte(), mode.value.toByte()))

    fun setChannelVolDbFrame(channel: SpeakerChannel, db: Int): ByteArray {
        val clamped = db.coerceIn(MIN_CH_VOL_DB, MAX_CH_VOL_DB)
        return buildFrame(CMD_SET_CH_VOL, byteArrayOf(channel.index.toByte(), (clamped + LEVEL_OFFSET).toByte()))
    }

    fun setChannelDistanceMetersFrame(channel: SpeakerChannel, meters: Float): ByteArray {
        val dm = (meters.coerceIn(MIN_DIST_M, MAX_DIST_M) * 10f).roundToInt().coerceIn(0, 100)
        return buildFrame(CMD_SET_CH_DISTANCE, byteArrayOf(channel.index.toByte(), dm.toByte()))
    }

    /**
     * Extrait les trames completes d'un flux d'octets et retourne (trames, nbOctetsConsommes).
     */
    fun parseFramesWithRemainder(stream: ByteArray): Pair<List<ParsedFrame>, Int> {
        val frames = mutableListOf<ParsedFrame>()
        var i = 0
        var lastConsumedEnd = 0
        while (i + 4 <= stream.size) {
            if ((stream[i].toInt() and 0xFF) != SYNC_BYTE) {
                i++
                lastConsumedEnd = i
                continue
            }
            val len = stream[i + 1].toInt() and 0xFF
            val totalLen = 2 + len
            if (len < 2) {
                i++
                lastConsumedEnd = i
                continue
            }
            if (i + totalLen > stream.size) {
                // Trame incomplete : attendre la suite sans jeter ces octets
                break
            }
            val slice = stream.copyOfRange(i, i + totalLen)
            var sum = 0
            for (k in 0 until totalLen - 1) {
                sum += slice[k].toInt() and 0xFF
            }
            val expectedCks = sum and 0xFF
            val actualCks = slice[totalLen - 1].toInt() and 0xFF
            val cmd = slice[2].toInt() and 0xFF
            val payload = slice.copyOfRange(3, totalLen - 1)
            frames.add(
                ParsedFrame(
                    cmd = cmd,
                    payload = payload,
                    rawBytes = slice,
                    checksumValid = (expectedCks == actualCks)
                )
            )
            i += totalLen
            lastConsumedEnd = i
        }
        return frames to lastConsumedEnd
    }

    fun parseFrames(stream: ByteArray): List<ParsedFrame> = parseFramesWithRemainder(stream).first

    private fun decodeStatusPayload(payload: ByteArray, valid: Boolean): SystemState {
        val srcCode = payload[IDX_SOURCE].toInt() and 0xFF
        val isOn = srcCode != SOURCE_STANDBY
        val source = InputSource.fromCode(srcCode) ?: InputSource.HDMI
        val btConn = (payload[IDX_BT_CONNECTED].toInt() and 0xFF) != 0
        val vol = ((payload[IDX_VOLUME].toInt() and 0xFF) * 2).coerceIn(0, VOLUME_MAX)
        val bass = ((payload[IDX_BASS].toInt() and 0xFF) - LEVEL_OFFSET).coerceIn(MIN_CH_VOL_DB, MAX_CH_VOL_DB)
        val muted = (payload[IDX_MUTE].toInt() and 0xFF) != 0
        val surround = ((payload[IDX_SURROUND].toInt() and 0xFF) - LEVEL_OFFSET).coerceIn(MIN_CH_VOL_DB, MAX_CH_VOL_DB)
        val mode = SoundMode.fromValue(payload[IDX_MODE].toInt() and 0xFF) ?: SoundMode.CINEMA

        val chVols = SpeakerChannel.entries.associateWith { ch ->
            val raw = payload[12 + ch.index].toInt() and 0xFF
            (raw - LEVEL_OFFSET).coerceIn(MIN_CH_VOL_DB, MAX_CH_VOL_DB)
        }
        val chDists = SpeakerChannel.entries.associateWith { ch ->
            val raw = payload[18 + ch.index].toInt() and 0xFF
            (raw / 10f).coerceIn(MIN_DIST_M, MAX_DIST_M)
        }

        return SystemState(
            statusValid = valid,
            powerOn = isOn,
            btAudioConnected = btConn,
            masterVolume = vol,
            muted = muted,
            source = source,
            soundMode = mode,
            bassDb = bass,
            surroundDb = surround,
            channelVolumesDb = chVols,
            channelDistancesM = chDists,
            rawStatusPayload = payload.copyOf()
        )
    }

    /**
     * Applique une trame notifiee par le dongle RC-B sur SystemState.
     */
    fun applyNotification(current: SystemState, frame: ParsedFrame): SystemState {
        if (!frame.checksumValid) return current
        val p = frame.payload
        return when {
            frame.cmd == MSG_STATUS && p.size == STATUS_LEN -> {
                decodeStatusPayload(p, valid = true)
            }
            frame.cmd in (MSG_STATUS + 1)..MSG_REPORT_LAST && p.size == 1 -> {
                val idx = frame.cmd - MSG_STATUS
                if (idx in 0 until STATUS_LEN) {
                    val buf = current.rawStatusPayload.copyOf()
                    buf[idx] = p[0]
                    decodeStatusPayload(buf, valid = current.statusValid)
                } else current
            }
            frame.cmd == RESP_CH_VOL && p.size >= 2 -> {
                val ch = p[0].toInt() and 0xFF
                if (ch in 1..6) {
                    val buf = current.rawStatusPayload.copyOf()
                    buf[12 + ch] = p[1]
                    if (ch == 4) {
                        buf[IDX_SURROUND] = p[1]
                    }
                    decodeStatusPayload(buf, valid = current.statusValid)
                } else current
            }
            frame.cmd == RESP_CH_DISTANCE && p.size >= 2 -> {
                val ch = p[0].toInt() and 0xFF
                if (ch in 1..6) {
                    val buf = current.rawStatusPayload.copyOf()
                    buf[18 + ch] = p[1]
                    decodeStatusPayload(buf, valid = current.statusValid)
                } else current
            }
            else -> current
        }
    }

    fun parseHexString(hex: String): ByteArray {
        val cleaned = hex.replace(Regex("[^0-9A-Fa-f]"), "")
        require(cleaned.length % 2 == 0) { "La chaine hexadecimale doit contenir un nombre pair de chiffres." }
        return ByteArray(cleaned.length / 2) { idx ->
            cleaned.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}

fun ByteArray.toHexString(): String =
    joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
