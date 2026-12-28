package com.tvsentinel.phone.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import com.tvsentinel.phone.R
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Ephemeral HTTP/1.1 Range-request server for zero-disk gallery streaming to TV.
 * Reads directly from the gallery ContentResolver URI in 512 KB chunks (never copies the file).
 * Automatically exits via stopSelf() when Stop is tapped or when idle timeout expires.
 */
class MediaCastServerService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val acceptExec = Executors.newSingleThreadExecutor()
    private val clientExec = Executors.newFixedThreadPool(4)
    private var serverSocket: ServerSocket? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var watchdogRunnable: Runnable? = null

    private var mediaUri: Uri? = null
    private var mediaMime: String = "video/mp4"
    private var mediaSize: Long = -1L
    private var mediaTitle: String = "Shared Media"
    private var urlToken: String = ""

    private val lastRequestMs = AtomicLong(0L)
    private val bytesSent = AtomicLong(0L)

    @Volatile
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val uriStr = intent?.getStringExtra(EXTRA_URI).orEmpty()
        val mime = intent?.getStringExtra(EXTRA_MIME).orEmpty().ifBlank { "video/mp4" }
        if (uriStr.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        val notif = buildNotification(intent?.getStringExtra(EXTRA_TITLE) ?: "Casting to TV")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            startForeground(NOTIF_ID, notif)
        }

        startServer(Uri.parse(uriStr), mime, intent?.getStringExtra(EXTRA_TITLE).orEmpty())
        return START_NOT_STICKY
    }

    private fun startServer(uri: Uri, mime: String, rawTitle: String) {
        stopServerInternal()
        mediaUri = uri
        mediaMime = mime
        val (resolvedName, resolvedSize) = queryMeta(uri)
        mediaTitle = rawTitle.ifBlank { resolvedName.ifBlank { "Shared Media" } }
        mediaSize = resolvedSize
        urlToken = randomToken()
        bytesSent.set(0L)
        lastRequestMs.set(System.currentTimeMillis())

        val tailscaleIp = findTailscaleIpv4() ?: findAnyLanIpv4()
        if (tailscaleIp == null) {
            onStatusChanged?.invoke(false, "", "", "Tailscale/Wi-Fi IP not found on phone")
            stopSelf()
            return
        }

        val ss = try {
            ServerSocket(0, 8)
        } catch (e: Exception) {
            onStatusChanged?.invoke(false, "", "", e.message ?: "Cannot open stream port")
            stopSelf()
            return
        }
        serverSocket = ss
        running = true

        // Short wake lock (max 4h safety cap) so phone screen lock doesn't freeze a long movie
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TvSentinelPhone:CastServer").apply {
                setReferenceCounted(false)
                acquire(4L * 60L * 60L * 1000L)
            }
        } catch (_: Exception) {}

        val streamUrl = "http://$tailscaleIp:${ss.localPort}/stream/$urlToken"
        activeStreamUrl = streamUrl
        activeTitle = mediaTitle
        activeMime = mediaMime
        activeBytesSent = 0L

        acceptExec.execute {
            while (running) {
                val client = try { ss.accept() } catch (_: Exception) { null } ?: break
                try {
                    clientExec.execute { handleRangeClient(client) }
                } catch (_: Exception) {
                    try { client.close() } catch (_: Exception) {}
                }
            }
        }

        // Auto-stop idle server once TV finishes streaming or disconnects (no zombie service!)
        val idleLimitMs = if (mediaMime.startsWith("image/")) 30_000L else 120_000L
        val wd = object : Runnable {
            override fun run() {
                if (!running) return
                activeBytesSent = bytesSent.get()
                if (System.currentTimeMillis() - lastRequestMs.get() > idleLimitMs) {
                    stopSelf()
                } else {
                    mainHandler.postDelayed(this, 10_000L)
                }
            }
        }
        watchdogRunnable = wd
        mainHandler.postDelayed(wd, 10_000L)

        onStatusChanged?.invoke(true, streamUrl, mediaTitle, "")
        onReadyCallback?.invoke(streamUrl, mediaMime, mediaTitle)
    }

    private fun handleRangeClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 30_000
            val input = BufferedInputStream(s.getInputStream())
            val output = BufferedOutputStream(s.getOutputStream())

            val reqLine = readLineAscii(input) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1]

            var rangeHeader = ""
            while (true) {
                val line = readLineAscii(input) ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(':').trim()
                }
            }

            if (path != "/stream/$urlToken") {
                val body = "Forbidden".toByteArray()
                output.write("HTTP/1.1 403 Forbidden\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                output.write(body)
                output.flush()
                return
            }

            val uri = mediaUri ?: return
            lastRequestMs.set(System.currentTimeMillis())

            val total = mediaSize
            if (method == "HEAD") {
                val lenHdr = if (total > 0) "Content-Length: $total\r\n" else ""
                output.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: $mediaMime\r\nAccept-Ranges: bytes\r\n$lenHdr" +
                        "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                )
                output.flush()
                return
            }

            var start = 0L
            var end = if (total > 0) total - 1 else -1L
            var isPartial = false

            if (rangeHeader.startsWith("bytes=") && total > 0) {
                val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
                val dash = spec.indexOf('-')
                if (dash >= 0) {
                    val sStr = spec.substring(0, dash).trim()
                    val eStr = spec.substring(dash + 1).trim()
                    start = sStr.toLongOrNull() ?: 0L
                    val reqEnd = eStr.toLongOrNull()
                    // Cap single chunk response at 4 MB so neither phone nor TV spikes RAM
                    end = when {
                        reqEnd != null && reqEnd < total -> reqEnd
                        else -> minOf(start + 4L * 1024L * 1024L - 1L, total - 1L)
                    }
                    isPartial = true
                }
            }

            if (total > 0 && (start < 0 || start >= total || end < start)) {
                output.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nConnection: close\r\n\r\n".toByteArray())
                output.flush()
                return
            }

            val header = if (isPartial && total > 0) {
                val contentLen = end - start + 1
                "HTTP/1.1 206 Partial Content\r\n" +
                    "Content-Type: $mediaMime\r\n" +
                    "Accept-Ranges: bytes\r\n" +
                    "Content-Range: bytes $start-$end/$total\r\n" +
                    "Content-Length: $contentLen\r\n" +
                    "Connection: close\r\n\r\n"
            } else {
                val lenHdr = if (total > 0) "Content-Length: $total\r\n" else ""
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: $mediaMime\r\n" +
                    "Accept-Ranges: bytes\r\n" +
                    lenHdr +
                    "Connection: close\r\n\r\n"
            }

            contentResolver.openInputStream(uri)?.use { stream ->
                output.write(header.toByteArray(Charsets.US_ASCII))
                if (start > 0) skipFully(stream, start)

                // Stream strictly in 512 KB chunks (zero disk copy, zero large buffer!)
                val buf = ByteArray(64 * 1024)
                var remaining = if (isPartial && total > 0) (end - start + 1) else Long.MAX_VALUE
                while (running && remaining > 0) {
                    val toRead = minOf(remaining, buf.size.toLong()).toInt()
                    val n = stream.read(buf, 0, toRead)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    remaining -= n
                    bytesSent.addAndGet(n.toLong())
                    lastRequestMs.set(System.currentTimeMillis())
                }
                output.flush()
            }
        }
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var left = bytesToSkip
        val tmp = ByteArray(16 * 1024)
        while (left > 0) {
            val skipped = stream.skip(left)
            if (skipped > 0) {
                left -= skipped
            } else {
                val n = stream.read(tmp, 0, minOf(left, tmp.size.toLong()).toInt())
                if (n <= 0) break
                left -= n
            }
        }
    }

    private fun queryMeta(uri: Uri): Pair<String, Long> {
        var name = ""
        var size = -1L
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Exception) {}
        return name to size
    }

    private fun findTailscaleIpv4(): String? = findIpv4 { ip -> ip.startsWith("100.") }
    private fun findAnyLanIpv4(): String? = findIpv4 { ip -> !ip.startsWith("127.") }

    private fun findIpv4(predicate: (String) -> Boolean): String? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in ifaces) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (predicate(ip)) return ip
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun stopServerInternal() {
        running = false
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        wakeLock?.let { wl ->
            try { if (wl.isHeld) wl.release() } catch (_: Exception) {}
        }
        wakeLock = null
        activeStreamUrl = ""
        activeTitle = ""
        activeMime = ""
        activeBytesSent = 0L
    }

    override fun onDestroy() {
        stopServerInternal()
        acceptExec.shutdownNow()
        clientExec.shutdownNow()
        onStatusChanged?.invoke(false, "", "", "")
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "TV Media Stream", NotificationManager.IMPORTANCE_LOW).apply {
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun buildNotification(title: String): Notification {
        val stopIntent = Intent(this, MediaCastServerService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Streaming to TV")
            .setContentText(title)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPi)
            .build()
    }

    private fun randomToken(): String {
        val b = ByteArray(18)
        SecureRandom().nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    private fun readLineAscii(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (out.size() < 4096) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString("US-ASCII")
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString("US-ASCII")
    }

    companion object {
        const val ACTION_STOP = "com.tvsentinel.phone.STOP_CAST_SERVER"
        const val EXTRA_URI = "media_uri"
        const val EXTRA_MIME = "media_mime"
        const val EXTRA_TITLE = "media_title"
        private const val CHANNEL_ID = "tvsentinel_cast"
        private const val NOTIF_ID = 3001

        @Volatile var activeStreamUrl: String = ""
        @Volatile var activeTitle: String = ""
        @Volatile var activeMime: String = ""
        @Volatile var activeBytesSent: Long = 0L

        @Volatile var onReadyCallback: ((url: String, mime: String, title: String) -> Unit)? = null
        @Volatile var onStatusChanged: ((active: Boolean, url: String, title: String, error: String) -> Unit)? = null
    }
}
