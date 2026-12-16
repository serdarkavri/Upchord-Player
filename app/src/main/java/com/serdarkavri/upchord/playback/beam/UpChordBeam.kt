package com.serdarkavri.upchord.playback.beam

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.nfc.cardemulation.CardEmulation
import android.os.Bundle
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.serdarkavri.upchord.data.DebugLog
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.playback.audio.RustDsp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicReference

/**
 * Decoded UpChord NFC Beam payload (encoded & CRC-32 verified by Rust `libupchord_dsp.so`).
 */
data class BeamPacket(
    val isLocalFile: Boolean,
    val positionMs: Long,
    val videoId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String,
    val localEndpoint: String = "",
)

/**
 * Shared state between the NFC HCE sender service, ReaderMode receiver,
 * local LAN P2P file streamer, and the Liquid Glass Compose overlay.
 */
enum class BeamSheetMode { SEND, RECEIVE }

object UpChordBeamState {
    private val _sendingTrack = MutableStateFlow<BeamPacket?>(null)
    val sendingTrack: StateFlow<BeamPacket?> = _sendingTrack.asStateFlow()

    private val _sendDelivered = MutableStateFlow(false)
    val sendDelivered: StateFlow<Boolean> = _sendDelivered.asStateFlow()

    private val _incomingTrack = MutableStateFlow<BeamPacket?>(null)
    val incomingTrack: StateFlow<BeamPacket?> = _incomingTrack.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Float?>(null)
    val downloadProgress: StateFlow<Float?> = _downloadProgress.asStateFlow()

    private val _sendRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val sendRequests: SharedFlow<Unit> = _sendRequests.asSharedFlow()

    fun requestSendCurrentTrack() {
        _sendRequests.tryEmit(Unit)
    }

    internal val activePayload = AtomicReference<ByteArray?>(null)

    internal fun setSending(packet: BeamPacket?, payload: ByteArray?) {
        activePayload.set(payload)
        _sendDelivered.value = false
        _sendingTrack.value = packet
    }

    internal fun markSendDelivered() {
        _sendDelivered.value = true
    }

    internal fun setIncoming(packet: BeamPacket?) {
        _downloadProgress.value = null
        _incomingTrack.value = packet
    }

    internal fun setDownloadProgress(progress: Float?) {
        _downloadProgress.value = progress
    }

    private val _receivingActive = MutableStateFlow(false)
    val receivingActive: StateFlow<Boolean> = _receivingActive.asStateFlow()

    private val _sheetVisible = MutableStateFlow(false)
    val sheetVisible: StateFlow<Boolean> = _sheetVisible.asStateFlow()

    private val _sheetMode = MutableStateFlow(BeamSheetMode.RECEIVE)
    val sheetMode: StateFlow<BeamSheetMode> = _sheetMode.asStateFlow()

    private val _pendingSendSong = MutableStateFlow<Song?>(null)
    val pendingSendSong: StateFlow<Song?> = _pendingSendSong.asStateFlow()

    fun openBeamSheet(mode: BeamSheetMode, song: Song? = null) {
        _pendingSendSong.value = song
        _sheetMode.value = mode
        _sheetVisible.value = true
    }

    fun setSheetMode(mode: BeamSheetMode) {
        _sheetMode.value = mode
    }

    fun closeBeamSheet() {
        _sheetVisible.value = false
        _receivingActive.value = false
        _pendingSendSong.value = null
    }

    fun setReceivingActive(active: Boolean) {
        _receivingActive.value = active
    }

    fun dismissIncoming() {
        _downloadProgress.value = null
        _incomingTrack.value = null
    }
}

/**
 * Coordinates phone-to-phone NFC Tap-to-Share:
 * - Sender phone broadcasts a compact Rust-encoded `UCRD` binary packet via [UpChordBeamService] (HCE)
 *   and, for local audio files, opens a 1-time token-authenticated LAN TCP stream.
 * - Receiver phone reads the packet via NFC ReaderMode (`IsoDep`), verifies CRC-32 in Rust,
 *   fires haptic feedback, and triggers the Liquid Glass top-edge bloom overlay.
 */
