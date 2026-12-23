package com.testmicro.usb

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.EditText
import android.text.InputType
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

// ==================================================================== palette (thème sombre)

private fun c(hex: String) = Color.parseColor(hex)
private fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)

// Palette dérivée de la couleur de base #DECD75 (or doux), avec la répartition de la console :
// ~90 % de tons clairs, ~5 % de brun doré foncé, quelques touches de bleu et de turquoise.
private val BASE = c("#DECD75")          // couleur de base
private val BG = c("#F6F1DA")            // châssis (≈ nude) – ~70 %
private val CHASSIS_DARK = c("#ECE3BE")  // zones creuses (≈ nude foncé)
private val CARD_TOP = c("#FCFAF0")      // crème (≈ touches)
private val CARD_BOTTOM = c("#F8F3E0")
private val MUTED = c("#D9CDA0")         // éteint / inactif (≈ beige éteint)
private val CARD_STROKE = c("#E6DBB0")
private val INNER = CHASSIS_DARK
private val DIVIDER = c("#E3D7A8")
private val ACCENT = c("#7A6418")        // rôle « bordeaux OUT » – ~4 %
private val KNOB = c("#4A3C0D")          // rôle « molette »
private val BLUE_IN = c("#3F5F9E")       // rôle « bleu IN » – écoute du micro
private val TEAL = c("#2F9A85")          // actif / VU – ~1 %
private val TEXT = c("#2E2608")          // texte principal
private val TEXT_2 = c("#76683A")        // texte secondaire
private val RED = c("#D8402B")           // voyant rouge (rare)
private val GREEN = TEAL
private val SLATE = MUTED

/** Ton d'un état : couleur, fond du bandeau et symbole. */
internal enum class Tone(
    val main: Int,
    val light: Int,
    val bgStart: Int,
    val bgEnd: Int,
    val badge: StatusBadgeView.Symbol,
    val mark: String,
) {
    // main = couleur vive, light = texte lisible sur le fond teinté, bgStart/bgEnd = fond du bandeau
    OK(c("#2F9A85"), c("#1D6B5C"), c("#D9EFE7"), c("#EEF6EE"), StatusBadgeView.Symbol.CHECK, "✓"),
    WARN(c("#B8962A"), c("#5E4B0C"), c("#DECD75"), c("#F3EAC0"), StatusBadgeView.Symbol.BANG, "!"),
    BAD(c("#D8402B"), c("#9E2E1F"), c("#F6D8CE"), c("#FBEDE6"), StatusBadgeView.Symbol.CROSS, "✕"),
    IDLE(c("#A89A68"), c("#76683A"), c("#ECE3BE"), c("#FCFAF0"), StatusBadgeView.Symbol.DOTS, "…"),
}

/**
 * Test Micro USB : identifie le micro externe, force son utilisation, affiche le niveau en direct,
 * vérifie quelles applications l'utiliseront et enregistre un fichier WAV dans Musique/TestMicro.
 */
class MainActivity : Activity() {

    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    // ---------------------------------------------------------------- vues
    private lateinit var heroCard: LinearLayout
    private lateinit var heroBadge: StatusBadgeView
    private lateinit var heroTitle: TextView
    private lateinit var heroDetail: TextView

    private lateinit var arcMeter: ArcMeterView
    private lateinit var wave: WaveformView
    private lateinit var peakPill: TextView
    private lateinit var formatDot: View
    private lateinit var formatText: TextView

    private lateinit var externalPill: TextView
    private lateinit var micName: TextView
    private lateinit var micLine2: TextView
    private lateinit var micLine3: TextView
    private lateinit var selectedBar: TextView
    private lateinit var routedText: TextView

    private lateinit var identifyButton: TextView
    private lateinit var identifyBody: LinearLayout

    private lateinit var assistantButton: TextView
    private lateinit var assistantBody: LinearLayout

    private lateinit var updateCard: LinearLayout
    private var pendingRelease: AppRelease? = null
    private var waitingInstallPermission = false
    @Volatile private var updating = false

    private lateinit var aiQuestion: EditText
    private lateinit var aiPreview: TextView
    private var lastReport: Report? = null

    private lateinit var recordIcon: TextView
    private lateinit var recordLabel: TextView
    private lateinit var monitorIcon: TextView
    private lateinit var monitorLabel: TextView
    private lateinit var playButton: LinearLayout

    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var fileText: TextView

    // ---------------------------------------------------------------- état
    private var devices: List<AudioDeviceInfo> = emptyList()
    private var selectedDeviceId: Int? = null
    private var sourcePosition = 0
    private var routeMismatch = false
    private var routedName = ""

    private var audioRecord: AudioRecord? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile private var recordingToFile = false
    @Volatile private var identifying = false
    @Volatile private var diagnosing = false

    private var silentSince = 0L
    private var recordStartedAt = 0L
    private var lastSavedUri: Uri? = null
    private var player: MediaPlayer? = null

