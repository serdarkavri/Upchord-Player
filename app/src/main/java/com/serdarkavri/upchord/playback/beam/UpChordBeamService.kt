package com.serdarkavri.upchord.playback.beam

import android.nfc.cardemulation.HostApduService
import android.os.Bundle

/**
 * NFC Host Card Emulation (HCE) service for UpChord Tap-to-Share.
 *
 * When this phone is armed in Beam Sender mode, touching its top edge to another
 * UpChord phone serves the Rust-encoded `UCRD` binary track packet over ISO-DEP
 * in one or two APDU roundtrips (< 150 ms).
 */
class UpChordBeamService : HostApduService() {
    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        val cmd = commandApdu ?: return SW_ERROR
        val payload = UpChordBeamState.activePayload.get() ?: return SW_NOT_FOUND

        // SELECT AID (00 A4 04 00 ...)
        if (cmd.size >= 5 && cmd[0] == 0x00.toByte() && cmd[1] == 0xA4.toByte()) {
            val totalLen = payload.size
            val firstChunk = minOf(220, totalLen)
            val resp = ByteArray(2 + firstChunk + 2)
            resp[0] = ((totalLen shr 8) and 0xFF).toByte()
            resp[1] = (totalLen and 0xFF).toByte()
            System.arraycopy(payload, 0, resp, 2, firstChunk)
            resp[resp.size - 2] = 0x90.toByte()
            resp[resp.size - 1] = 0x00.toByte()
            if (firstChunk >= totalLen) {
                UpChordBeamState.markSendDelivered()
                UpChordBeamManager.pulseHaptic(applicationContext)
            }
            return resp
        }

        // READ CHUNK (80 B0 <offset_hi> <offset_lo> <len>)
        if (cmd.size >= 5 && cmd[0] == 0x80.toByte() && cmd[1] == 0xB0.toByte()) {
            val offset = ((cmd[2].toInt() and 0xFF) shl 8) or (cmd[3].toInt() and 0xFF)
            val maxLen = cmd[4].toInt() and 0xFF
            if (offset >= payload.size || maxLen <= 0) return SW_ERROR
            val chunkLen = minOf(maxLen, payload.size - offset)
            val resp = ByteArray(chunkLen + 2)
            System.arraycopy(payload, offset, resp, 0, chunkLen)
            resp[chunkLen] = 0x90.toByte()
            resp[chunkLen + 1] = 0x00.toByte()
            if (offset + chunkLen >= payload.size) {
                UpChordBeamState.markSendDelivered()
                UpChordBeamManager.pulseHaptic(applicationContext)
            }
            return resp
        }

        return SW_ERROR
    }

    override fun onDeactivated(reason: Int) = Unit

    private companion object {
        val SW_NOT_FOUND = byteArrayOf(0x6A, 0x82.toByte())
        val SW_ERROR = byteArrayOf(0x6F, 0x00)
    }
}
