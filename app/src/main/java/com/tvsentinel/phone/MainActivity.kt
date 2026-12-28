package com.tvsentinel.phone

import android.Manifest
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.tvsentinel.phone.cast.MediaCastServerService
import com.tvsentinel.phone.voice.VoiceRecorderHelper
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val io = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var prefs: PhonePrefs
    private lateinit var api: TvApiClient
    private lateinit var voiceRecorder: VoiceRecorderHelper

    private lateinit var connDot: View
    private lateinit var connLabel: TextView
    private lateinit var tvSubtitle: TextView

    // Welcome overlay
    private lateinit var welcomeOverlay: View
    private lateinit var welcomeStatusBadge: TextView
    private lateinit var welcomeStatusText: TextView
    private lateinit var btnWelcomeScanQr: Button

    // Tabs
    private lateinit var tabHome: View
    private lateinit var tabNotify: View
    private lateinit var tabRemote: View
    private lateinit var tabMedia: View
    private lateinit var tabScreen: View

    // Home widgets
    private lateinit var screenStateBadge: TextView
    private lateinit var activeAppTitle: TextView
    private lateinit var mediaTitle: TextView
    private lateinit var mediaSubtitle: TextView
    private lateinit var btnOpenDetectedLink: Button
    private lateinit var drmPill: TextView
    private lateinit var timerStatusBadge: TextView
    private lateinit var timerDetailText: TextView
    private lateinit var timerActiveRow: View
    private lateinit var usageTotalText: TextView
    private lateinit var usageListContainer: LinearLayout
    private lateinit var ramBar: ProgressBar
    private lateinit var ramLabel: TextView
    private lateinit var storageBar: ProgressBar
    private lateinit var storageLabel: TextView
    private lateinit var sysMetaLine: TextView
    private var currentDetectedUrl = ""
    private var currentTimerTargetMs = 0L

    // Notify widgets
    private lateinit var subTabMessage: Button
    private lateinit var subTabQuestion: Button
    private lateinit var subTabVoice: Button
    private lateinit var panelMessage: View
    private lateinit var panelQuestion: View
    private lateinit var panelVoice: View
    private lateinit var popupTitleInput: EditText
    private lateinit var popupMsgInput: EditText
    private lateinit var modeStickyBtn: Button
    private lateinit var modeBannerBtn: Button
    private lateinit var switchChime: MaterialSwitch
    private lateinit var switchTts: MaterialSwitch
    private lateinit var questionInput: EditText
    private lateinit var opt1Input: EditText
    private lateinit var opt2Input: EditText
    private lateinit var opt3Input: EditText
    private lateinit var opt4Input: EditText
    private lateinit var voiceTimerText: TextView
    private lateinit var voiceStateText: TextView
    private lateinit var btnRecordVoice: Button
    private lateinit var btnCancelVoice: Button
    private lateinit var receiptCard: View
    private lateinit var receiptBadge: TextView
    private lateinit var receiptDetail: TextView
    private lateinit var btnDismissPopup: Button
    private var selectedMode = "sticky"
    private var voiceStartMs = 0L
    private var voiceTickRunnable: Runnable? = null

    // Remote + apps widgets
    private lateinit var volumeSeek: SeekBar
    private lateinit var volumePctText: TextView
    private lateinit var appSearchInput: EditText
    private lateinit var appsContainer: LinearLayout
    private val allApps = ArrayList<JSONObject>()
    private var userDraggingVolume = false

    // Media widgets
    private lateinit var urlInput: EditText
    private lateinit var activeCastCard: View
    private lateinit var castTitleText: TextView
    private lateinit var castStatsText: TextView

    // Screen widgets
    private lateinit var previewImage: ImageView
    private lateinit var previewStatus: TextView
    private lateinit var switchAutoPreview: MaterialSwitch
    private var currentPreviewBmp: Bitmap? = null
    private var screenTabVisible = false
    private var previewRunnable: Runnable? = null

    // WS lifecycle
    private var reconnectRunnable: Runnable? = null
    private var reconnectDelayMs = 3000L
    private var isForeground = false
    private var wsOnline = false

    private val pickPhotoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) startMediaStream(uri, contentResolver.getType(uri) ?: "image/jpeg", "Shared Photo")
    }
    private val pickVideoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) startMediaStream(uri, contentResolver.getType(uri) ?: "video/mp4", "Shared Video")
    }
    private val micPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) toggleVoiceRecording() else Toast.makeText(this, "Mic permission required", Toast.LENGTH_SHORT).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = PhonePrefs(this)
        voiceRecorder = VoiceRecorderHelper(this)
        api = TvApiClient(
            prefs = prefs,
            onWsMessage = { type, data ->
                mainHandler.post {
                    if (isDestroyed) return@post
                    when (type) {
                        "status" -> renderStatus(data)
                        "popup" -> renderPopupReceipt(data)
                        "voice" -> renderVoiceStatus(data)
                        "timer" -> renderTimer(data)
                        "cast" -> renderCastStatus(data)
                    }
                }
            },
            onWsState = { online, text ->
                mainHandler.post {
                    if (isDestroyed) return@post
                    wsOnline = online
                    renderConnection(online, text)
                    if (online) {
                        reconnectDelayMs = 3000L
                        cancelReconnect()
                    } else if (isForeground && prefs.paired && prefs.candidateBaseUrls().isNotEmpty() &&
                        !text.contains("Invalid", ignoreCase = true)
                    ) {
                        scheduleReconnect()
                    }
                }
            }
        )

        MediaCastServerService.onReadyCallback = { streamUrl, mime, title ->
            io.execute {
                val res = api.postJson("/api/cast/stream", JSONObject().apply {
                    put("url", streamUrl)
                    put("mimeType", mime)
                    put("title", title)
                })
                mainHandler.post {
                    res.onSuccess {
                        activeCastCard.visibility = View.VISIBLE
                        castTitleText.text = title
                        castStatsText.text = "Streaming via RAM chunks over Tailscale"
                    }.onFailure { err ->
                        stopCastEverything()
                        Toast.makeText(this, "Cast error: ${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        MediaCastServerService.onStatusChanged = { active, _, title, err ->
            mainHandler.post {
                if (isDestroyed) return@post
                if (active) {
                    activeCastCard.visibility = View.VISIBLE
                    castTitleText.text = title
                } else {
                    activeCastCard.visibility = View.GONE
                    if (err.isNotBlank()) Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                }
            }
        }

        bindViews()
        wireNav()
        wireHome()
        wireNotify()
        wireRemote()
        wireMedia()
        wireScreen()
        handleIncomingIntent(intent)

        findViewById<View>(R.id.headerConnCard).setOnClickListener { showConnectDialog() }
        findViewById<Button>(R.id.btnWelcomeScanQr).setOnClickListener { launchQrScanner() }
        findViewById<Button>(R.id.btnWelcomeManual).setOnClickListener { showConnectDialog() }
        findViewById<TextView>(R.id.welcomeLinkGithub).setOnClickListener { openExternalUrl("https://github.com/gauravrajpurohit110-star") }
        findViewById<TextView>(R.id.welcomeLinkLinkedin).setOnClickListener { openExternalUrl("https://www.linkedin.com/in/gaurav-rajpurohit-2795a53b7") }

        updateWelcomeVisibility()
        if (prefs.paired && prefs.candidateBaseUrls().isNotEmpty()) {
            connectAndSync()
            loadUsageReport()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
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
        if (voiceRecorder.isRecording) cancelVoiceRecording()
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
        stopVoiceTicker()
        voiceRecorder.cancel()
        MediaCastServerService.onReadyCallback = null
        MediaCastServerService.onStatusChanged = null
        previewImage.setImageDrawable(null)
        currentPreviewBmp?.let { if (!it.isRecycled) it.recycle() }
        currentPreviewBmp = null
        api.disconnectWebSocket()
        io.shutdownNow()
        super.onDestroy()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        intent ?: return
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data?.scheme == "tvsentinel") {
            pairFromUri(data)
            return
        }
        if (intent.action == Intent.ACTION_SEND) {
            if (!prefs.paired) {
                Toast.makeText(this, "Pair your TV first before sharing", Toast.LENGTH_LONG).show()
                return
            }
            val type = intent.type.orEmpty()
            when {
                type.startsWith("text/") -> {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                    val urlMatch = Regex("https?://\\S+").find(sharedText)?.value
                    if (urlMatch != null) {
                        sendUrlToTv(urlMatch)
                    } else if (sharedText.isNotBlank()) {
                        popupMsgInput.setText(sharedText)
                        findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.nav_notify
                    }
                }
                type.startsWith("image/") || type.startsWith("video/") -> {
                    val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (uri != null) {
                        findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.nav_media
                        startMediaStream(uri, type, if (type.startsWith("image/")) "Shared Photo" else "Shared Video")
                    }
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

        tabHome = findViewById(R.id.tabHome)
        tabNotify = findViewById(R.id.tabNotify)
        tabRemote = findViewById(R.id.tabRemote)
        tabMedia = findViewById(R.id.tabMedia)
        tabScreen = findViewById(R.id.tabScreen)

        screenStateBadge = findViewById(R.id.screenStateBadge)
        activeAppTitle = findViewById(R.id.activeAppTitle)
        mediaTitle = findViewById(R.id.mediaTitle)
        mediaSubtitle = findViewById(R.id.mediaSubtitle)
        btnOpenDetectedLink = findViewById(R.id.btnOpenDetectedLink)
        drmPill = findViewById(R.id.drmPill)
        timerStatusBadge = findViewById(R.id.timerStatusBadge)
        timerDetailText = findViewById(R.id.timerDetailText)
        timerActiveRow = findViewById(R.id.timerActiveRow)
        usageTotalText = findViewById(R.id.usageTotalText)
        usageListContainer = findViewById(R.id.usageListContainer)
        ramBar = findViewById(R.id.ramBar)
        ramLabel = findViewById(R.id.ramLabel)
        storageBar = findViewById(R.id.storageBar)
        storageLabel = findViewById(R.id.storageLabel)
        sysMetaLine = findViewById(R.id.sysMetaLine)

        subTabMessage = findViewById(R.id.subTabMessage)
        subTabQuestion = findViewById(R.id.subTabQuestion)
        subTabVoice = findViewById(R.id.subTabVoice)
        panelMessage = findViewById(R.id.panelMessage)
        panelQuestion = findViewById(R.id.panelQuestion)
        panelVoice = findViewById(R.id.panelVoice)
        popupTitleInput = findViewById(R.id.popupTitleInput)
        popupMsgInput = findViewById(R.id.popupMsgInput)
        modeStickyBtn = findViewById(R.id.modeStickyBtn)
        modeBannerBtn = findViewById(R.id.modeBannerBtn)
        switchChime = findViewById(R.id.switchChime)
        switchTts = findViewById(R.id.switchTts)
        questionInput = findViewById(R.id.questionInput)
        opt1Input = findViewById(R.id.opt1Input)
        opt2Input = findViewById(R.id.opt2Input)
        opt3Input = findViewById(R.id.opt3Input)
        opt4Input = findViewById(R.id.opt4Input)
        voiceTimerText = findViewById(R.id.voiceTimerText)
        voiceStateText = findViewById(R.id.voiceStateText)
        btnRecordVoice = findViewById(R.id.btnRecordVoice)
        btnCancelVoice = findViewById(R.id.btnCancelVoice)
        receiptCard = findViewById(R.id.receiptCard)
        receiptBadge = findViewById(R.id.receiptBadge)
        receiptDetail = findViewById(R.id.receiptDetail)
        btnDismissPopup = findViewById(R.id.btnDismissPopup)

        volumeSeek = findViewById(R.id.volumeSeek)
        volumePctText = findViewById(R.id.volumePctText)
        appSearchInput = findViewById(R.id.appSearchInput)
        appsContainer = findViewById(R.id.appsContainer)

        urlInput = findViewById(R.id.urlInput)
        activeCastCard = findViewById(R.id.activeCastCard)
        castTitleText = findViewById(R.id.castTitleText)
        castStatsText = findViewById(R.id.castStatsText)

        previewImage = findViewById(R.id.previewImage)
        previewStatus = findViewById(R.id.previewStatus)
        switchAutoPreview = findViewById(R.id.switchAutoPreview)
    }

    private fun wireNav() {
        findViewById<BottomNavigationView>(R.id.bottomNav).setOnItemSelectedListener { item ->
            tabHome.visibility = if (item.itemId == R.id.nav_home) View.VISIBLE else View.GONE
            tabNotify.visibility = if (item.itemId == R.id.nav_notify) View.VISIBLE else View.GONE
            tabRemote.visibility = if (item.itemId == R.id.nav_remote) View.VISIBLE else View.GONE
            tabMedia.visibility = if (item.itemId == R.id.nav_media) View.VISIBLE else View.GONE
            tabScreen.visibility = if (item.itemId == R.id.nav_screen) View.VISIBLE else View.GONE

            screenTabVisible = item.itemId == R.id.nav_screen
            if (item.itemId == R.id.nav_home) loadUsageReport()
            if (item.itemId == R.id.nav_remote && allApps.isEmpty()) loadApps()
            if (screenTabVisible && switchAutoPreview.isChecked) startPreviewLoop() else stopPreviewLoop()
            true
        }
    }

    private fun wireHome() {
        btnOpenDetectedLink.setOnClickListener {
            if (currentDetectedUrl.isNotBlank()) openExternalUrl(currentDetectedUrl)
        }
        findViewById<Button>(R.id.btnRefreshUsage).setOnClickListener { loadUsageReport() }
        findViewById<Button>(R.id.btnTimer15).setOnClickListener { setTimerMinutes(15) }
        findViewById<Button>(R.id.btnTimer30).setOnClickListener { setTimerMinutes(30) }
        findViewById<Button>(R.id.btnTimer60).setOnClickListener { setTimerMinutes(60) }
        findViewById<Button>(R.id.btnTimerClock).setOnClickListener { pickBedtimeClock() }
        findViewById<Button>(R.id.btnTimerPlus15).setOnClickListener {
            val base = maxOf(currentTimerTargetMs, System.currentTimeMillis())
            setTimerEpoch(base + 15L * 60_000L)
        }
        findViewById<Button>(R.id.btnTimerCancel).setOnClickListener {
            io.execute {
                val res = api.postJson("/api/timer/cancel")
                mainHandler.post { res.onSuccess { renderTimer(it.optJSONObject("timer") ?: JSONObject()) } }
            }
        }
    }

    private fun wireNotify() {
        val selectSub = { active: String ->
            panelMessage.visibility = if (active == "msg") View.VISIBLE else View.GONE
            panelQuestion.visibility = if (active == "q") View.VISIBLE else View.GONE
            panelVoice.visibility = if (active == "voice") View.VISIBLE else View.GONE
            listOf("msg" to subTabMessage, "q" to subTabQuestion, "voice" to subTabVoice).forEach { (k, b) ->
                val sel = k == active
                b.setBackgroundResource(if (sel) R.drawable.bg_seg_active else R.drawable.bg_seg_inactive)
                b.setTextColor(Color.parseColor(if (sel) "#06101B" else "#CBD5E1"))
            }
        }
        subTabMessage.setOnClickListener { selectSub("msg") }
        subTabQuestion.setOnClickListener { selectSub("q") }
        subTabVoice.setOnClickListener { selectSub("voice") }

        val updateModeUi = {
            val isSticky = selectedMode == "sticky"
            modeStickyBtn.setBackgroundResource(if (isSticky) R.drawable.bg_seg_active else R.drawable.bg_seg_inactive)
            modeStickyBtn.setTextColor(Color.parseColor(if (isSticky) "#06101B" else "#CBD5E1"))
            modeBannerBtn.setBackgroundResource(if (!isSticky) R.drawable.bg_seg_active else R.drawable.bg_seg_inactive)
            modeBannerBtn.setTextColor(Color.parseColor(if (!isSticky) "#06101B" else "#CBD5E1"))
        }
        modeStickyBtn.setOnClickListener { selectedMode = "sticky"; updateModeUi() }
        modeBannerBtn.setOnClickListener { selectedMode = "banner"; updateModeUi() }

        mapOf(
            R.id.chipDinner to "Dinner is ready!",
            R.id.chipCome to "Please come out for a minute",
            R.id.chipSleep to "Time to turn off the TV"
        ).forEach { (id, text) -> findViewById<Chip>(id).setOnClickListener { popupMsgInput.setText(text) } }

        findViewById<Button>(R.id.btnSendPopup).setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val msg = popupMsgInput.text.toString().trim()
            if (msg.isEmpty()) return@setOnClickListener toast("Type a message first")
            io.execute {
                val res = api.postJson("/api/popup", JSONObject().apply {
                    put("title", popupTitleInput.text.toString().trim())
                    put("message", msg)
                    put("mode", selectedMode)
                    put("durationSec", 10)
                    put("chime", switchChime.isChecked)
                    put("tts", switchTts.isChecked)
                })
                mainHandler.post {
                    res.onSuccess { obj -> obj.optJSONObject("popup")?.let { renderPopupReceipt(it) }; toast("Sent to TV") }
                        .onFailure { toast("Failed: ${it.message}") }
                }
            }
        }

        findViewById<Button>(R.id.btnSendQuestion).setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val q = questionInput.text.toString().trim()
            val opts = listOf(opt1Input, opt2Input, opt3Input, opt4Input)
                .map { it.text.toString().trim() }.filter { it.isNotBlank() }
            if (q.isEmpty() || opts.size < 2) return@setOnClickListener toast("Enter a question and at least 2 options")
            io.execute {
                val res = api.postJson("/api/question", JSONObject().apply {
                    put("question", q)
                    put("options", JSONArray(opts))
                    put("chime", switchChime.isChecked)
                    put("tts", switchTts.isChecked)
                })
                mainHandler.post {
                    res.onSuccess { obj -> obj.optJSONObject("popup")?.let { renderPopupReceipt(it) }; toast("Question sent!") }
                        .onFailure { toast("Failed: ${it.message}") }
                }
            }
        }

        btnRecordVoice.setOnClickListener {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                toggleVoiceRecording()
            }
        }
        btnCancelVoice.setOnClickListener { cancelVoiceRecording() }

        btnDismissPopup.setOnClickListener {
            io.execute {
                val res = api.postJson("/api/popup/dismiss")
                mainHandler.post { res.onSuccess { obj -> obj.optJSONObject("popup")?.let { renderPopupReceipt(it) } } }
            }
        }
    }

    private fun toggleVoiceRecording() {
        if (!voiceRecorder.isRecording) {
            voiceRecorder.start().onSuccess {
                voiceStartMs = System.currentTimeMillis()
                btnRecordVoice.text = "Stop & Send to TV"
                btnCancelVoice.visibility = View.VISIBLE
                voiceStateText.text = "Recording… (auto-sends at 60s)"
                startVoiceTicker()
            }.onFailure { toast("Mic error: ${it.message}") }
        } else {
            stopVoiceTicker()
            btnRecordVoice.text = "Sending…"
            btnRecordVoice.isEnabled = false
            btnCancelVoice.visibility = View.GONE
            voiceRecorder.stopAndReadBytes().onSuccess { bytes ->
                val sender = "${Build.MODEL}".ifBlank { "Phone" }
                io.execute {
                    val res = api.postBytes(
                        "/api/voice",
                        bytes,
                        "audio/mp4",
                        mapOf("X-Voice-Sender" to sender, "X-Voice-Id" to UUID.randomUUID().toString())
                    )
                    bytes.fill(0)
                    mainHandler.post {
                        btnRecordVoice.isEnabled = true
                        btnRecordVoice.text = "Start Recording"
                        voiceTimerText.text = "00:00"
                        res.onSuccess { obj ->
                            voiceStateText.text = "Playing on TV…"
                            obj.optJSONObject("voice")?.let { renderVoiceStatus(it) }
                        }.onFailure {
                            voiceStateText.text = "Send failed: ${it.message}"
                        }
                    }
                }
            }.onFailure {
                btnRecordVoice.isEnabled = true
                btnRecordVoice.text = "Start Recording"
                voiceStateText.text = "Too short or failed"
            }
        }
    }

    private fun cancelVoiceRecording() {
        stopVoiceTicker()
        voiceRecorder.cancel()
        btnRecordVoice.text = "Start Recording"
        btnRecordVoice.isEnabled = true
        btnCancelVoice.visibility = View.GONE
        voiceTimerText.text = "00:00"
        voiceStateText.text = "Recording cancelled"
    }

    private fun startVoiceTicker() {
        stopVoiceTicker()
        val r = object : Runnable {
            override fun run() {
                if (!voiceRecorder.isRecording) return
                val sec = ((System.currentTimeMillis() - voiceStartMs) / 1000L).toInt()
                voiceTimerText.text = "%02d:%02d".format(sec / 60, sec % 60)
                if (sec >= 60) toggleVoiceRecording() else mainHandler.postDelayed(this, 500L)
            }
        }
        voiceTickRunnable = r
        mainHandler.post(r)
    }

    private fun stopVoiceTicker() {
        voiceTickRunnable?.let { mainHandler.removeCallbacks(it) }
        voiceTickRunnable = null
    }

    private fun wireRemote() {
        mapOf(
            R.id.btnUp to "DPAD_UP", R.id.btnDown to "DPAD_DOWN", R.id.btnLeft to "DPAD_LEFT",
            R.id.btnRight to "DPAD_RIGHT", R.id.btnOk to "OK", R.id.btnBack to "BACK",
            R.id.btnHome to "HOME", R.id.btnMenu to "RECENTS", R.id.btnPower to "POWER",
            R.id.btnMute to "MUTE", R.id.btnVolDown to "VOL_DOWN", R.id.btnVolUp to "VOL_UP",
            R.id.btnPrev to "PREV", R.id.btnPlayPause to "PLAY_PAUSE", R.id.btnNext to "NEXT",
            R.id.btnQuickPlayPause to "PLAY_PAUSE"
        ).forEach { (id, key) ->
            findViewById<View>(id).setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                io.execute {
                    val res = api.postJson("/api/key", JSONObject().put("key", key))
                    res.onFailure { mainHandler.post { toast(it.message ?: "Command failed") } }
                }
            }
        }
        volumeSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) { volumePctText.text = "$p%" }
            override fun onStartTrackingTouch(sb: SeekBar?) { userDraggingVolume = true }
            override fun onStopTrackingTouch(sb: SeekBar?) {
                userDraggingVolume = false
                sb?.progress?.let { t -> io.execute { api.postJson("/api/volume", JSONObject().put("level", t)) } }
            }
        })
        findViewById<Button>(R.id.btnReloadApps).setOnClickListener { loadApps() }
        appSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) { renderAppsList(s?.toString().orEmpty()) }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun wireMedia() {
        findViewById<Button>(R.id.btnPlayUrl).setOnClickListener {
            val url = urlInput.text.toString().trim()
            if (url.isBlank()) return@setOnClickListener toast("Paste a YouTube or web link")
            sendUrlToTv(url)
        }
        findViewById<Button>(R.id.btnPickPhoto).setOnClickListener { pickPhotoLauncher.launch("image/*") }
        findViewById<Button>(R.id.btnPickVideo).setOnClickListener { pickVideoLauncher.launch("video/*") }
        findViewById<Button>(R.id.btnStopCast).setOnClickListener { stopCastEverything() }
    }

    private fun wireScreen() {
        findViewById<Button>(R.id.btnRefreshPreview).setOnClickListener { fetchPreviewFrame() }
        switchAutoPreview.setOnCheckedChangeListener { _, checked ->
            if (checked && screenTabVisible) startPreviewLoop() else stopPreviewLoop()
        }
    }

    private fun startMediaStream(uri: Uri, mime: String, title: String) {
        val intent = Intent(this, MediaCastServerService::class.java).apply {
            putExtra(MediaCastServerService.EXTRA_URI, uri.toString())
            putExtra(MediaCastServerService.EXTRA_MIME, mime)
            putExtra(MediaCastServerService.EXTRA_TITLE, title)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    private fun stopCastEverything() {
        stopService(Intent(this, MediaCastServerService::class.java))
        activeCastCard.visibility = View.GONE
        io.execute { api.postJson("/api/cast/stop") }
    }

    private fun sendUrlToTv(url: String) {
        io.execute {
            val res = api.postJson("/api/open-url", JSONObject().put("url", url))
            mainHandler.post {
                res.onSuccess { toast("Playing link on TV!") }
                    .onFailure { toast("Failed: ${it.message}") }
            }
        }
    }

    private fun setTimerMinutes(minutes: Int) {
        io.execute {
            val res = api.postJson("/api/timer", JSONObject().put("minutes", minutes).put("sleepAction", true))
            mainHandler.post { res.onSuccess { renderTimer(it.optJSONObject("timer") ?: JSONObject()); toast("Bedtime timer set ($minutes min)") } }
        }
    }

    private fun setTimerEpoch(epochMs: Long) {
        io.execute {
            val res = api.postJson("/api/timer", JSONObject().put("targetAtMs", epochMs).put("sleepAction", true))
            mainHandler.post { res.onSuccess { renderTimer(it.optJSONObject("timer") ?: JSONObject()) } }
        }
    }

    private fun pickBedtimeClock() {
        val cal = Calendar.getInstance()
        TimePickerDialog(this, { _, hour, minute ->
            val target = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_MONTH, 1)
            }
            setTimerEpoch(target.timeInMillis)
        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
    }

    private fun loadUsageReport() {
        if (!prefs.paired) return
        io.execute {
            val res = api.getJson("/api/usage/today")
            mainHandler.post {
                res.onSuccess { obj ->
                    val total = obj.optLong("totalMinutes")
                    usageTotalText.text = formatMinutes(total)
                    usageListContainer.removeAllViews()
                    val apps = obj.optJSONArray("apps") ?: JSONArray()
                    if (apps.length() == 0) {
                        usageListContainer.addView(TextView(this).apply {
                            text = if (obj.optBoolean("hasUsageAccess")) "No watch time recorded today yet." else "Enable Usage Access on TV."
                            setTextColor(Color.parseColor("#64748B"))
                            textSize = 12f
                            setPadding(0, 12, 0, 0)
                        })
                    } else {
                        val inf = LayoutInflater.from(this)
                        for (i in 0 until apps.length()) {
                            val a = apps.optJSONObject(i) ?: continue
                            val row = inf.inflate(R.layout.item_usage_row, usageListContainer, false)
                            row.findViewById<TextView>(R.id.usageAppName).text = a.optString("label")
                            row.findViewById<TextView>(R.id.usageAppTime).text = formatMinutes(a.optLong("minutes"))
                            row.findViewById<ProgressBar>(R.id.usageAppBar).progress = a.optInt("percent")
                            usageListContainer.addView(row)
                        }
                    }
                }
            }
        }
    }

    private fun formatMinutes(m: Long): String = if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"

    private fun renderStatus(data: JSONObject) {
        val sys = data.optJSONObject("system") ?: JSONObject()
        val fg = data.optJSONObject("foregroundApp") ?: JSONObject()
        val media = data.optJSONObject("media") ?: JSONObject()
        val ts = data.optJSONObject("tailscale") ?: JSONObject()
        data.optJSONObject("popup")?.let { renderPopupReceipt(it) }
        data.optJSONObject("timer")?.let { renderTimer(it) }
        data.optJSONObject("cast")?.let { renderCastStatus(it) }

        val dns = ts.optString("dnsName").ifBlank { sys.optString("model", prefs.tvName.ifBlank { "Android TV" }) }
        tvSubtitle.text = "$dns • ${prefs.tvHost.ifBlank { prefs.tvDnsName }}"

        val screenOn = sys.optBoolean("screenOn", true)
        screenStateBadge.text = if (screenOn) "SCREEN ON" else "STANDBY"
        screenStateBadge.setTextColor(Color.parseColor(if (screenOn) "#34D399" else "#94A3B8"))
        screenStateBadge.setBackgroundResource(if (screenOn) R.drawable.bg_badge_ok else R.drawable.bg_badge_muted)

        activeAppTitle.text = fg.optString("label", "Unknown").ifBlank { "Home / Idle" }
        drmPill.visibility = if (fg.optBoolean("drmLikely")) View.VISIBLE else View.GONE

        val mTitle = media.optString("title")
        mediaTitle.text = if (mTitle.isNotBlank()) mTitle else if (media.optBoolean("active")) "Active playback" else "No title detected"
        val subParts = listOf(media.optString("artist"), media.optString("state").uppercase().takeIf { it != "NONE" && it != "IDLE" }.orEmpty()).filter { it.isNotBlank() }
        mediaSubtitle.text = subParts.joinToString(" • ").ifBlank { media.optString("source").replace('_', ' ') }

        currentDetectedUrl = media.optString("url")
        if (currentDetectedUrl.isNotBlank()) {
            btnOpenDetectedLink.visibility = View.VISIBLE
            btnOpenDetectedLink.text = if (media.optBoolean("urlIsExact")) "Open Video Link" else "Search on YouTube"
        } else {
            btnOpenDetectedLink.visibility = View.GONE
        }

        val ramUsed = sys.optLong("ramUsedMb")
        val ramTotal = sys.optLong("ramTotalMb").coerceAtLeast(1)
        ramBar.progress = ((ramUsed * 100) / ramTotal).toInt().coerceIn(0, 100)
        ramLabel.text = "$ramUsed / $ramTotal MB"

        val stTotal = sys.optDouble("storageTotalGb", 1.0).coerceAtLeast(0.1)
        val stFree = sys.optDouble("storageFreeGb", 0.0)
        storageBar.progress = (((stTotal - stFree).coerceAtLeast(0.0) / stTotal) * 100.0).toInt().coerceIn(0, 100)
        storageLabel.text = "${"%.1f".format(stFree)} / ${"%.1f".format(stTotal)} GB free"

        val upSec = sys.optLong("uptimeSec")
        val vol = sys.optInt("volumePercent")
        val muted = sys.optBoolean("muted")
        sysMetaLine.text = "Uptime: ${upSec / 3600}h ${(upSec % 3600) / 60}m  •  Volume: ${if (muted) "$vol% (Muted)" else "$vol%"}"
        if (!userDraggingVolume) {
            volumeSeek.progress = vol
            volumePctText.text = "$vol%"
        }
    }

    private fun renderTimer(t: JSONObject) {
        val active = t.optBoolean("active")
        currentTimerTargetMs = t.optLong("targetAtMs")
        if (active) {
            val remMin = ((t.optLong("remainingSec") + 59) / 60).coerceAtLeast(1)
            val fmt = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(currentTimerTargetMs))
            timerStatusBadge.text = "${remMin}m LEFT"
            timerStatusBadge.setBackgroundResource(R.drawable.bg_badge_ok)
            timerStatusBadge.setTextColor(Color.parseColor("#34D399"))
            timerDetailText.text = "Auto-sleep scheduled for $fmt (5-min warning banner first)"
            timerActiveRow.visibility = View.VISIBLE
        } else {
            timerStatusBadge.text = "OFF"
            timerStatusBadge.setBackgroundResource(R.drawable.bg_badge_muted)
            timerStatusBadge.setTextColor(Color.parseColor("#94A3B8"))
            timerDetailText.text = if (t.optBoolean("triggered")) "✓ Bedtime timer finished — TV paused & put to sleep." else "5-min warning banner on TV, then pause & sleep."
            timerActiveRow.visibility = View.GONE
        }
    }

    private fun renderCastStatus(c: JSONObject) {
        val state = c.optString("state", "idle")
        if (state == "playing" || state == "loading") {
            activeCastCard.visibility = View.VISIBLE
            castTitleText.text = c.optString("title", "Streaming media")
            val mb = MediaCastServerService.activeBytesSent / (1024.0 * 1024.0)
            castStatsText.text = "${state.uppercase()} • ${"%.1f".format(mb)} MB streamed via RAM"
        } else if (state == "ended" || state == "idle") {
            // Stop phone Range server automatically when TV playback finishes!
            if (MediaCastServerService.activeStreamUrl.isNotBlank() && state == "ended") {
                stopService(Intent(this, MediaCastServerService::class.java))
            }
            if (MediaCastServerService.activeStreamUrl.isBlank()) activeCastCard.visibility = View.GONE
        }
    }

    private fun renderVoiceStatus(v: JSONObject) {
        val st = v.optString("state")
        if (st == "played") {
            voiceStateText.text = "✓ Played on TV & wiped from RAM"
            receiptCard.visibility = View.VISIBLE
            receiptBadge.text = "✓ PLAYED"
            receiptBadge.setBackgroundResource(R.drawable.bg_badge_ok)
            receiptBadge.setTextColor(Color.parseColor("#34D399"))
            receiptDetail.text = "Voice message played on TV and cleared from memory."
            btnDismissPopup.visibility = View.GONE
        } else if (st == "error") {
            voiceStateText.text = "TV error: ${v.optString("error")}"
        }
    }

    private fun renderPopupReceipt(p: JSONObject) {
        if (p.optString("id").isBlank()) {
            receiptCard.visibility = View.GONE
            return
        }
        receiptCard.visibility = View.VISIBLE
        val active = p.optBoolean("active")
        val msg = p.optString("message")
        val isQ = p.optString("type") == "question"
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        if (active) {
            receiptBadge.text = if (isQ) "WAITING FOR ANSWER" else "SHOWING ON TV"
            receiptBadge.setBackgroundResource(R.drawable.bg_badge_warn)
            receiptBadge.setTextColor(Color.parseColor("#FBBF24"))
            receiptDetail.text = "\"$msg\"\nSent at ${fmt.format(Date(p.optLong("sentAtMs")))}"
            btnDismissPopup.visibility = View.VISIBLE
        } else {
            val by = p.optString("dismissedBy").uppercase()
            val selected = p.optString("selectedText")
            val at = p.optLong("dismissedAtMs")
            val whenStr = if (at > 0) "at ${fmt.format(Date(at))}" else ""
            receiptBadge.text = if (selected.isNotBlank()) "✓ ANSWERED" else "✓ $by"
            receiptBadge.setBackgroundResource(R.drawable.bg_badge_ok)
            receiptBadge.setTextColor(Color.parseColor("#34D399"))
            receiptDetail.text = if (selected.isNotBlank()) {
                "\"$msg\"\nSelected: \"$selected\" $whenStr"
            } else {
                "\"$msg\"\nDismissed via $by $whenStr"
            }
            btnDismissPopup.visibility = View.GONE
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

    private fun updateWelcomeVisibility() {
        welcomeOverlay.visibility = if (prefs.paired && prefs.candidateBaseUrls().isNotEmpty()) View.GONE else View.VISIBLE
    }

    private fun launchQrScanner() {
        val opts = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        GmsBarcodeScanning.getClient(this, opts).startScan()
            .addOnSuccessListener { b ->
                val raw = b.rawValue?.trim().orEmpty()
                if (raw.isNotEmpty()) handleScannedQr(raw)
            }
            .addOnFailureListener { toast("Scanner unavailable: ${it.message}") }
    }

    private fun handleScannedQr(raw: String) {
        val uri = try { Uri.parse(raw) } catch (_: Exception) { null }
        when {
            uri != null && uri.scheme == "tvsentinel" -> pairFromUri(uri)
            uri != null && (uri.scheme == "https" || uri.scheme == "http") && uri.host?.contains("tailscale.com", true) == true -> {
                welcomeStatusBadge.text = "STEP 1 APPROVED? SCAN STEP 2"
                welcomeStatusBadge.setBackgroundResource(R.drawable.bg_badge_warn)
                welcomeStatusBadge.setTextColor(Color.parseColor("#FBBF24"))
                welcomeStatusText.text = "Approve this TV in browser, then return and scan the TV's Pair QR."
                btnWelcomeScanQr.text = "Scan Pair QR (Step 2)"
                openExternalUrl(raw)
            }
            else -> toast("Not a TvSentinel or Tailscale QR code")
        }
    }

    private fun pairFromUri(uri: Uri) {
        val isPair = uri.host.equals("pair", ignoreCase = true)
        val ip = if (isPair) uri.getQueryParameter("ip").orEmpty() else uri.host.orEmpty()
        val dns = uri.getQueryParameter("dns").orEmpty()
        val port = uri.getQueryParameter("port")?.toIntOrNull() ?: if (!isPair && uri.port > 0) uri.port else 8765
        val token = uri.getQueryParameter("token").orEmpty()
        val pin = uri.getQueryParameter("pin").orEmpty()
        val tvName = uri.getQueryParameter("name").orEmpty().ifBlank { "Android TV" }
        if (ip.isBlank() && dns.isBlank()) return toast("QR missing TV address")

        prefs.savePairing(ip, dns, port, token, pin, tvName)
        val phoneName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android Phone" }
        io.execute {
            val res = api.postJson("/api/pair/confirm", JSONObject().put("phoneName", phoneName))
            mainHandler.post {
                res.onSuccess { obj ->
                    prefs.savePairing(
                        obj.optString("tailscaleIp").ifBlank { ip },
                        obj.optString("dnsName").ifBlank { dns },
                        obj.optInt("port", port),
                        obj.optString("pairToken").ifBlank { token },
                        pin,
                        obj.optString("tvName").ifBlank { tvName }
                    )
                }
                updateWelcomeVisibility()
                connectAndSync()
                loadUsageReport()
                toast("Paired permanently with $tvName!")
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
                    if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { allApps.add(it) }
                    renderAppsList(appSearchInput.text.toString())
                }.onFailure { toast("Apps error: ${it.message}") }
            }
        }
    }

    private fun renderAppsList(filter: String) {
        appsContainer.removeAllViews()
        val q = filter.trim().lowercase()
        val items = if (q.isEmpty()) allApps else allApps.filter {
            it.optString("label").lowercase().contains(q) || it.optString("package").lowercase().contains(q)
        }
        val inf = LayoutInflater.from(this)
        for (app in items) {
            val row = inf.inflate(R.layout.item_app_row, appsContainer, false)
            val label = app.optString("label")
            val pkg = app.optString("package")
            row.findViewById<TextView>(R.id.appLabel).text = label
            row.findViewById<TextView>(R.id.appPkg).text = pkg
            row.findViewById<TextView>(R.id.appInitial).text = label.take(1).uppercase()
            row.setOnClickListener {
                io.execute {
                    val res = api.postJson("/api/launch", JSONObject().put("package", pkg))
                    mainHandler.post {
                        res.onSuccess { toast("Opening $label") }.onFailure { toast(it.message ?: "Failed") }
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
                mainHandler.postDelayed(this, 1350L)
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
                if (isDestroyed) return@post
                res.onSuccess { bytes ->
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        currentPreviewBmp?.let { if (!it.isRecycled) it.recycle() }
                        currentPreviewBmp = bmp
                        previewImage.setImageBitmap(bmp)
                        previewStatus.text = "Live non-DRM frame (${bytes.size / 1024} KB)"
                    }
                }.onFailure { previewStatus.text = it.message ?: "Preview unavailable" }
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
                val h = ipInput.text.toString().trim()
                val p = portInput.text.toString().toIntOrNull() ?: 8765
                val pin = pinInput.text.toString().trim()
                if (h.isBlank()) return@setPositiveButton
                prefs.savePairing(h, prefs.tvDnsName, p, if (pin == prefs.pin) prefs.pairToken else "", pin, prefs.tvName.ifBlank { h })
                updateWelcomeVisibility()
                connectAndSync()
                loadUsageReport()
            }
            .setNeutralButton("Scan QR") { _, _ -> launchQrScanner() }
        if (prefs.paired) {
            builder.setNegativeButton("Unpair TV") { _, _ ->
                stopCastEverything()
                api.disconnectWebSocket()
                prefs.clearPairing()
                allApps.clear()
                appsContainer.removeAllViews()
                updateWelcomeVisibility()
            }
        } else {
            builder.setNegativeButton("Cancel", null)
        }
        builder.show()
    }

    private fun openExternalUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { toast(url) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