object UpChordBeamManager {
    private const val TAG = "UpChordBeam"
    private const val SEND_TIMEOUT_MS = 60_000L
    private const val HANDSHAKE_PREFIX = "UPCHORD_BEAM "

    // ISO 7816-4 SELECT AID for F0555043484F5244 ("F0" + "UPCHORD")
    internal val AID_BYTES = byteArrayOf(
        0xF0.toByte(), 0x55, 0x50, 0x43, 0x48, 0x4F, 0x52, 0x44,
    )
    private val SELECT_APDU = byteArrayOf(
        0x00, 0xA4.toByte(), 0x04, 0x00, AID_BYTES.size.toByte(),
    ) + AID_BYTES + byteArrayOf(0x00)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var timeoutJob: Job? = null

    fun isNfcAvailable(context: Context): Boolean =
        runCatching { NfcAdapter.getDefaultAdapter(context) != null }.getOrDefault(false)

    fun isNfcEnabled(context: Context): Boolean =
        runCatching { NfcAdapter.getDefaultAdapter(context)?.isEnabled == true }.getOrDefault(false)

    /**
     * Puts this phone into NFC Beam Sender mode for [song] at [positionMs].
     * For local audio files (`song.localUri != null`), also starts a 1-time LAN TCP server.
     */
    fun startSending(context: Context, song: Song, positionMs: Long) {
        stopSending()
        val appContext = context.applicationContext
        val localUri = song.localUri
        val localEndpoint = if (!localUri.isNullOrBlank()) {
            startLocalFileServer(appContext, localUri, song.title)
        } else {
            ""
        }
        val safePos = positionMs.coerceAtLeast(0L)
        val art = song.thumbnailUrl.orEmpty()
        val payload = RustDsp.encodeBeamPacket(
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            artworkUrl = art,
            positionMs = safePos,
            localEndpoint = localEndpoint,
        ) ?: return

        val packet = BeamPacket(
            isLocalFile = localEndpoint.isNotBlank(),
            positionMs = safePos,
            videoId = song.videoId,
            title = song.title,
            artist = song.artist,
            artworkUrl = art,
            localEndpoint = localEndpoint,
        )
        UpChordBeamState.setSending(packet, payload)
        DebugLog.d(TAG, "Sender armed: '${song.title}' (${payload.size} B, local=${packet.isLocalFile})")

        timeoutJob = scope.launch {
            delay(SEND_TIMEOUT_MS)
            stopSending()
        }
    }

    fun stopSending() {
        timeoutJob?.cancel()
        timeoutJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        UpChordBeamState.setSending(null, null)
    }

