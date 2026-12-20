package com.edenwood.deepsound

import com.edenwood.deepsound.calibration.CalibrationMath
import com.edenwood.deepsound.calibration.ChannelMeasurement
import com.edenwood.deepsound.protocol.RsrBleProtocol
import com.edenwood.deepsound.protocol.toHexString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CalibrationAndProtocolTest {

    @Test
    fun realDongleFrames_encodeExactlyAsCaptured() {
        assertEquals("5A 02 10 6C", RsrBleProtocol.getStatusFrame().toHexString())
        assertEquals("5A 04 11 03 08 7A", RsrBleProtocol.powerToggleFrame().toHexString())
        assertEquals("5A 04 13 04 09 7E", RsrBleProtocol.setBassFrame(4).toHexString())
        assertEquals("5A 04 14 04 05 7B", RsrBleProtocol.setChannelVolDbFrame(RsrBleProtocol.SpeakerChannel.SR, 0).toHexString())
        assertEquals("5A 04 15 04 00 77", RsrBleProtocol.setChannelDistanceMetersFrame(RsrBleProtocol.SpeakerChannel.SR, 0.0f).toHexString())
    }

    @Test
    fun parseAndApplyRealStatusFrame_decodesAllFields() {
        val statusHex = "5a 1b 40 00 05 00 00 03 09 00 00 05 01 00 05 00 05 05 05 05 05 05 00 00 00 00 00 00 ef"
        val raw = RsrBleProtocol.parseHexString(statusHex)
        val parsed = RsrBleProtocol.parseFrames(raw)
        assertEquals(1, parsed.size)
        assertTrue(parsed[0].checksumValid)
        assertEquals(RsrBleProtocol.MSG_STATUS, parsed[0].cmd)
        assertEquals(RsrBleProtocol.STATUS_LEN, parsed[0].payload.size)

        var state = RsrBleProtocol.applyNotification(RsrBleProtocol.SystemState(), parsed[0])
        assertTrue(state.statusValid)
        assertTrue(state.powerOn)
        assertEquals(RsrBleProtocol.InputSource.LINE_IN, state.source)
        assertEquals(6, state.masterVolume)
        assertEquals(4, state.bassDb)
        assertEquals(RsrBleProtocol.SoundMode.MUSIC, state.soundMode)
        assertEquals(0, state.surroundDb)
        for (ch in RsrBleProtocol.SpeakerChannel.entries) {
            assertEquals(0, state.channelVolumesDb[ch])
            assertEquals(0.0f, state.channelDistancesM[ch] ?: -1f, 0.01f)
        }

        // Single-byte report: bass (0x45) -> 0x07 => +2
        val bassReport = RsrBleProtocol.parseFrames(RsrBleProtocol.parseHexString("5a 03 45 07 a9"))
        state = RsrBleProtocol.applyNotification(state, bassReport[0])
        assertEquals(2, state.bassDb)

        // Echo 0x60: ch 4 (SR) -> 0x07 => +2 (et surround => +2)
        val chEcho = RsrBleProtocol.parseFrames(RsrBleProtocol.parseHexString("5a 04 60 04 07 c9"))
        state = RsrBleProtocol.applyNotification(state, chEcho[0])
        assertEquals(2, state.channelVolumesDb[RsrBleProtocol.SpeakerChannel.SR])
        assertEquals(2, state.surroundDb)
    }

    @Test
    fun parseFramesWithRemainder_keepsIncompleteTrailingFrame() {
        val full = RsrBleProtocol.getStatusFrame()
        val half = full.copyOfRange(0, 2)
        val (frames, consumed) = RsrBleProtocol.parseFramesWithRemainder(full + half)
        assertEquals(1, frames.size)
        assertEquals(full.size, consumed)
    }

    @Test
    fun gccPhat_recoversSyntheticDelay() {
        val sr = 48_000
        val chirp = CalibrationMath.generateLogChirp(sampleRate = sr, durationSec = 0.5, fStartHz = 250.0, fEndHz = 5000.0)
        val trueOffset = 4_200
        val rec = DoubleArray(sr * 2)
        for (i in chirp.indices) {
            rec[trueOffset + i] = chirp[i] * 0.6
        }
        val (estSample, conf) = CalibrationMath.estimateArrivalSampleGccPhat(rec, chirp)
        assertTrue("Confiance GCC-PHAT trop faible: $conf", conf > 8.0)
        assertTrue("Ecart ToF trop grand: $estSample vs $trueOffset", abs(estSample - trueOffset) < 2.0)
    }

    @Test
    fun bandLevelAndCalibrationPlan_clampsGainsToMinus5Plus5() {
        val sr = 48_000
        // Delta de 280 echantillons a 48 kHz = 5.833 ms = +2.00 m a 343 m/s
        val deltaSamples = 280.0
        val plan = CalibrationMath.computeCalibrationResult(
            measurements = listOf(
                ChannelMeasurement(RsrBleProtocol.SpeakerChannel.FL, -20.0, 30.0, 10000.0, 20.0),
                ChannelMeasurement(RsrBleProtocol.SpeakerChannel.FR, -29.0, 26.0, 10000.0, 20.0),
                ChannelMeasurement(RsrBleProtocol.SpeakerChannel.SR, -18.0, 32.0, 10000.0 + deltaSamples, 18.0)
            ),
            ambientNoiseDbfs = -50.0,
            sampleRate = sr,
            referenceChannel = RsrBleProtocol.SpeakerChannel.FL,
            baseDistanceMeters = 2.5f
        )

        val fr = plan.suggestions.find { it.channel == RsrBleProtocol.SpeakerChannel.FR }
        val srSug = plan.suggestions.find { it.channel == RsrBleProtocol.SpeakerChannel.SR }
        assertNotNull(fr)
        assertNotNull(srSug)
        // FR est a -6.67 dB sous la moyenne -> borne a +5 (limite protocole RC-B)
        assertEquals(5, fr!!.recommendedGainDb)
        assertEquals(-4, srSug!!.recommendedGainDb)
        // Distance SR = 2.5 + 2.0 = 4.5 m
        assertEquals(4.5f, srSug.recommendedDistanceM, 0.11f)
    }
}
