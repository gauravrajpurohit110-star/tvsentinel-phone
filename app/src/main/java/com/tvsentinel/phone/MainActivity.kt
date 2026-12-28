package com.tvsentinel.phone

import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val io = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var prefs: PhonePrefs
    private lateinit var api: TvApiClient

    private lateinit var connDot: View
    private lateinit var connLabel: TextView
    private lateinit var tvSubtitle: TextView

    // First-run QR pairing overlay
    private lateinit var welcomeOverlay: View
    private lateinit var welcomeStatusBadge: TextView
    private lateinit var welcomeStatusText: TextView
    private lateinit var btnWelcomeScanQr: Button

    // Tabs
    private lateinit var tabMonitor: View
    private lateinit var tabPopup: View
    private lateinit var tabRemote: View
    private lateinit var tabApps: View
    private lateinit var tabScreen: View

    // Monitor widgets
    private lateinit var screenStateBadge: TextView
    private lateinit var activeAppTitle: TextView
    private lateinit var activeAppPkg: TextView
    private lateinit var drmPill: TextView
    private lateinit var mediaTitle: TextView
    private lateinit var mediaSubtitle: TextView
    private lateinit var mediaStateBadge: TextView
    private lateinit var ramBar: ProgressBar
    private lateinit var ramLabel: TextView
    private lateinit var storageBar: ProgressBar
    private lateinit var storageLabel: TextView
    private lateinit var uptimeLabel: TextView
    private lateinit var monitorVolLabel: TextView
    private lateinit var permSummary: TextView

    // Popup widgets
    private lateinit var popupTitleInput: EditText
    private lateinit var popupMsgInput: EditText
    private lateinit var modeStickyBtn: Button
    private lateinit var modeBannerBtn: Button
    private lateinit var switchChime: MaterialSwitch
    private lateinit var switchTts: MaterialSwitch
    private lateinit var receiptCard: View
    private lateinit var receiptBadge: TextView
    private lateinit var receiptDetail: TextView
    private lateinit var btnDismissPopup: Button
    private var selectedMode = "sticky"

    // Remote widgets
    private lateinit var volumeSeek: SeekBar
    private lateinit var volumePctText: TextView
    private lateinit var remoteNotice: TextView
    private var userDraggingVolume = false

    // Apps widgets
    private lateinit var appSearchInput: EditText
    private lateinit var appsContainer: LinearLayout
    private val allApps = ArrayList<JSONObject>()

    // Screen widgets
    private lateinit var previewImage: ImageView
    private lateinit var previewStatus: TextView
    private lateinit var switchAutoPreview: MaterialSwitch
    private var screenTabVisible = false
    private var previewRunnable: Runnable? = null
    private var reconnectRunnable: Runnable? = null
    private var reconnectDelayMs = 3000L
    private var isForeground = false
    private var wsOnline = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = PhonePrefs(this)
        api = TvApiClient(
            prefs = prefs,
            onWsMessage = { type, data ->
                mainHandler.post {
                    when (type) {
                        "status" -> renderStatus(data)
                        "popup" -> renderPopupReceipt(data)
                    }
                }
            },
            onWsState = { online, text ->
                mainHandler.post {
                    wsOnline = online
                    renderConnection(online, text)
                    if (online) {
                        reconnectDelayMs = 3000L
                        cancelReconnect()
                    } else if (isForeground && prefs.paired && prefs.candidateBaseUrls().isNotEmpty() && !text.contains("Invalid", ignoreCase = true)) {
                        scheduleReconnect()
                    }
                }
            }
        )

        bindViews()
        handleDeepLink()
        wireNav()
        wirePopup()
        wireRemote()
        wireApps()
        wireScreen()

        findViewById<View>(R.id.headerConnCard).setOnClickListener { showConnectDialog() }
        findViewById<Button>(R.id.btnWelcomeScanQr).setOnClickListener { launchQrScanner() }
        findViewById<Button>(R.id.btnWelcomeManual).setOnClickListener { showConnectDialog() }
        findViewById<TextView>(R.id.welcomeLinkGithub).setOnClickListener { openExternalUrl("https://github.com/gauravrajpurohit110-star") }
        findViewById<TextView>(R.id.welcomeLinkLinkedin).setOnClickListener { openExternalUrl("https://www.linkedin.com/in/gaurav-rajpurohit-2795a53b7") }

        updateWelcomeVisibility()
        if (prefs.paired && prefs.candidateBaseUrls().isNotEmpty()) {
            connectAndSync()
        }
    }

    private fun updateWelcomeVisibility() {
        val isPaired = prefs.paired && prefs.candidateBaseUrls().isNotEmpty()
        welcomeOverlay.visibility = if (isPaired) View.GONE else View.VISIBLE
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink()
        if (prefs.tvHost.isNotBlank()) connectAndSync()
    }

    override fun onStart() {
        super.onStart()
        isForeground = true
        if (prefs.paired && prefs.candidateBaseUrls().isNotEmpty() && !wsOnline && !api.isActive) {
            api.connectWebSocket()
        }
    }

    override fun onResume() {
        super.onResume()
        if (screenTabVisible && switchAutoPreview.isChecked) startPreviewLoop()
    }

    override fun onPause() {
        stopPreviewLoop()
        super.onPause()
    }

    override fun onStop() {
        isForeground = false
        cancelReconnect()
        super.onStop()
    }

    override fun onDestroy() {
        stopPreviewLoop()
        cancelReconnect()
        api.disconnectWebSocket()
        io.shutdownNow()
        super.onDestroy()
    }

    private fun scheduleReconnect() {
        cancelReconnect()
        val delay = reconnectDelayMs
        reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(15_000L)
        val r = Runnable {
            if (isForeground && prefs.paired && !wsOnline && prefs.candidateBaseUrls().isNotEmpty()) {
                api.connectWebSocket()
            }
        }
        reconnectRunnable = r
        mainHandler.postDelayed(r, delay)
    }

    private fun cancelReconnect() {
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
    }

    private fun openExternalUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, url, Toast.LENGTH_LONG).show()
        }
    }

    private fun handleDeepLink() {
        val uri = intent?.data ?: return
        if (uri.scheme == "tvsentinel") {
            pairFromUri(uri)
        }
    }

    private fun launchQrScanner() {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        val scanner = GmsBarcodeScanning.getClient(this, options)
        scanner.startScan()
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue?.trim().orEmpty()
                if (raw.isEmpty()) {
                    Toast.makeText(this, "Empty QR code", Toast.LENGTH_SHORT).show()
                } else {
                    handleScannedQr(raw)
                }
            }
            .addOnFailureListener { err ->
                Toast.makeText(
                    this,
                    "Scanner unavailable (${err.message}). Use Manual IP & PIN instead.",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    private fun handleScannedQr(raw: String) {
        val uri = try { Uri.parse(raw) } catch (_: Exception) { null }
        when {
            uri != null && uri.scheme == "tvsentinel" -> pairFromUri(uri)
            uri != null && (uri.scheme == "https" || uri.scheme == "http") &&
                (uri.host?.contains("tailscale.com", ignoreCase = true) == true) -> {
                welcomeStatusBadge.text = "STEP 1 APPROVED? SCAN STEP 2"
                welcomeStatusBadge.setBackgroundResource(R.drawable.bg_badge_warn)
                welcomeStatusBadge.setTextColor(Color.parseColor("#FBBF24"))
                welcomeStatusText.text = "Approve this TV in your browser, then come back and scan the TV's new Pair QR code."
                btnWelcomeScanQr.text = "Scan Pair QR (Step 2)"
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: Exception) {
                    Toast.makeText(this, "Open in browser: $raw", Toast.LENGTH_LONG).show()
                }
            }
            else -> {
                Toast.makeText(this, "Not a TvSentinel or Tailscale QR code", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun pairFromUri(uri: Uri) {
        // Support both tvsentinel://pair?ip=...&dns=...&token=...&pin=...&name=...
        // and legacy tvsentinel://100.x.y.z:8765?pin=...
        val isPairQuery = uri.host.equals("pair", ignoreCase = true)
        val ip = if (isPairQuery) uri.getQueryParameter("ip").orEmpty() else uri.host.orEmpty()
        val dns = uri.getQueryParameter("dns").orEmpty()
        val port = uri.getQueryParameter("port")?.toIntOrNull()
            ?: if (!isPairQuery && uri.port > 0) uri.port else 8765
        val token = uri.getQueryParameter("token").orEmpty()
        val pin = uri.getQueryParameter("pin").orEmpty()
        val tvName = uri.getQueryParameter("name").orEmpty().ifBlank { "Android TV" }

        if (ip.isBlank() && dns.isBlank()) {
            Toast.makeText(this, "QR code missing TV Tailscale address", Toast.LENGTH_SHORT).show()
            return
        }

        prefs.savePairing(
            ip = ip,
            dnsName = dns,
            port = port,
            token = token,
            pinCode = pin,
            name = tvName
        )

        welcomeStatusBadge.text = "CONNECTING VIA TAILSCALE…"
        welcomeStatusBadge.setBackgroundResource(R.drawable.bg_badge_warn)
        welcomeStatusBadge.setTextColor(Color.parseColor("#38BDF8"))
        welcomeStatusText.text = "Confirming permanent pairing with $tvName (${ip.ifBlank { dns }})…"

        val phoneName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android Phone" }
        io.execute {
            val res = api.postJson("/api/pair/confirm", JSONObject().put("phoneName", phoneName))
            mainHandler.post {
                res.onSuccess { obj ->
                    val confirmedIp = obj.optString("tailscaleIp").ifBlank { ip }
                    val confirmedDns = obj.optString("dnsName").ifBlank { dns }
                    val confirmedName = obj.optString("tvName").ifBlank { tvName }
                    val confirmedToken = obj.optString("pairToken").ifBlank { token }
                    prefs.savePairing(
                        ip = confirmedIp,
                        dnsName = confirmedDns,
                        port = obj.optInt("port", port),
                        token = confirmedToken,
                        pinCode = pin,
                        name = confirmedName
                    )
                    updateWelcomeVisibility()
                    connectAndSync()
                    Toast.makeText(this, "✓ Permanently paired with $confirmedName!", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    // Keep saved settings so user can retry once Tailscale route finishes coming up
                    updateWelcomeVisibility()
                    connectAndSync()
                    Toast.makeText(
                        this,
                        "Saved TV! Waiting for Tailscale route (${err.message})",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun bindViews() {
        connDot = findViewById(R.id.connDot)
        connLabel = findViewById(R.id.connLabel)
        tvSubtitle = findViewById(R.id.tvSubtitle)

        welcomeOverlay = findViewById(R.id.welcomeOverlay)
        welcomeStatusBadge = findViewById(R.id.welcomeStatusBadge)
        welcomeStatusText = findViewById(R.id.welcomeStatusText)
        btnWelcomeScanQr = findViewById(R.id.btnWelcomeScanQr)

        tabMonitor = findViewById(R.id.tabMonitor)
        tabPopup = findViewById(R.id.tabPopup)
        tabRemote = findViewById(R.id.tabRemote)
        tabApps = findViewById(R.id.tabApps)
        tabScreen = findViewById(R.id.tabScreen)

        screenStateBadge = findViewById(R.id.screenStateBadge)
        activeAppTitle = findViewById(R.id.activeAppTitle)
        activeAppPkg = findViewById(R.id.activeAppPkg)
        drmPill = findViewById(R.id.drmPill)
        mediaTitle = findViewById(R.id.mediaTitle)
        mediaSubtitle = findViewById(R.id.mediaSubtitle)
        mediaStateBadge = findViewById(R.id.mediaStateBadge)
        ramBar = findViewById(R.id.ramBar)
        ramLabel = findViewById(R.id.ramLabel)
        storageBar = findViewById(R.id.storageBar)
        storageLabel = findViewById(R.id.storageLabel)
        uptimeLabel = findViewById(R.id.uptimeLabel)
        monitorVolLabel = findViewById(R.id.monitorVolLabel)
        permSummary = findViewById(R.id.permSummary)

        popupTitleInput = findViewById(R.id.popupTitleInput)
        popupMsgInput = findViewById(R.id.popupMsgInput)
        modeStickyBtn = findViewById(R.id.modeStickyBtn)
        modeBannerBtn = findViewById(R.id.modeBannerBtn)
        switchChime = findViewById(R.id.switchChime)
        switchTts = findViewById(R.id.switchTts)
        receiptCard = findViewById(R.id.receiptCard)
        receiptBadge = findViewById(R.id.receiptBadge)
        receiptDetail = findViewById(R.id.receiptDetail)
        btnDismissPopup = findViewById(R.id.btnDismissPopup)

        volumeSeek = findViewById(R.id.volumeSeek)
        volumePctText = findViewById(R.id.volumePctText)
        remoteNotice = findViewById(R.id.remoteNotice)

        appSearchInput = findViewById(R.id.appSearchInput)
        appsContainer = findViewById(R.id.appsContainer)

        previewImage = findViewById(R.id.previewImage)
        previewStatus = findViewById(R.id.previewStatus)
        switchAutoPreview = findViewById(R.id.switchAutoPreview)
    }

    private fun wireNav() {
        val nav = findViewById<BottomNavigationView>(R.id.bottomNav)
        nav.setOnItemSelectedListener { item ->
            tabMonitor.visibility = if (item.itemId == R.id.nav_monitor) View.VISIBLE else View.GONE
            tabPopup.visibility = if (item.itemId == R.id.nav_popup) View.VISIBLE else View.GONE
            tabRemote.visibility = if (item.itemId == R.id.nav_remote) View.VISIBLE else View.GONE
            tabApps.visibility = if (item.itemId == R.id.nav_apps) View.VISIBLE else View.GONE
            tabScreen.visibility = if (item.itemId == R.id.nav_screen) View.VISIBLE else View.GONE

            screenTabVisible = item.itemId == R.id.nav_screen
            if (item.itemId == R.id.nav_apps && allApps.isEmpty()) loadApps()
            if (screenTabVisible && switchAutoPreview.isChecked) startPreviewLoop() else stopPreviewLoop()
            true
        }
    }

    private fun wirePopup() {
        val updateModeUi = {
            val isSticky = selectedMode == "sticky"
            modeStickyBtn.setBackgroundResource(if (isSticky) R.drawable.bg_seg_active else R.drawable.bg_seg_inactive)
            modeStickyBtn.setTextColor(Color.parseColor(if (isSticky) "#06101B" else "#CBD5E1"))
            modeBannerBtn.setBackgroundResource(if (!isSticky) R.drawable.bg_seg_active else R.drawable.bg_seg_inactive)
            modeBannerBtn.setTextColor(Color.parseColor(if (!isSticky) "#06101B" else "#CBD5E1"))
        }
        modeStickyBtn.setOnClickListener { selectedMode = "sticky"; updateModeUi() }
        modeBannerBtn.setOnClickListener { selectedMode = "banner"; updateModeUi() }
        updateModeUi()

        val presets = mapOf(
            R.id.chipDinner to "Dinner is ready!",
            R.id.chipCome to "Please come out for a minute",
            R.id.chipSleep to "Time to turn off the TV",
            R.id.chipPhone to "Check your phone"
        )
        presets.forEach { (id, text) ->
            findViewById<Chip>(id).setOnClickListener { popupMsgInput.setText(text) }
        }

        findViewById<Button>(R.id.btnSendPopup).setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val msg = popupMsgInput.text.toString().trim()
            if (msg.isEmpty()) {
                Toast.makeText(this, "Type a message first", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val payload = JSONObject().apply {
                put("title", popupTitleInput.text.toString().trim())
                put("message", msg)
                put("mode", selectedMode)
                put("durationSec", 10)
                put("chime", switchChime.isChecked)
                put("tts", switchTts.isChecked)
            }
            io.execute {
                val res = api.postJson("/api/popup", payload)
                mainHandler.post {
                    res.onSuccess { obj ->
                        obj.optJSONObject("popup")?.let { renderPopupReceipt(it) }
                        Toast.makeText(this, "Sent to TV", Toast.LENGTH_SHORT).show()
                    }.onFailure { err ->
                        Toast.makeText(this, "Failed: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        btnDismissPopup.setOnClickListener {
            io.execute {
                val res = api.postJson("/api/popup/dismiss")
                mainHandler.post {
                    res.onSuccess { obj ->
                        obj.optJSONObject("popup")?.let { renderPopupReceipt(it) }
                    }
                }
            }
        }
    }

    private fun wireRemote() {
        val keyButtons = mapOf(
            R.id.btnUp to "DPAD_UP",
            R.id.btnDown to "DPAD_DOWN",
            R.id.btnLeft to "DPAD_LEFT",
            R.id.btnRight to "DPAD_RIGHT",
            R.id.btnOk to "OK",
            R.id.btnBack to "BACK",
            R.id.btnHome to "HOME",
            R.id.btnMenu to "RECENTS",
            R.id.btnPower to "POWER",
            R.id.btnMute to "MUTE",
            R.id.btnVolDown to "VOL_DOWN",
            R.id.btnVolUp to "VOL_UP",
            R.id.btnPrev to "PREV",
            R.id.btnPlayPause to "PLAY_PAUSE",
            R.id.btnNext to "NEXT",
            R.id.btnQuickPlayPause to "PLAY_PAUSE"
        )
        keyButtons.forEach { (id, key) ->
            findViewById<View>(id).setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                sendKey(key)
            }
        }

        volumeSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                volumePctText.text = "$progress%"
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {
                userDraggingVolume = true
            }

            override fun onStopTrackingTouch(sb: SeekBar?) {
                userDraggingVolume = false
                val target = sb?.progress ?: return
                io.execute { api.postJson("/api/volume", JSONObject().put("level", target)) }
            }
        })
    }

    private fun wireApps() {
        findViewById<Button>(R.id.btnReloadApps).setOnClickListener { loadApps() }
        appSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderAppsList(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun wireScreen() {
        findViewById<Button>(R.id.btnRefreshPreview).setOnClickListener { fetchPreviewFrame() }
        switchAutoPreview.setOnCheckedChangeListener { _, checked ->
            if (checked && screenTabVisible) startPreviewLoop() else stopPreviewLoop()
        }
    }

    private fun connectAndSync() {
        tvSubtitle.text = prefs.baseHttpUrl().ifBlank { "Tap to connect TV" }
        api.connectWebSocket()
        io.execute {
            val res = api.getJson("/api/status")
            mainHandler.post {
                res.onSuccess { renderStatus(it) }
                    .onFailure { renderConnection(false, it.message ?: "Offline") }
            }
        }
    }

    private fun renderConnection(online: Boolean, text: String) {
        connLabel.text = text.uppercase()
        connLabel.setTextColor(Color.parseColor(if (online) "#34D399" else "#FBBF24"))
        connDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(if (online) "#34D399" else "#FBBF24"))
        }
    }

    private fun renderStatus(data: JSONObject) {
        val sys = data.optJSONObject("system") ?: JSONObject()
        val fg = data.optJSONObject("foregroundApp") ?: JSONObject()
        val media = data.optJSONObject("media") ?: JSONObject()
        val ts = data.optJSONObject("tailscale") ?: JSONObject()
        val perms = data.optJSONObject("permissions") ?: JSONObject()
        data.optJSONObject("popup")?.let { renderPopupReceipt(it) }

        val dns = ts.optString("dnsName").ifBlank { sys.optString("model", prefs.tvName.ifBlank { "Android TV" }) }
        val hostDisplay = prefs.tvHost.ifBlank { prefs.tvDnsName }
        tvSubtitle.text = "$dns • $hostDisplay"

        val screenOn = sys.optBoolean("screenOn", true)
        screenStateBadge.text = if (screenOn) "SCREEN ON" else "STANDBY"
        screenStateBadge.setTextColor(Color.parseColor(if (screenOn) "#34D399" else "#94A3B8"))
        screenStateBadge.setBackgroundResource(if (screenOn) R.drawable.bg_badge_ok else R.drawable.bg_badge_muted)

        activeAppTitle.text = fg.optString("label", "Unknown").ifBlank { "Home / Idle" }
        activeAppPkg.text = fg.optString("package", "").ifBlank {
            if (fg.optBoolean("hasUsageAccess")) "No recent app" else "Enable Usage Access on TV"
        }
        drmPill.visibility = if (fg.optBoolean("drmLikely")) View.VISIBLE else View.GONE

        if (media.optBoolean("active")) {
            mediaTitle.text = media.optString("title", "").ifBlank { "Active playback" }
            val parts = listOf(media.optString("appLabel"), media.optString("artist")).filter { it.isNotBlank() }
            mediaSubtitle.text = parts.joinToString(" • ").ifBlank { "Media session" }
            mediaStateBadge.text = media.optString("state", "idle").uppercase()
        } else {
            mediaTitle.text = if (media.optBoolean("hasAccess")) "Nothing playing" else "Enable Media Access"
            mediaSubtitle.text = if (media.optBoolean("hasAccess")) "No active media session" else "Toggle Notification Access in TvSentinel TV"
            mediaStateBadge.text = "IDLE"
        }

        val ramUsed = sys.optLong("ramUsedMb")
        val ramTotal = sys.optLong("ramTotalMb").coerceAtLeast(1)
        ramBar.progress = ((ramUsed * 100) / ramTotal).toInt().coerceIn(0, 100)
        ramLabel.text = "$ramUsed / $ramTotal MB"

        val stTotal = sys.optDouble("storageTotalGb", 1.0).coerceAtLeast(0.1)
        val stFree = sys.optDouble("storageFreeGb", 0.0)
        val stUsed = (stTotal - stFree).coerceAtLeast(0.0)
        storageBar.progress = ((stUsed / stTotal) * 100.0).toInt().coerceIn(0, 100)
        storageLabel.text = "${"%.1f".format(stFree)} GB free of ${"%.1f".format(stTotal)} GB"

        val upSec = sys.optLong("uptimeSec")
        val hrs = upSec / 3600
        val mins = (upSec % 3600) / 60
        uptimeLabel.text = "${hrs}h ${mins}m"

        val vol = sys.optInt("volumePercent")
        val muted = sys.optBoolean("muted")
        monitorVolLabel.text = if (muted) "$vol% (Muted)" else "$vol%"
        if (!userDraggingVolume) {
            volumeSeek.progress = vol
            volumePctText.text = "$vol%"
        }

        val enabledList = listOfNotNull(
            if (perms.optBoolean("overlay")) "Overlay" else null,
            if (perms.optBoolean("usageAccess")) "Usage" else null,
            if (perms.optBoolean("notificationAccess")) "Media" else null,
            if (perms.optBoolean("accessibility")) "Remote" else null,
            if (perms.optBoolean("screenPreview")) "Preview" else null
        )
        permSummary.text = if (enabledList.isEmpty()) "No optional permissions enabled yet" else "Active: ${enabledList.joinToString(" • ")}"

        remoteNotice.visibility = if (perms.optBoolean("accessibility")) View.GONE else View.VISIBLE
    }

    private fun renderPopupReceipt(p: JSONObject) {
        val id = p.optString("id")
        if (id.isBlank()) {
            receiptCard.visibility = View.GONE
            return
        }
        receiptCard.visibility = View.VISIBLE
        val active = p.optBoolean("active")
        val msg = p.optString("message")
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

        if (active) {
            receiptBadge.text = "SHOWING ON TV"
            receiptBadge.setBackgroundResource(R.drawable.bg_badge_warn)
            receiptBadge.setTextColor(Color.parseColor("#FBBF24"))
            val sentAt = p.optLong("sentAtMs")
            receiptDetail.text = "\"$msg\"\nWaiting for OK press on remote (sent ${fmt.format(Date(sentAt))})"
            btnDismissPopup.visibility = View.VISIBLE
        } else {
            val by = p.optString("dismissedBy").uppercase().ifBlank { "DISMISSED" }
            val at = p.optLong("dismissedAtMs")
            receiptBadge.text = "✓ $by"
            receiptBadge.setBackgroundResource(R.drawable.bg_badge_ok)
            receiptBadge.setTextColor(Color.parseColor("#34D399"))
            val whenText = if (at > 0) fmt.format(Date(at)) else ""
            receiptDetail.text = "\"$msg\"\nDismissed via $by ${if (whenText.isNotBlank()) "at $whenText" else ""}"
            btnDismissPopup.visibility = View.GONE
        }
    }

    private fun sendKey(key: String) {
        io.execute {
            val res = api.postJson("/api/key", JSONObject().put("key", key))
            res.onFailure { err ->
                mainHandler.post {
                    Toast.makeText(this, err.message ?: "Command failed", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun loadApps() {
        io.execute {
            val res = api.getJson("/api/apps")
            mainHandler.post {
                res.onSuccess { obj ->
                    allApps.clear()
                    val arr = obj.optJSONArray("apps")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.let { allApps.add(it) }
                        }
                    }
                    renderAppsList(appSearchInput.text.toString())
                }.onFailure { err ->
                    Toast.makeText(this, "Apps error: ${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderAppsList(filter: String) {
        appsContainer.removeAllViews()
        val q = filter.trim().lowercase()
        val items = if (q.isEmpty()) allApps else allApps.filter {
            it.optString("label").lowercase().contains(q) || it.optString("package").lowercase().contains(q)
        }
        val inflater = LayoutInflater.from(this)
        for (app in items) {
            val row = inflater.inflate(R.layout.item_app_row, appsContainer, false)
            val label = app.optString("label")
            val pkg = app.optString("package")
            row.findViewById<TextView>(R.id.appLabel).text = label
            row.findViewById<TextView>(R.id.appPkg).text = pkg
            row.findViewById<TextView>(R.id.appInitial).text = label.take(1).uppercase()
            row.setOnClickListener {
                io.execute {
                    val res = api.postJson("/api/launch", JSONObject().put("package", pkg))
                    mainHandler.post {
                        res.onSuccess {
                            Toast.makeText(this, "Opening $label on TV", Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast.makeText(this, err.message ?: "Launch failed", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            appsContainer.addView(row)
        }
    }

    private fun startPreviewLoop() {
        stopPreviewLoop()
        val r = object : Runnable {
            override fun run() {
                if (!screenTabVisible || !switchAutoPreview.isChecked) return
                fetchPreviewFrame()
                mainHandler.postDelayed(this, 1400L)
            }
        }
        previewRunnable = r
        mainHandler.post(r)
    }

    private fun stopPreviewLoop() {
        previewRunnable?.let { mainHandler.removeCallbacks(it) }
        previewRunnable = null
    }

    private fun fetchPreviewFrame() {
        io.execute {
            val res = api.getBytes("/api/screen.jpg")
            mainHandler.post {
                res.onSuccess { bytes ->
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        previewImage.setImageBitmap(bmp)
                        previewStatus.text = "Live non-DRM frame (${bytes.size / 1024} KB)"
                    }
                }.onFailure { err ->
                    previewStatus.text = err.message ?: "Preview unavailable"
                }
            }
        }
    }

    private fun showConnectDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_connect, null)
        val ipInput = view.findViewById<EditText>(R.id.inputTvHost).apply { setText(prefs.tvHost.ifBlank { prefs.tvDnsName }) }
        val portInput = view.findViewById<EditText>(R.id.inputTvPort).apply { setText(prefs.tvPort.toString()) }
        val pinInput = view.findViewById<EditText>(R.id.inputTvPin).apply { setText(prefs.pin) }

        val builder = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("TV Connection")
            .setView(view)
            .setPositiveButton("Connect") { _, _ ->
                val enteredHost = ipInput.text.toString().trim()
                val enteredPort = portInput.text.toString().toIntOrNull() ?: 8765
                val enteredPin = pinInput.text.toString().trim()
                if (enteredHost.isBlank()) {
                    Toast.makeText(this, "Enter TV Tailscale IP or MagicDNS name", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                prefs.savePairing(
                    ip = enteredHost,
                    dnsName = prefs.tvDnsName,
                    port = enteredPort,
                    token = if (enteredPin == prefs.pin) prefs.pairToken else "",
                    pinCode = enteredPin,
                    name = prefs.tvName.ifBlank { enteredHost }
                )
                updateWelcomeVisibility()
                connectAndSync()
            }
            .setNeutralButton("Scan QR") { _, _ ->
                launchQrScanner()
            }

        if (prefs.paired) {
            builder.setNegativeButton("Unpair TV") { _, _ ->
                api.disconnectWebSocket()
                prefs.clearPairing()
                allApps.clear()
                appsContainer.removeAllViews()
                btnWelcomeScanQr.text = "Scan TV QR Code"
                welcomeStatusBadge.text = "READY TO SCAN"
                welcomeStatusText.text = "Works for both Tailscale sign-in (Step 1) and permanent TV pairing (Step 2)."
                updateWelcomeVisibility()
            }
        } else {
            builder.setNegativeButton("Cancel", null)
        }
        builder.show()
    }
}