    /**
     * Enables or disables NFC ReaderMode on [activity].
     * Automatically pauses ReaderMode while this phone is actively *sending* so two
     * touching phones never collide in dual-reader mode.
     */
    fun syncReaderMode(activity: Activity, active: Boolean) {
        val adapter = runCatching { NfcAdapter.getDefaultAdapter(activity) }.getOrNull() ?: return
        val cardEmulation = runCatching { CardEmulation.getInstance(adapter) }.getOrNull()
        val isSending = active && UpChordBeamState.sendingTrack.value != null

        if (isSending) {
            // Sender mode: disable ReaderMode so phones never collide, and force HCE priority
            runCatching { adapter.disableReaderMode(activity) }
            runCatching {
                cardEmulation?.setPreferredService(
                    activity,
                    ComponentName(activity, UpChordBeamService::class.java),
                )
            }.onFailure { err ->
                Log.d(TAG, "setPreferredService skipped: ${err.message}")
            }
            return
        }

        // Not sending: release preferred HCE service
        runCatching { cardEmulation?.unsetPreferredService(activity) }

        val shouldRead = active &&
            (UpChordBeamState.receivingActive.value || AppSettings.nfcBeamEnabled.value)
        if (!shouldRead) {
            runCatching { adapter.disableReaderMode(activity) }
            return
        }

        // Enable both NFC-A and NFC-B so Samsung/Qualcomm/Pixel HCE controllers are all discovered
        val flags = NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or
            NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
        val extras = Bundle().apply {
            putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 250)
        }
        runCatching {
            adapter.enableReaderMode(
                activity,
                { tag -> handleDiscoveredTag(activity.applicationContext, tag) },
                flags,
                extras,
            )
        }.onFailure { err ->
            Log.d(TAG, "enableReaderMode skipped: ${err.message}")
        }
    }

    private fun handleDiscoveredTag(context: Context, tag: Tag) {
        val isoDep = IsoDep.get(tag) ?: return
        try {
            isoDep.connect()
            isoDep.timeout = 4000
            val firstResp = isoDep.transceive(SELECT_APDU)
            if (!isSuccessSw(firstResp) || firstResp.size < 4) return

            val totalLen = ((firstResp[0].toInt() and 0xFF) shl 8) or (firstResp[1].toInt() and 0xFF)
            if (totalLen <= 0 || totalLen > 2048) return

            val out = ByteArray(totalLen)
            var copied = minOf(firstResp.size - 4, totalLen)
            System.arraycopy(firstResp, 2, out, 0, copied)

            while (copied < totalLen) {
                val want = minOf(220, totalLen - copied)
                val readCmd = byteArrayOf(
                    0x80.toByte(),
                    0xB0.toByte(),
                    ((copied shr 8) and 0xFF).toByte(),
                    (copied and 0xFF).toByte(),
                    want.toByte(),
                )
                val chunkResp = isoDep.transceive(readCmd)
                if (!isSuccessSw(chunkResp) || chunkResp.size <= 2) return
                val got = minOf(chunkResp.size - 2, totalLen - copied)
                System.arraycopy(chunkResp, 0, out, copied, got)
                copied += got
            }

            val decoded = decodePacket(out) ?: return
            pulseHaptic(context)
            DebugLog.d(TAG, "Received NFC track: '${decoded.title}' (${out.size} B, local=${decoded.isLocalFile})")
            UpChordBeamState.setReceivingActive(false)
            UpChordBeamState.setIncoming(decoded)
        } catch (err: Exception) {
            Log.d(TAG, "NFC read ended: ${err.message}")
        } finally {
            runCatching { isoDep.close() }
        }
    }

    private fun isSuccessSw(resp: ByteArray): Boolean =
        resp.size >= 2 &&
            resp[resp.size - 2] == 0x90.toByte() &&
            resp[resp.size - 1] == 0x00.toByte()

    internal fun decodePacket(bytes: ByteArray): BeamPacket? {
        val raw = RustDsp.decodeBeamPacket(bytes) ?: return null
        val parts = raw.split('\u001F')
        if (parts.size < 7) return null
        val flags = parts[0].toIntOrNull() ?: 0
        val posMs = parts[1].toLongOrNull() ?: 0L
        return BeamPacket(
            isLocalFile = (flags and 1) != 0,
            positionMs = posMs,
            videoId = parts[2],
            title = parts[3],
            artist = parts[4],
            artworkUrl = parts[5],
            localEndpoint = parts[6],
        )
    }

    /**
     * Downloads a local audio file shared via [BeamPacket.localEndpoint] over LAN TCP
     * into `cacheDir/beam/` and returns a playable local [Song].
     */
    suspend fun downloadLocalTrack(context: Context, packet: BeamPacket): Song? = withContext(Dispatchers.IO) {
        val parts = packet.localEndpoint.split('|')
        if (parts.size < 2) return@withContext null
        val hostPort = parts[0].split(':')
        if (hostPort.size != 2) return@withContext null
        val host = hostPort[0]
        val port = hostPort[1].toIntOrNull() ?: return@withContext null
        val token = parts[1]
        val safeName = parts.getOrNull(2)
            ?.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            ?.take(48)
            ?.ifBlank { "beam_track.audio" }
            ?: "beam_track.audio"

        UpChordBeamState.setDownloadProgress(0.02f)
        try {
            Socket(host, port).use { socket ->
                socket.soTimeout = 15_000
                val out = socket.getOutputStream()
                out.write("$HANDSHAKE_PREFIX$token\n".toByteArray(Charsets.UTF_8))
                out.flush()

                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                val fileSize = input.readLong()
                if (fileSize <= 0L || fileSize > 250L * 1024L * 1024L) return@withContext null

                val dir = File(context.cacheDir, "beam").apply { mkdirs() }
                val dest = File(dir, "${System.currentTimeMillis()}_$safeName")
                FileOutputStream(dest).use { fos ->
                    val buf = ByteArray(16 * 1024)
                    var remaining = fileSize
                    var totalRead = 0L
                    while (remaining > 0L) {
                        val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (read <= 0) break
                        fos.write(buf, 0, read)
                        remaining -= read
                        totalRead += read
                        UpChordBeamState.setDownloadProgress((totalRead.toFloat() / fileSize.toFloat()).coerceIn(0.02f, 1f))
                    }
                }
                UpChordBeamState.setDownloadProgress(1f)
                Song(
                    videoId = "beam_${dest.name}",
                    title = packet.title.ifBlank { safeName },
                    artist = packet.artist,
                    thumbnailUrl = null,
                    localUri = Uri.fromFile(dest).toString(),
                )
            }
        } catch (err: Exception) {
            Log.w(TAG, "Local beam download failed: ${err.message}")
            null
        } finally {
            UpChordBeamState.setDownloadProgress(null)
        }
    }

    private fun startLocalFileServer(context: Context, localUriStr: String, title: String): String {
        val ip = findLocalIpv4() ?: return ""
        val token = generateToken()
        val ext = localUriStr.substringAfterLast('.', "").take(5).lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{2,5}")) } ?: "mp3"
        val fileName = "${title.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(24).ifBlank { "track" }}.$ext"

        return try {
            val srv = ServerSocket(0)
            srv.soTimeout = SEND_TIMEOUT_MS.toInt()
            serverSocket = srv
            val port = srv.localPort
            scope.launch {
                try {
                    srv.accept().use { client ->
                        client.soTimeout = 15_000
                        val reader = client.getInputStream().bufferedReader(Charsets.UTF_8)
                        val line = reader.readLine() ?: return@use
                        if (line != "$HANDSHAKE_PREFIX$token") return@use

                        val uri = Uri.parse(localUriStr)
                        val bytesStream = if (uri.scheme == "file") {
                            val f = File(uri.path ?: return@use)
                            if (!f.exists()) return@use
                            f.length() to f.inputStream()
                        } else {
                            val afd = context.contentResolver.openAssetFileDescriptor(uri, "r") ?: return@use
                            val len = afd.length.takeIf { it > 0L } ?: run {
                                afd.close()
                                return@use
                            }
                            len to afd.createInputStream()
                        }
                        val (len, stream) = bytesStream
                        stream.use { src ->
                            val dos = DataOutputStream(client.getOutputStream())
                            dos.writeLong(len)
                            src.copyTo(dos, 16 * 1024)
                            dos.flush()
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    runCatching { srv.close() }
                }
            }
            "$ip:$port|$token|$fileName"
        } catch (err: Exception) {
            Log.w(TAG, "Local beam server unavailable: ${err.message}")
            ""
        }
    }

    private fun findLocalIpv4(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        while (interfaces.hasMoreElements()) {
            val nif = interfaces.nextElement()
            if (!nif.isUp || nif.isLoopback) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    return@runCatching addr.hostAddress
                }
            }
        }
        null
    }.getOrNull()

    private fun generateToken(): String {
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    internal fun pulseHaptic(context: Context) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(48L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(48L)
            }
        }
    }
}