    private val sources = listOf(
        "Micro (standard)" to MediaRecorder.AudioSource.MIC,
        "Caméscope" to MediaRecorder.AudioSource.CAMCORDER,
        "Non traité (brut)" to MediaRecorder.AudioSource.UNPROCESSED,
        "Reconnaissance vocale" to MediaRecorder.AudioSource.VOICE_RECOGNITION,
        "Défaut" to MediaRecorder.AudioSource.DEFAULT,
    )

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshDevices()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshDevices()
        }
    }

    // ==================================================================== cycle de vie

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        window.statusBarColor = BG
        window.navigationBarColor = BG
        window.decorView.systemUiVisibility = // icônes sombres sur fond clair
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        buildUi()
        audioManager.registerAudioDeviceCallback(deviceCallback, handler)
        refreshDevices()
        checkForUpdate()
    }

    override fun onResume() {
        super.onResume()
        // Retour de l'écran « Installer des applis inconnues » : on reprend la mise à jour si c'est autorisé.
        val release = pendingRelease
        if (waitingInstallPermission && release != null && Updater.canInstall(this)) {
            waitingInstallPermission = false
            startUpdate(release)
        }
    }

    override fun onStart() {
        super.onStart()
        if (hasMicPermission()) {
            startMonitoring()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
    }

    override fun onStop() {
        stopMonitoring()
        player?.release()
        player = null
        super.onStop()
    }

    override fun onDestroy() {
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startMonitoring()
            } else {
                setHero(Tone.BAD, "Permission Micro refusée",
                    "Autorisez-la dans Paramètres → Applications → Test Micro USB → Autorisations.")
            }
        }
    }

    // ==================================================================== construction de l'écran

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(24))
        }

        root.addView(buildHeader(), matchWrap())
        updateCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        root.addView(updateCard, matchWrap().apply { topMargin = dp(12) })
        root.addView(buildHero(), matchWrap().apply { topMargin = dp(14) })
        root.addView(buildAssistantCard(), cardParams())
        root.addView(buildAiCard(), cardParams())
        root.addView(buildLevelCard(), cardParams())
        root.addView(buildMicCard(), cardParams())
        root.addView(buildIdentifyCard(), cardParams())
        root.addView(buildActionsCard(), cardParams())
        root.addView(buildStatusBar(), cardParams())

        setContentView(ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(root)
        })
        updateButtons()
        setStatus("Prêt")
    }

    private fun buildHeader() = FrameLayout(this).apply {
        addView(ImageView(context).apply {
            setImageResource(R.drawable.logo)
            contentDescription = "Logo Test Micro USB"
        }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START or Gravity.CENTER_VERTICAL))

        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(text("Test Micro USB", 24f, TEXT, bold = true))
            addView(text("Diagnostic de votre micro externe", 13.5f, TEXT_2))
            addView(text("Version ${Updater.currentVersionName(context)}", 11.5f, TEXT_2))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(48)
            marginEnd = dp(48)
        })

        addView(text("⚙", 24f, TEXT).apply {
            gravity = Gravity.CENTER
            contentDescription = "Source audio"
            background = ripple(null, oval(Color.WHITE))
            setOnClickListener { chooseSource() }
        }, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.END or Gravity.CENTER_VERTICAL))
    }

    private fun buildHero(): View {
        heroBadge = StatusBadgeView(this)
        heroTitle = text("", 20f, TEXT, bold = true)
        heroDetail = text("", 13.5f, TEXT).apply { setPadding(0, dp(3), 0, 0) }
        heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(12), dp(16), dp(12))
            addView(heroBadge, LinearLayout.LayoutParams(dp(76), dp(76)))
            addView(column(heroTitle, heroDetail).apply { setPadding(dp(12), 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        setHero(Tone.IDLE, "Prêt", "Branchez le micro puis parlez ou tapotez dessus.")
        return heroCard
    }

    private fun buildLevelCard(): View {
        peakPill = pill("Crête : —")
        arcMeter = ArcMeterView(this)
        wave = WaveformView(this)
        formatDot = dot(SLATE, 9)
        formatText = text("—", 12.5f, TEXT_2).apply { setPadding(dp(8), 0, 0, 0) }

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(wave, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)))
            addView(row(formatDot, formatText).apply { setPadding(0, dp(10), 0, 0) })
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(arcMeter, LinearLayout.LayoutParams(0, dp(120), 1f))
            addView(View(context).apply { setBackgroundColor(DIVIDER) },
                LinearLayout.LayoutParams(dp(1), dp(88)).apply { marginStart = dp(6); marginEnd = dp(12) })
            addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return card(cardHeader("ılı", ACCENT, "Niveau en direct", peakPill), body)
    }

    private fun buildMicCard(): View {
        externalPill = pill("")
        micName = text("", 17f, TEXT, bold = true)
        micLine2 = text("", 13f, TEXT_2).apply { setPadding(0, dp(3), 0, 0) }
        micLine3 = text("", 13f, TEXT_2)

        val micIcon = text("🎙", 30f, TEXT).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = dpf(40f)
                colors = intArrayOf(CARD_TOP, BASE)
                setStroke(dp(1), CARD_STROKE)
            }
        }
        val micRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            background = ripple(null, rounded(Color.WHITE, 14f))
            addView(micIcon, LinearLayout.LayoutParams(dp(68), dp(68)))
            addView(column(micName, micLine2, micLine3).apply { setPadding(dp(14), 0, dp(6), 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(text("›", 32f, TEXT_2))
            setOnClickListener { chooseDevice() }
        }

        selectedBar = text("", 14f, TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { chooseDevice() }
        }
        routedText = text("", 12f, TEXT_2).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(micRow, matchWrap())
            addView(selectedBar, matchWrap().apply { topMargin = dp(10) })
            addView(routedText, matchWrap())
        }
        return card(cardHeader("🎙", TEXT, "Micro à utiliser", externalPill), body)
    }

    private fun buildIdentifyCard(): View {
        identifyButton = pill("▶  Analyser").apply {
            setTextColor(CARD_TOP)
            textSize = 14f
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = ripple(rounded(ACCENT, 20f), null)
            setOnClickListener { startIdentification() }
        }
        identifyBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text("Identifie le micro branché et vérifie s'il sera utilisé par les autres applications " +
                "(appareil photo, WhatsApp, TikTok…).", 13f, TEXT_2))
        }
        return card(cardHeader("🔍", ACCENT, "Identification du micro externe", identifyButton), identifyBody)
    }

    private fun buildActionsCard(): View {
        recordIcon = circleIcon(RED, CARD_TOP, 3)
        recordLabel = actionLabel("Enregistrer")
        monitorIcon = circleIcon(BLUE_IN, CARD_TOP, 2)
        monitorLabel = actionLabel("Arrêter")
        val playIcon = circleIcon(KNOB, null, 0).apply { text = "▶" }

        val recordButton = actionPill(recordIcon, recordLabel) { toggleRecording() }
        val monitorButton = actionPill(monitorIcon, monitorLabel) { if (running) stopMonitoring() else startMonitoring() }
        playButton = actionPill(playIcon, actionLabel("Écouter")) { playLast() }
        setPlayEnabled(false)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(recordButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(monitorButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8); marginEnd = dp(8)
            })
            addView(playButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return card(cardHeader("⚡", ACCENT, "Actions", null), buttons)
    }

    private fun buildStatusBar(): View {
        statusDot = dot(GREEN, 10)
        statusText = text("", 13f, TEXT).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), 0, 0, 0)
        }
        fileText = text("📁  Aucun enregistrement", 13f, TEXT_2).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = rounded(CHASSIS_DARK, 24f, CARD_STROKE)
            addView(statusDot, LinearLayout.LayoutParams(dp(10), dp(10)))
            addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(context).apply { setBackgroundColor(DIVIDER) },
                LinearLayout.LayoutParams(dp(1), dp(22)).apply { marginStart = dp(10); marginEnd = dp(10) })
            addView(fileText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    // ==================================================================== petits outils d'interface

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun dpf(value: Float) = value * resources.displayMetrics.density

    private fun matchWrap() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun cardParams() = matchWrap().apply { topMargin = dp(12) }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun column(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        views.forEach { addView(it) }
    }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEach { addView(it) }
    }

    private fun rounded(color: Int, radius: Float, stroke: Int? = null, strokeWidth: Int = 1) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dpf(radius)
            if (stroke != null) setStroke(dp(strokeWidth), stroke)
        }

    private fun oval(color: Int, stroke: Int? = null, strokeWidth: Int = 1) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        if (stroke != null) setStroke(dp(strokeWidth), stroke)
    }

    private fun ripple(content: Drawable?, mask: Drawable?) =
        RippleDrawable(ColorStateList.valueOf(withAlpha(KNOB, 40)), content, mask)

    private fun dot(color: Int, size: Int) = View(this).apply {
        background = oval(color)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    private fun card(header: View, body: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(CARD_TOP, CARD_BOTTOM)).apply {
            cornerRadius = dpf(20f)
            setStroke(dp(1), CARD_STROKE)
        }
        setPadding(dp(16), dp(14), dp(16), dp(16))
        addView(header, matchWrap())
        addView(body, matchWrap().apply { topMargin = dp(12) })
    }

    private fun cardHeader(icon: String, iconColor: Int, title: String, trailing: View?) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(text(icon, 18f, iconColor, bold = true))
        addView(text(title, 16.5f, TEXT, bold = true).apply { setPadding(dp(10), 0, dp(8), 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) addView(trailing)
    }

    private fun pill(value: String) = text(value, 12.5f, TEXT, bold = true).apply {
        setPadding(dp(12), dp(5), dp(12), dp(5))
        background = rounded(CARD_TOP, 20f, MUTED)
    }

    private fun stylePill(view: TextView, value: String, tone: Tone) {
        view.text = value
        view.setTextColor(tone.light)
        view.background = rounded(withAlpha(tone.main, 50), 20f, withAlpha(tone.main, 200))
    }

    private fun circleIcon(fill: Int, ring: Int?, ringWidth: Int) = text("", 18f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        background = oval(fill, ring, ringWidth)
    }

    private fun actionLabel(value: String) = text(value, 14f, TEXT, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(0, dp(6), 0, 0)
    }

    private fun actionPill(icon: View, label: TextView, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(6), dp(12), dp(6), dp(10))
        background = ripple(rounded(INNER, 26f, CARD_STROKE), null)
        addView(icon, LinearLayout.LayoutParams(dp(46), dp(46)))
        addView(label, matchWrap())
        setOnClickListener { onClick() }
    }

    private fun statusMark(tone: Tone, size: Int = 18) = text(tone.mark, 10f, Color.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        background = oval(tone.main)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    private fun setPlayEnabled(enabled: Boolean) {
        playButton.isEnabled = enabled
        playButton.alpha = if (enabled) 1f else 0.4f
    }

    private fun setHero(tone: Tone, title: String, detail: String) {
        heroCard.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(tone.bgStart, tone.bgEnd),
        ).apply {
            cornerRadius = dpf(22f)
            setStroke(dp(1), withAlpha(tone.main, 140))
        }
        heroBadge.set(tone.main, tone.badge)
        heroTitle.text = title
        heroDetail.text = detail
    }

    private fun setStatus(message: String, error: Boolean = false) {
        statusText.text = message
        statusText.setTextColor(if (error) Tone.BAD.light else TEXT)
        statusDot.background = oval(if (error) RED else if (running) GREEN else SLATE)
    }

    // ==================================================================== choix du micro et de la source

    private fun chooseDevice() {
        if (devices.isEmpty()) return
        val names = devices.map {
            "${typeName(it.type)} — ${it.productName}" + if (isExternal(it)) "  (externe)" else ""
        }.toTypedArray()
        val checked = devices.indexOfFirst { it.id == selectedDeviceId }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Micro à utiliser")
            .setSingleChoiceItems(names, checked) { dialog, which ->
                dialog.dismiss()
                val id = devices.getOrNull(which)?.id ?: return@setSingleChoiceItems
                if (id != selectedDeviceId) {
                    selectedDeviceId = id
                    renderMicCard()
                    restartIfRunning()
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun chooseSource() {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Source audio Android")
            .setSingleChoiceItems(sources.map { it.first }.toTypedArray(), sourcePosition) { dialog, which ->
                dialog.dismiss()
                if (which != sourcePosition) {
                    sourcePosition = which
                    restartIfRunning()
                    setStatus("Source : ${sources[which].first}")
                }
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    // ==================================================================== micros

    private fun refreshDevices() {
        devices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()

        val previous = selectedDeviceId
        if (previous == null || devices.none { it.id == previous }) {
            selectedDeviceId = (devices.firstOrNull { isExternal(it) } ?: devices.firstOrNull())?.id
        }
        renderMicCard()

        if (!running && devices.none { isExternal(it) }) {
            setHero(Tone.WARN, "Aucun micro externe détecté",
                "Branchez le micro (sans la coque) et attendez quelques secondes.")
        }

        if (selectedDeviceId != previous) restartIfRunning()
    }

    private fun renderMicCard() {
        val device = devices.firstOrNull { it.id == selectedDeviceId }
        if (device == null) {
            micName.text = "Aucun micro"
            micLine2.text = "Branchez un micro externe"
            micLine3.text = ""
            externalPill.visibility = View.GONE
            styleSelectedBar(Tone.WARN, "Aucun micro détecté")
            return
        }
        val external = isExternal(device)
        micName.text = device.productName?.toString()?.takeIf { it.isNotBlank() } ?: typeName(device.type)
        micLine2.text = "${typeName(device.type)} · ${channelsDesc(device)}"
        micLine3.text = "${ratesDesc(device)} – 16 bits"

        externalPill.visibility = View.VISIBLE
        if (external) stylePill(externalPill, "✓ EXTERNE", Tone.OK) else stylePill(externalPill, "INTERNE", Tone.IDLE)

        when {
            external -> styleSelectedBar(Tone.OK, "✓  Micro externe sélectionné")
            devices.any { isExternal(it) } -> styleSelectedBar(Tone.WARN, "Micro interne sélectionné : touchez pour changer")
            else -> styleSelectedBar(Tone.WARN, "Aucun micro externe branché")
        }
    }

    private fun styleSelectedBar(tone: Tone, value: String) {
        selectedBar.text = value
        selectedBar.setTextColor(tone.light)
        selectedBar.background = ripple(rounded(withAlpha(tone.main, 40), 14f, withAlpha(tone.main, 150)), null)
    }

    private fun isExternal(device: AudioDeviceInfo) = device.type in setOf(
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    )

    private fun typeName(type: Int) = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Micro interne"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "Micro USB"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "Micro USB (casque)"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "Accessoire USB"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Micro filaire (jack)"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Micro Bluetooth"
        AudioDeviceInfo.TYPE_TELEPHONY -> "Téléphonie"
        AudioDeviceInfo.TYPE_FM_TUNER -> "Tuner FM"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "Son interne"
        else -> "Type $type"
    }

    private fun rateLabel(rate: Int) = if (rate % 1000 == 0) "${rate / 1000} kHz" else "${rate / 1000.0} kHz"

    private fun ratesDesc(device: AudioDeviceInfo): String {
        val rates = device.sampleRates
        return if (rates.isEmpty()) "Toutes fréquences" else rateLabel(rates.max())
    }

    private fun channelsDesc(device: AudioDeviceInfo): String {
        val counts = device.channelCounts
        return when {
            counts.isEmpty() -> "mono / stéréo"
            counts.max() >= 2 -> "${counts.max()} canaux (Stéréo)"
            else -> "1 canal (Mono)"
        }
    }

    // ==================================================================== écoute

    private fun hasMicPermission() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun restartIfRunning() {
        if (running) {
            val wasRecording = recordingToFile
            stopMonitoring()
            startMonitoring()
            if (wasRecording && running) {
                recordingToFile = true
                recordStartedAt = SystemClock.elapsedRealtime()
                updateButtons()
            }
        }
    }

    private fun pickSampleRate(device: AudioDeviceInfo?): Int {
        val supported = device?.sampleRates?.toList().orEmpty()
        val candidates = if (supported.isEmpty()) listOf(48000, 44100, 16000)
        else listOf(48000, 44100).filter { it in supported } + supported.sortedDescending()
        return candidates.firstOrNull {
            AudioRecord.getMinBufferSize(it, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0
        } ?: 44100
    }

    private fun startMonitoring() {
        if (running || identifying || diagnosing) return
        if (!hasMicPermission()) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }

        val device = devices.firstOrNull { it.id == selectedDeviceId }
        val source = sources[sourcePosition].second
        val rate = pickSampleRate(device)
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) {
            setHero(Tone.BAD, "Format audio non pris en charge", "${rateLabel(rate)} refusé par le téléphone.")
            return
        }

        val record = try {
            AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuffer * 4)
        } catch (e: Exception) {
            setHero(Tone.BAD, "Impossible d'ouvrir le micro", "Changez la source audio avec ⚙. (${e.message})")
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            setHero(Tone.BAD, "Impossible d'ouvrir le micro", "Cette source ne marche pas ici : changez-la avec ⚙.")
            return
        }

        if (device != null) record.setPreferredDevice(device)
        record.addOnRoutingChangedListener(AudioRouting.OnRoutingChangedListener { routing ->
            showRoutedDevice(routing.routedDevice)
        }, handler)

        try {
            record.startRecording()
        } catch (e: Exception) {
            record.release()
            setHero(Tone.BAD, "Le micro n'a pas pu démarrer", e.message ?: "")
            return
        }

        audioRecord = record
        running = true
        silentSince = 0L
        routeMismatch = false
        worker = Thread({ captureLoop(record, rate) }, "capture-audio").also { it.start() }
        handler.postDelayed({ if (audioRecord === record) showRoutedDevice(record.routedDevice) }, 400)

        setHero(Tone.IDLE, "Écoute en cours…", "Parlez ou tapotez le micro externe.")
        formatDot.background = oval(GREEN)
        formatText.text = "${rateLabel(rate)} · 16 bits · Mono"
        setStatus("Écoute à ${rateLabel(rate)}")
        updateButtons()
    }

    private fun stopMonitoring() {
        recordingToFile = false
        running = false
        worker?.join(1500)
        worker = null
        audioRecord = null
        if (::arcMeter.isInitialized) {
            arcMeter.reset()
            arcMeter.label = "— dB"
            wave.reset()
            peakPill.text = "Crête : —"
            formatDot.background = oval(SLATE)
            setHero(Tone.IDLE, "Écoute arrêtée", "Appuyez sur « Démarrer » pour tester le micro.")
            setStatus("Écoute arrêtée")
            updateButtons()
        }
    }

    private fun updateButtons() {
        monitorIcon.text = if (running) "■" else "◉"
        monitorLabel.text = if (running) "Arrêter" else "Démarrer"
        if (recordingToFile) {
            recordIcon.text = "■"
            recordLabel.setTextColor(Tone.BAD.light)
            updateRecordTimer()
        } else {
            recordIcon.text = ""
            recordLabel.text = "Enregistrer"
            recordLabel.setTextColor(TEXT)
        }
    }

    private fun updateRecordTimer() {
        val seconds = (SystemClock.elapsedRealtime() - recordStartedAt) / 1000
        recordLabel.text = String.format(Locale.FRANCE, "%02d:%02d", seconds / 60, seconds % 60)
    }

    private fun showRoutedDevice(routed: AudioDeviceInfo?) {
        if (routed == null) {
            routeMismatch = false
            routedText.text = ""
            return
        }
        val selected = devices.firstOrNull { it.id == selectedDeviceId }
        routeMismatch = selected != null && routed.id != selected.id
        routedName = typeName(routed.type)
        routedText.text = if (routeMismatch) "⚠ Android utilise en réalité : $routedName — ${routed.productName}"
        else "Utilisé en ce moment : $routedName"
        routedText.setTextColor(if (routeMismatch) Tone.BAD.light else TEXT_2)
    }

    // ==================================================================== capture (thread séparé)

    private fun captureLoop(record: AudioRecord, rate: Int) {
        val samples = ShortArray(rate / 20) // 50 ms
        val bytes = ByteArray(samples.size * 2)
        var wavFile: File? = null
        var wav: RandomAccessFile? = null
        var dataBytes = 0L

        try {
            while (running) {
                val count = record.read(samples, 0, samples.size)
                if (count < 0) {
                    handler.post { setHero(Tone.BAD, "Erreur de lecture du micro", "Code $count. Débranchez puis rebranchez le micro.") }
                    break
                }
                if (count == 0) continue

                var peak = 0
                var sum = 0.0
                for (i in 0 until count) {
                    val v = samples[i].toInt()
                    val a = abs(v)
                    if (a > peak) peak = a
                    sum += v.toDouble() * v
                }
                val rms = sqrt(sum / count)
                val db = if (rms > 0) 20 * log10(rms / 32768.0) else -90.0
                val peakFinal = peak
                handler.post { updateLevel(peakFinal, db) }

                if (recordingToFile) {
                    val out = wav ?: RandomAccessFile(File(cacheDir, "enregistrement.wav").also { wavFile = it }, "rw").also {
                        it.setLength(0)
                        it.write(ByteArray(44)) // en-tête WAV complété à la fin
                        dataBytes = 0
                        wav = it
                    }
                    for (i in 0 until count) {
                        val v = samples[i].toInt()
                        bytes[2 * i] = (v and 0xFF).toByte()
                        bytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
                    }
                    out.write(bytes, 0, count * 2)
                    dataBytes += count * 2
                } else {
                    wav?.let { finishAndSave(it, wavFile!!, dataBytes, rate) }
                    wav = null
                }
            }
            wav?.let { finishAndSave(it, wavFile!!, dataBytes, rate) }
        } catch (e: Exception) {
            handler.post { setStatus("Erreur : ${e.message}", true) }
        } finally {
            try { record.stop() } catch (ignored: Exception) {}
            record.release()
        }
    }

    private fun updateLevel(peak: Int, db: Double) {
        if (!running) return
        val level = ((db + 60) / 60).toFloat()
        arcMeter.setLevel(level)
        arcMeter.label = if (db <= -89) "−∞ dB" else String.format(Locale.FRANCE, "%.0f dB", db).replace("-", "−")
        wave.push(level)
        peakPill.text = String.format(Locale.FRANCE, "Crête : %,d", peak)
        if (recordingToFile) updateRecordTimer()

        val now = SystemClock.elapsedRealtime()
        if (peak == 0) {
            if (silentSince == 0L) silentSince = now
        } else {
            silentSince = 0L
        }

        val selected = devices.firstOrNull { it.id == selectedDeviceId }
        when {
            routeMismatch -> setHero(Tone.BAD, "Mauvais micro utilisé",
                "Android utilise « $routedName » au lieu du micro choisi. Changez la source avec ⚙.")
            selected == null || !isExternal(selected) -> setHero(Tone.WARN, "Micro interne utilisé",
                "Aucun micro externe sélectionné ou détecté.")
            peak == 0 && now - silentSince > 2000 -> setHero(Tone.BAD, "Silence total",
                "Le micro n'envoie aucun son : vérifiez qu'il est allumé, appairé et pas en sourdine.")
            peak == 0 -> Unit // on attend 2 s avant de conclure
            peak >= 32000 -> setHero(Tone.WARN, "Son saturé", "Le son est trop fort : éloignez le micro ou baissez son gain.")
            peak < 100 -> setHero(Tone.WARN, "Son très faible", "Parlez plus près du micro ou montez son volume.")
            else -> setHero(Tone.OK, "Le micro fonctionne", "Le son du micro externe arrive bien.")
        }
    }

    // ==================================================================== mises à jour automatiques

    private fun checkForUpdate() {
        Thread({
            val release = try { Updater.findUpdate(applicationContext) } catch (e: Exception) { null }
            if (release != null) handler.post { showUpdate(release) }
        }, "maj").start()
    }

    private fun showUpdate(release: AppRelease, progress: String? = null, error: String? = null) {
        pendingRelease = release
        updateCard.removeAllViews()
        updateCard.visibility = View.VISIBLE
        updateCard.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(c("#D9EFE7"), c("#EEF6EE"))).apply {
            cornerRadius = dpf(18f)
            setStroke(dp(1), withAlpha(TEAL, 150))
        }
        updateCard.setPadding(dp(14), dp(12), dp(14), dp(12))

        val button = text(if (progress != null) progress else "Mettre à jour", 13.5f, CARD_TOP, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = ripple(rounded(if (progress != null) MUTED else TEAL, 20f), null)
            isEnabled = progress == null
            setOnClickListener { startUpdate(release) }
        }
        updateCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(column(
                text("⬆  Nouvelle version ${release.versionName}", 15f, c("#1D6B5C"), bold = true),
                text("Vous avez la ${Updater.currentVersionName(this@MainActivity)}.", 12f, TEXT_2),
            ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(button)
        })
        if (release.notes.isNotBlank()) {
            updateCard.addView(text(release.notes, 12.5f, TEXT).apply { setPadding(0, dp(8), 0, 0) })
        }
        if (error != null) {
            updateCard.addView(text(error, 12.5f, RED).apply { setPadding(0, dp(8), 0, 0) })
        }
    }

    private fun startUpdate(release: AppRelease) {
        if (updating) return
        if (!Updater.canInstall(this)) {
            // Une seule fois : Android demande d'autoriser cette application à installer ses mises à jour.
            waitingInstallPermission = true
            showUpdate(release, error = "Autorisez « Test Micro USB » à installer des applications, puis revenez ici.")
            try { Updater.openInstallPermission(this) } catch (e: Exception) { }
            return
        }
        updating = true
        showUpdate(release, progress = "0 %")
        Thread({
            try {
                Updater.downloadAndInstall(applicationContext, release) { percent ->
                    handler.post { showUpdate(release, progress = "$percent %") }
                }
                handler.post { showUpdate(release, progress = "Installation…") }
            } catch (e: Exception) {
                handler.post { showUpdate(release, error = "Téléchargement impossible : ${e.message ?: "erreur réseau"}") }
            } finally {
                updating = false
            }
        }, "maj-telechargement").start()
    }

    // ==================================================================== assistant de diagnostic

    private fun buildAssistantCard(): View {
        assistantButton = pill("▶  Lancer").apply {
            setTextColor(CARD_TOP)
            textSize = 14f
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = ripple(rounded(ACCENT, 20f), null)
            setOnClickListener { startDiagnosis() }
        }
        assistantBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text("Je vérifie tout pour vous : le micro, le port USB-C, les réglages du téléphone " +
                "et les permissions de vos applications. Je vous dis ensuite ce qui bloque et comment le régler.",
                13f, TEXT_2))
        }
        return card(cardHeader("✦", ACCENT, "Assistant de diagnostic", assistantButton), assistantBody)
    }

    private fun startDiagnosis() {
        if (diagnosing || identifying) return
        val wasRunning = running
        stopMonitoring()
        diagnosing = true
        assistantButton.text = "Analyse…"
        assistantButton.isEnabled = false

        val progressText = text("Démarrage…", 13f, TEXT)
        assistantBody.removeAllViews()
        assistantBody.addView(row(
            ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
                indeterminateTintList = ColorStateList.valueOf(TEAL)
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            },
            progressText.apply { setPadding(dp(10), 0, 0, 0) },
        ))
        setHero(Tone.IDLE, "Diagnostic en cours…", "Parlez ou tapotez le micro externe pendant l'analyse.")

        val engine = DiagnosticEngine(applicationContext) { step -> handler.post { progressText.text = step } }
        Thread({
            val report = try { engine.run() } catch (e: Exception) { null }
            handler.post {
                diagnosing = false
                assistantButton.text = "↻  Relancer"
                assistantButton.isEnabled = true
                if (report != null) showReport(report)
                else {
                    assistantBody.removeAllViews()
                    assistantBody.addView(text("Le diagnostic n'a pas pu aller au bout. Réessayez.", 13f, Tone.BAD.light))
                }
                if (wasRunning || hasMicPermission()) startMonitoring()
            }
        }, "diagnostic").start()
    }

    private fun toneOf(severity: Severity) = when (severity) {
        Severity.PROBLEM -> Tone.BAD
        Severity.WARNING -> Tone.WARN
        Severity.INFO -> Tone.IDLE
        Severity.OK -> Tone.OK
    }

    private fun showReport(report: Report) {
        lastReport = report
        if (aiPreview.visibility == View.VISIBLE) aiPreview.text = currentPrompt(compact = false)
        assistantBody.removeAllViews()
        val tone = toneOf(report.severity)

        // Conclusion
        assistantBody.addView(column(
            text(report.headline, 15.5f, tone.light, bold = true),
            text(report.summary, 13f, TEXT).apply { setPadding(0, dp(4), 0, 0) },
        ).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(tone.bgStart, tone.bgEnd)).apply {
                cornerRadius = dpf(14f)
                setStroke(dp(1), withAlpha(tone.main, 140))
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }, matchWrap())

        // Problèmes, points à surveiller et informations
        val issues = report.findings.filter { it.severity != Severity.OK }
        issues.forEachIndexed { index, finding ->
            assistantBody.addView(findingView(index + 1, finding), matchWrap().apply { topMargin = dp(10) })
        }

        // Vérifications réussies (repliées)
        val passed = report.findings.filter { it.severity == Severity.OK }
        if (passed.isNotEmpty()) {
            val list = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                passed.forEach { finding ->
                    addView(row(statusMark(Tone.OK, 16), text(finding.title, 12.5f, TEXT).apply {
                        setPadding(dp(8), 0, 0, 0)
                    }).apply { setPadding(0, dp(6), 0, 0) })
                }
            }
            val toggle = text("✓  ${passed.size} vérification${if (passed.size > 1) "s" else ""} sans problème  ▾",
                13f, Tone.OK.light, bold = true).apply {
                setPadding(0, dp(14), 0, dp(2))
                setOnClickListener {
                    val open = list.visibility == View.VISIBLE
                    list.visibility = if (open) View.GONE else View.VISIBLE
                    text = text.toString().dropLast(1) + if (open) "▾" else "▴"
                }
            }
            assistantBody.addView(toggle, matchWrap())
            assistantBody.addView(list, matchWrap())
        }

        // Le bandeau du haut reprend la conclusion.
        setHero(tone, report.headline, report.summary)
    }

    private fun findingView(number: Int, finding: Finding): View {
        val tone = toneOf(finding.severity)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = rounded(CHASSIS_DARK, 14f, withAlpha(tone.main, 110))

            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(statusMark(tone, 20).apply {
                    (layoutParams as LinearLayout.LayoutParams).topMargin = dp(1)
                })
                addView(text("$number. ${finding.title}", 14.5f, TEXT, bold = true).apply { setPadding(dp(10), 0, 0, 0) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
            if (finding.explanation.isNotBlank()) {
                addView(text(finding.explanation, 13f, TEXT_2).apply { setPadding(dp(30), dp(4), 0, 0) })
            }
            finding.steps.forEachIndexed { i, step ->
                addView(text("${'a' + i}) $step", 13f, TEXT).apply { setPadding(dp(30), dp(6), 0, 0) })
            }
            finding.action?.let { action ->
                addView(text("${action.label}  ›", 13.5f, CARD_TOP, bold = true).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(14), dp(9), dp(14), dp(9))
                    background = ripple(rounded(ACCENT, 20f), null)
                    setOnClickListener { openScreen(action) }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10)
                    marginStart = dp(30)
                })
            }
        }
    }

    /** Ouvre le premier écran disponible de la liste ; sinon, les Paramètres. */
    private fun openScreen(action: FixAction) {
        for (intent in action.intents) {
            try {
                startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                setStatus("Revenez ici puis touchez « Relancer » pour vérifier.")
                return
            } catch (e: Exception) {
                // écran absent sur ce téléphone ou refusé : on essaie le suivant
            }
        }
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            setStatus("Impossible d'ouvrir les Paramètres.", true)
        }
    }

    // ==================================================================== assistant IA en ligne

    private fun buildAiCard(): View {
        val freeBadge = pill("GRATUIT").apply { stylePill(this, "GRATUIT", Tone.OK) }

        aiQuestion = EditText(this).apply {
            hint = "Ex. : le micro ne marche pas sur TikTok"
            setHintTextColor(withAlpha(TEXT_2, 170))
            setTextColor(TEXT)
            textSize = 14f
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = rounded(CARD_TOP, 14f, MUTED)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val services = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            AiService.values().forEachIndexed { i, service ->
                addView(text(service.label, 13.5f, CARD_TOP, bold = true).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(4), dp(10), dp(4), dp(10))
                    background = ripple(rounded(ACCENT, 20f), null)
                    setOnClickListener { askAi(service) }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = dp(8)
                })
            }
        }

        val shareButton = text("Envoyer à une autre appli IA (Gemini, Claude…)  ›", 13f, ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = ripple(rounded(CARD_TOP, 20f, ACCENT, 2), null)
            setOnClickListener { shareToAiApp() }
        }

        aiPreview = text("", 11.5f, TEXT_2).apply {
            visibility = View.GONE
            setTextIsSelectable(true)
            background = rounded(CHASSIS_DARK, 12f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val previewToggle = text("Voir ce qui sera envoyé  ▾", 12.5f, TEXT_2, bold = true).apply {
            setPadding(0, dp(12), 0, dp(6))
            setOnClickListener {
                val open = aiPreview.visibility == View.VISIBLE
                if (!open) aiPreview.text = currentPrompt(compact = false)
                aiPreview.visibility = if (open) View.GONE else View.VISIBLE
                text = if (open) "Voir ce qui sera envoyé  ▾" else "Masquer  ▴"
            }
        }

        val offlineButton = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = ripple(GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(c("#2F9A85"), c("#1D6B5C"))).apply { cornerRadius = dpf(16f) }, null)
            addView(text("✦", 20f, CARD_TOP).apply { setPadding(0, 0, dp(12), 0) })
            addView(column(
                text("IA du téléphone · hors ligne", 15f, CARD_TOP, bold = true),
                text("Discutez sans Internet, rien ne sort du téléphone.", 12f, withAlpha(CARD_TOP, 220)),
            ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(text("›", 22f, CARD_TOP))
            setOnClickListener {
                startActivity(LocalChatActivity.intent(this@MainActivity, AiPrompt.facts(this@MainActivity, lastReport)))
            }
        }

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(offlineButton, matchWrap())
            addView(text("Ou en ligne, avec une IA gratuite (sans compte) :", 12.5f, TEXT_2, bold = true).apply {
                setPadding(0, dp(14), 0, 0)
            })
            addView(text("Posez votre question à une IA gratuite. Je lui transmets votre question et les résultats " +
                "du diagnostic. Il faut une connexion Internet, mais aucun compte ni paiement.", 13f, TEXT_2))
            addView(aiQuestion, matchWrap().apply { topMargin = dp(10) })
            addView(services, matchWrap().apply { topMargin = dp(10) })
            addView(shareButton, matchWrap().apply { topMargin = dp(8) })
            addView(previewToggle, matchWrap())
            addView(aiPreview, matchWrap())
            addView(text("Seuls le modèle du téléphone, la liste des micros et les résultats du diagnostic sont envoyés. " +
                "La réponse s'affiche sur le site du service choisi.", 11.5f, TEXT_2).apply {
                setPadding(0, dp(6), 0, 0)
            })
        }
        return card(cardHeader("✧", ACCENT, "Assistant IA", freeBadge), body)
    }

    private fun currentPrompt(compact: Boolean) =
        AiPrompt.build(this, lastReport, aiQuestion.text.toString().trim(), compact)

    private fun askAi(service: AiService) {
        if (lastReport == null) {
            setStatus("Conseil : lancez d'abord l'assistant de diagnostic pour une réponse plus précise.")
        }
        val intent = WebAssistantActivity.intent(this, service, currentPrompt(compact = false), currentPrompt(compact = true))
        startActivity(intent)
    }

    private fun shareToAiApp() {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, currentPrompt(compact = false))
        try {
            startActivity(Intent.createChooser(send, "Envoyer à une application IA"))
        } catch (e: Exception) {
            setStatus("Aucune application ne peut recevoir le texte.", true)
        }
    }

    // ==================================================================== identification

    /** Un type d'application et la source audio Android qu'il utilise. */
    private data class AppKind(val icon: String, val title: String, val source: Int)

    private val appKinds = listOf(
        AppKind("📷", "Caméra (Xiaomi, Instagram, TikTok)", MediaRecorder.AudioSource.CAMCORDER),
        AppKind("🎙", "Dictaphone, notes vocales", MediaRecorder.AudioSource.MIC),
        AppKind("💬", "WhatsApp, Messenger, Meet", MediaRecorder.AudioSource.VOICE_COMMUNICATION),
        AppKind("🗣", "Assistant vocal, dictée", MediaRecorder.AudioSource.VOICE_RECOGNITION),
        AppKind("🎵", "Applications audio pro", MediaRecorder.AudioSource.UNPROCESSED),
    )

    private fun startIdentification() {
        if (identifying || diagnosing) return
        if (!hasMicPermission()) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        val wasRunning = running
        stopMonitoring()
        identifying = true
        identifyButton.text = "Analyse…"
        identifyButton.isEnabled = false
        identifyBody.removeAllViews()
        identifyBody.addView(text("Analyse du port USB-C et test des applications…", 13f, TEXT_2))

        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList()
        Thread({
            val usb = readUsbDevices(this)
            val external = inputs.filter { isExternal(it) }
            val routes = if (external.isEmpty()) emptyList()
            else appKinds.map { it to probeAudioRoute(it.source) }

            handler.post {
                identifying = false
                identifyButton.text = "↻  Relancer"
                identifyButton.isEnabled = true
                showIdentification(usb, external, routes)
                if (wasRunning) startMonitoring()
            }
        }, "identification").start()
    }

    private fun showIdentification(
        usb: List<UsbAudioInfo>,
        external: List<AudioDeviceInfo>,
        routes: List<Pair<AppKind, AudioDeviceInfo?>>,
    ) {
        identifyBody.removeAllViews()
        val usbAudio = usb.filter { it.isAudio }
        val main = usbAudio.firstOrNull { it.hasInput } ?: usbAudio.firstOrNull() ?: usb.firstOrNull()

        // ---- Colonne gauche : résultat et fiche
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val (tone, title, detail) = when {
            external.isNotEmpty() -> Triple(Tone.OK, "Micro reconnu",
                "Appareil ${main?.standard ?: typeName(external.first().type)}")
            usbAudio.any { it.hasInput } -> Triple(Tone.WARN, "Vu mais pas activé",
                "Débranchez, attendez 5 s, rebranchez. Sinon redémarrez le téléphone.")
            usbAudio.isNotEmpty() -> Triple(Tone.BAD, "Sans entrée micro",
                "Vu comme un casque ou un haut-parleur, pas comme un micro.")
            usb.isNotEmpty() -> Triple(Tone.BAD, "Appareil non audio",
                "Ce qui est branché n'est pas reconnu comme un micro.")
            else -> Triple(Tone.BAD, "Rien de détecté",
                "Micro sans doute analogique (non pris en charge), ou câble/port défectueux.")
        }
        left.addView(row(statusMark(tone), text("Résultat", 14.5f, TEXT, bold = true).apply { setPadding(dp(8), 0, 0, 0) }))
        left.addView(text(title, 15f, tone.light, bold = true).apply { setPadding(0, dp(8), 0, 0) })
        left.addView(text(detail, 12.5f, TEXT_2).apply { setPadding(0, dp(2), 0, 0) })

        if (main != null || external.isNotEmpty()) {
            left.addView(row(text("📄", 14f, TEXT), text("Fiche du micro", 14.5f, TEXT, bold = true).apply {
                setPadding(dp(8), 0, 0, 0)
            }).apply { setPadding(0, dp(16), 0, dp(4)) })
            if (main != null) {
                left.addView(infoLine("ID : " + String.format(Locale.ROOT, "%04X:%04X", main.vendorId, main.productId)))
                if (main.isAudio) left.addView(infoLine("Entrée micro : " + if (main.hasInput) "oui" else "non"))
            }
            external.firstOrNull()?.let { left.addView(infoLine("Formats : 16 bits, ${ratesDesc(it)}")) }
        }

        // ---- Colonne droite : autres applications
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        right.addView(row(text("▦", 15f, ACCENT, bold = true), text("Utilisé par les autres applications ?", 13.5f, TEXT, bold = true).apply {
            setPadding(dp(8), 0, 0, 0)
        }))
        if (routes.isEmpty()) {
            right.addView(text("Branchez un micro externe pour lancer ce test.", 12.5f, TEXT_2).apply {
                setPadding(0, dp(8), 0, 0)
            })
        }
        for ((kind, routed) in routes) {
            val rowTone = when {
                routed == null -> Tone.IDLE
                isExternal(routed) -> Tone.OK
                else -> Tone.BAD
            }
            right.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, 0)
                addView(text(kind.icon, 15f, TEXT))
                addView(text(kind.title, 12f, TEXT).apply { setPadding(dp(8), 0, dp(6), 0) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(statusMark(rowTone))
            }, matchWrap())
        }

        identifyBody.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(12), dp(12), dp(14))
            background = rounded(CHASSIS_DARK, 14f, DIVIDER)
            addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(View(context).apply { setBackgroundColor(DIVIDER) },
                LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                    marginStart = dp(10); marginEnd = dp(10)
                })
            addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
        }, matchWrap())

        // ---- Conclusion
        if (routes.isEmpty()) return
        val okCount = routes.count { it.second?.let(::isExternal) == true }
        val tested = routes.count { it.second != null }
        val (cTone, message) = when {
            tested == 0 -> Tone.IDLE to "Le test n'a pas pu être fait sur ce téléphone."
            okCount == tested -> Tone.OK to "Les autres applications utiliseront automatiquement le micro externe."
            okCount == 0 -> Tone.BAD to "Android garde le micro interne pour toutes les applications. Une application " +
                "ne peut pas changer ce choix pour les autres : utilisez une app qui permet de choisir le micro " +
                "(Open Camera, Blackmagic Camera)."
            else -> Tone.WARN to "Seules les applications en vert utiliseront le micro externe. Pour les autres, " +
                "Android choisit le micro interne et aucune app ne peut forcer ce choix à sa place."
        }
        identifyBody.addView(text(message, 12.5f, cTone.light).apply {
            background = rounded(withAlpha(cTone.main, 35), 12f, withAlpha(cTone.main, 120))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }, matchWrap().apply { topMargin = dp(10) })
    }

    private fun infoLine(value: String) = text(value, 12.5f, TEXT).apply { setPadding(0, dp(3), 0, 0) }

    // ==================================================================== enregistrement

    private fun toggleRecording() {
        if (recordingToFile) {
            recordingToFile = false
            setStatus("Sauvegarde…")
        } else {
            if (!running) startMonitoring()
            if (!running) return
            recordStartedAt = SystemClock.elapsedRealtime()
            recordingToFile = true
            setStatus("● Enregistrement en cours")
        }
        updateButtons()
    }

    private fun finishAndSave(wav: RandomAccessFile, file: File, dataBytes: Long, rate: Int) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt((36 + dataBytes).toInt())
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1.toShort())  // PCM
            putShort(1.toShort())  // mono
            putInt(rate)
            putInt(rate * 2)
            putShort(2.toShort())
            putShort(16.toShort())
            put("data".toByteArray())
            putInt(dataBytes.toInt())
        }
        wav.seek(0)
        wav.write(header.array())
        wav.close()

        val name = "TestMicro_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.FRANCE).format(Date()) + ".wav"
        try {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/TestMicro")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("création du fichier refusée")
            contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            file.delete()

            handler.post {
                lastSavedUri = uri
                setPlayEnabled(true)
                fileText.text = "📁  Musique/TestMicro/$name"
                setStatus("✓ Enregistré")
            }
        } catch (e: Exception) {
            handler.post { setStatus("Sauvegarde impossible : ${e.message}", true) }
        }
    }

    private fun playLast() {
        val uri = lastSavedUri ?: return
        player?.release()
        player = try {
            MediaPlayer().apply {
                setDataSource(this@MainActivity, uri)
                prepare()
                start()
            }
        } catch (e: Exception) {
            setStatus("Lecture impossible : ${e.message}", true)
            null
        }
    }

    companion object {
        private const val REQ_MIC = 1
    }
}
