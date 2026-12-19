package com.testmicro.usb

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlin.math.abs

// ==================================================================== modèle du rapport

internal enum class Severity { PROBLEM, WARNING, INFO, OK }

/** Un bouton « Ouvrir … » : on essaie les écrans dans l'ordre jusqu'à ce que l'un s'ouvre. */
internal data class FixAction(val label: String, val intents: List<Intent>)

internal data class Finding(
    val severity: Severity,
    val title: String,
    val explanation: String = "",
    val steps: List<String> = emptyList(),
    val action: FixAction? = null,
    val priority: Int = 0,
)

internal data class Report(
    val severity: Severity,
    val headline: String,
    val summary: String,
    val findings: List<Finding>,
)

// ==================================================================== outils partagés

/** Ce que le port USB-C révèle de l'appareil branché. */
internal data class UsbAudioInfo(
    val name: String,
    val vendorId: Int,
    val productId: Int,
    val isAudio: Boolean,
    val hasInput: Boolean,
    val hasOutput: Boolean,
    val standard: String,
)

internal fun readUsbDevices(context: Context): List<UsbAudioInfo> {
    val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
    return usbManager.deviceList.values.map { device ->
        var audio = false
        var input = false
        var output = false
        var uac2 = false
        for (i in 0 until device.interfaceCount) {
            val itf = device.getInterface(i)
            if (itf.interfaceClass != UsbConstants.USB_CLASS_AUDIO) continue
            audio = true
            if (itf.interfaceProtocol == 0x20) uac2 = true
            if (itf.interfaceSubclass == 2) { // flux audio
                for (e in 0 until itf.endpointCount) {
                    val endpoint = itf.getEndpoint(e)
                    if (endpoint.type == UsbConstants.USB_ENDPOINT_XFER_ISOC) {
                        if (endpoint.direction == UsbConstants.USB_DIR_IN) input = true else output = true
                    }
                }
            }
        }
        val manufacturer = try { device.manufacturerName } catch (e: Exception) { null }
        val product = try { device.productName } catch (e: Exception) { null }
        val name = listOfNotNull(manufacturer, product).joinToString(" ").ifBlank { device.deviceName }
        UsbAudioInfo(name, device.vendorId, device.productId, audio, input, output,
            if (uac2) "USB Audio 2.0" else "USB Audio 1.0")
    }
}

private fun workingSampleRate(): Int = listOf(48000, 44100, 16000).firstOrNull {
    AudioRecord.getMinBufferSize(it, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0
} ?: 44100

/** Ouvre le micro comme le ferait une autre app (sans choisir d'appareil) et regarde où Android l'envoie. */
internal fun probeAudioRoute(source: Int): AudioDeviceInfo? = capture(source, null, reads = 3)?.second

/** Écoute [device] pendant ~1,2 s ; renvoie la crête mesurée et le micro réellement utilisé. */
internal fun measureSignal(device: AudioDeviceInfo): Pair<Int, AudioDeviceInfo?>? =
    capture(MediaRecorder.AudioSource.MIC, device, reads = 24)

private fun capture(source: Int, device: AudioDeviceInfo?, reads: Int): Pair<Int, AudioDeviceInfo?>? {
    val rate = workingSampleRate()
    val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (minBuffer <= 0) return null
    val record = try {
        AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuffer * 4)
    } catch (e: Exception) {
        return null
    }
    if (record.state != AudioRecord.STATE_INITIALIZED) {
        record.release()
        return null
    }
    return try {
        if (device != null) record.setPreferredDevice(device)
        record.startRecording()
        val buffer = ShortArray(rate / 20)
        var peak = 0
        repeat(reads) {
            val n = record.read(buffer, 0, buffer.size)
            for (i in 0 until n) {
                val a = abs(buffer[i].toInt())
                if (a > peak) peak = a
            }
        }
        peak to record.routedDevice
    } catch (e: Exception) {
        null
    } finally {
        try { record.stop() } catch (ignored: Exception) {}
        record.release()
    }
}

internal val USB_INPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_ACCESSORY,
)

// ==================================================================== écrans de réglages

internal object SettingsScreens {
    private fun settings(action: String) = Intent(action)

    fun appPermissions(pkg: String) = listOf(
        // Écran des autorisations de MIUI, puis l'écran standard d'Android.
        Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", pkg),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")),
    )

    val developerOptions = listOf(settings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
    val aboutPhone = listOf(settings(Settings.ACTION_DEVICE_INFO_SETTINGS))
    val privacy = listOf(settings(Settings.ACTION_PRIVACY_SETTINGS), settings(Settings.ACTION_SECURITY_SETTINGS))
    val sound = listOf(settings(Settings.ACTION_SOUND_SETTINGS))
    val bluetooth = listOf(settings(Settings.ACTION_BLUETOOTH_SETTINGS))

    fun playStore(pkg: String) = listOf(
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")),
        Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")),
    )

    fun launch(context: Context, pkg: String): List<Intent> =
        listOfNotNull(context.packageManager.getLaunchIntentForPackage(pkg))
}

// ==================================================================== moteur de diagnostic

/**
 * Assistant de diagnostic hors ligne : lance toutes les vérifications, croise les résultats
 * avec des règles d'expert et produit un rapport classé, avec des corrections guidées.
 */
internal class DiagnosticEngine(
    private val context: Context,
    private val progress: (String) -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val pm = context.packageManager
    private val findings = mutableListOf<Finding>()

    /** Applications courantes qui utilisent le micro (nom affiché). */
    private val knownApps = listOf(
        "com.android.camera" to "Appareil photo Xiaomi",
        "com.android.soundrecorder" to "Enregistreur Xiaomi",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.instagram.android" to "Instagram",
        "com.snapchat.android" to "Snapchat",
        "com.facebook.katana" to "Facebook",
        "com.facebook.orca" to "Messenger",
        "com.whatsapp" to "WhatsApp",
        "com.whatsapp.w4b" to "WhatsApp Business",
        "org.telegram.messenger" to "Telegram",
        "com.google.android.youtube" to "YouTube",
        "com.google.android.apps.meetings" to "Google Meet",
        "us.zoom.videomeetings" to "Zoom",
        "net.sourceforge.opencamera" to "Open Camera",
        "com.blackmagicdesign.android.blackmagiccam" to "Blackmagic Camera",
    )

    fun run(): Report {
        val hasPermission = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        checkOwnPermission(hasPermission)
        checkMuted()
        checkBusyMicrophone()
        val usbMic = checkUsbPort()
        checkBluetooth()
        if (hasPermission) {
            checkMicrophoneBlocked()
            if (usbMic != null) checkExternalSignal(usbMic)
        }
        checkUsbRouting()
        checkOtherAppsPermissions()
        if (hasPermission && usbMic != null) checkRoutesForOtherApps()

        return buildReport()
    }

    // ---------------------------------------------------------------- vérifications

    private fun checkOwnPermission(granted: Boolean) {
        progress("Vérification de la permission Micro…")
        if (granted) {
            findings += Finding(Severity.OK, "Test Micro USB a accès au micro")
        } else {
            findings += Finding(
                Severity.PROBLEM, "Test Micro USB n'a pas accès au micro",
                "Sans cette permission, je ne peux pas tester le son.",
                listOf("Touchez « Ouvrir les autorisations ».", "Touchez « Micro », puis « Autoriser »."),
                FixAction("Ouvrir les autorisations", SettingsScreens.appPermissions(context.packageName)),
                priority = 100,
            )
        }
    }

    private fun checkMuted() {
        progress("Vérification du micro du téléphone…")
        if (audioManager.isMicrophoneMute) {
            findings += Finding(
                Severity.PROBLEM, "Le micro du téléphone est coupé",
                "Le système a mis le micro en sourdine, souvent à la fin d'un appel.",
                listOf("Terminez tout appel en cours.", "Redémarrez le téléphone si le problème continue."),
                FixAction("Ouvrir les réglages du son", SettingsScreens.sound),
                priority = 90,
            )
        } else {
            findings += Finding(Severity.OK, "Le micro n'est pas en sourdine")
        }
    }

    private fun checkBusyMicrophone() {
        progress("Recherche d'une autre application qui utilise le micro…")
        val active = try { audioManager.activeRecordingConfigurations.size } catch (e: Exception) { 0 }
        if (active > 0) {
            findings += Finding(
                Severity.WARNING, "Une autre application utilise déjà le micro",
                "Quand une application enregistre, Android peut couper le micro des autres.",
                listOf(
                    "Ouvrez l'écran des applications récentes (carré ou glissement depuis le bas).",
                    "Fermez les applications d'appel, de dictaphone, d'assistant vocal ou de visio.",
                    "Relancez le diagnostic.",
                ),
                priority = 60,
            )
        } else {
            findings += Finding(Severity.OK, "Aucune autre application n'occupe le micro")
        }
    }

    /** Renvoie le micro USB reconnu par Android, s'il y en a un. */
    private fun checkUsbPort(): AudioDeviceInfo? {
        progress("Analyse du port USB-C…")
        val usb = readUsbDevices(context)
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val usbMic = inputs.firstOrNull { it.type in USB_INPUT_TYPES }
        val audio = usb.filter { it.isAudio }

        when {
            usbMic != null -> {
                val standard = audio.firstOrNull { it.hasInput }?.standard
                findings += Finding(Severity.OK, "Micro USB reconnu : ${usbMic.productName}" +
                    if (standard != null) " ($standard)" else "")
            }
            audio.any { it.hasInput } -> findings += Finding(
                Severity.PROBLEM, "Micro vu sur le port USB, mais pas activé par Android",
                "Le micro est bien branché et c'est un micro numérique, mais Android ne l'a pas encore mis en service.",
                listOf(
                    "Débranchez le micro, attendez 5 secondes, rebranchez-le.",
                    "Si rien ne change, redémarrez le téléphone avec le micro branché.",
                    "Vérifiez le réglage « Désactiver le routage audio USB » (voir plus bas).",
                ),
                priority = 80,
            )
            audio.isNotEmpty() -> findings += Finding(
                Severity.PROBLEM, "L'appareil USB branché n'a pas d'entrée micro",
                "Le téléphone le voit comme un casque ou un haut-parleur (${audio.first().name}), pas comme un micro.",
                listOf("Vérifiez que c'est le bon récepteur ou le bon câble.", "Si c'est un micro sans fil, mettez le récepteur en mode « téléphone » ou « USB »."),
                priority = 80,
            )
            usb.isNotEmpty() -> findings += Finding(
                Severity.PROBLEM, "L'appareil USB branché n'est pas un micro",
                "Le port voit « ${usb.first().name} », qui n'est pas un appareil audio.",
                listOf("Vérifiez que le micro est branché directement, sans adaptateur de charge."),
                priority = 80,
            )
            else -> findings += Finding(
                Severity.PROBLEM, "Aucun micro détecté sur le port USB-C",
                "Le port USB-C ne voit rien. Les micros analogiques (sans puce audio) ne fonctionnent pas sur ce téléphone.",
                listOf(
                    "Retirez la coque et enfoncez la fiche à fond.",
                    "Nettoyez délicatement le port USB-C (poussière, peluches).",
                    "Testez le micro sur un autre téléphone ou un ordinateur.",
                    "Vérifiez sur la boîte que c'est un micro USB-C numérique (et non « pour téléphones avec DAC »).",
                ),
                priority = 85,
            )
        }
        return usbMic
    }

    private fun checkBluetooth() {
        val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        if (inputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }) {
            findings += Finding(
                Severity.INFO, "Un casque Bluetooth est connecté",
                "Les applications d'appel (WhatsApp, Meet…) peuvent utiliser son micro à la place du micro USB.",
                listOf("Déconnectez le casque Bluetooth pendant vos tests."),
                FixAction("Ouvrir le Bluetooth", SettingsScreens.bluetooth),
                priority = 30,
            )
        }
    }

    private fun checkMicrophoneBlocked() {
        progress("Vérification de l'accès au micro…")
        val builtIn = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC } ?: return
        val result = measureSignal(builtIn) ?: return
        // Le micro interne capte toujours un léger bruit : un silence absolu veut dire qu'il est bloqué.
        if (result.first == 0) {
            findings += Finding(
                Severity.PROBLEM, "L'accès au micro est bloqué sur le téléphone",
                "Android envoie un silence total à toutes les applications : la tuile « Accès au micro » est probablement désactivée.",
                listOf(
                    "Faites glisser le volet de notifications vers le bas, deux fois.",
                    "Touchez la tuile « Accès au micro » pour l'activer.",
                    "Sinon : Paramètres → Confidentialité → Accès au micro.",
                ),
                FixAction("Ouvrir la confidentialité", SettingsScreens.privacy),
                priority = 95,
            )
        } else {
            findings += Finding(Severity.OK, "L'accès au micro est autorisé sur le téléphone")
        }
    }

    private fun checkExternalSignal(usbMic: AudioDeviceInfo) {
        progress("Écoute du micro externe… parlez ou tapotez dessus")
        val result = measureSignal(usbMic) ?: return
        val (peak, routed) = result
        when {
            routed != null && routed.id != usbMic.id -> findings += Finding(
                Severity.WARNING, "Android refuse d'utiliser le micro externe",
                "Même quand on le demande, le système prend « ${routed.productName} ».",
                listOf(
                    "Vérifiez le réglage « Désactiver le routage audio USB » (voir plus bas).",
                    "Débranchez puis rebranchez le micro.",
                    "Redémarrez le téléphone avec le micro branché.",
                ),
                priority = 70,
            )
            peak == 0 -> findings += Finding(
                Severity.PROBLEM, "Le micro externe n'envoie aucun son",
                "Il est bien reconnu, mais le son reçu est un silence total : le problème vient du micro lui-même.",
                listOf(
                    "Allumez l'émetteur (la partie à accrocher au vêtement).",
                    "Vérifiez que l'émetteur et le récepteur sont appairés (voyant fixe, pas clignotant).",
                    "Vérifiez que le micro n'est pas en sourdine (mute) et que sa batterie est chargée.",
                ),
                priority = 75,
            )
            peak < 100 -> findings += Finding(
                Severity.WARNING, "Le micro externe envoie un son très faible",
                "Le micro fonctionne, mais le niveau est presque nul.",
                listOf("Rapprochez le micro de la bouche.", "Montez le gain ou le volume du micro s'il en a un."),
                priority = 40,
            )
            else -> findings += Finding(Severity.OK, "Le micro externe envoie bien du son")
        }
    }

    private fun checkUsbRouting() {
        progress("Lecture des options pour les développeurs…")
        val resolver = context.contentResolver
        val devEnabled = Settings.Global.getInt(resolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        val routingDisabled: Boolean? = readHiddenSetting("usb_audio_automatic_routing_disabled")

        when (routingDisabled) {
            true -> findings += Finding(
                Severity.PROBLEM, "Le routage audio USB est désactivé",
                "Ce réglage caché empêche Android d'utiliser automatiquement le micro USB.",
                listOf(
                    "Touchez « Ouvrir les options développeur ».",
                    "Cherchez « Désactiver le routage audio USB » et désactivez-le.",
                    "Débranchez puis rebranchez le micro.",
                ),
                FixAction("Ouvrir les options développeur", SettingsScreens.developerOptions),
                priority = 85,
            )
            false -> findings += Finding(Severity.OK, "Le routage audio USB est activé")
            null -> findings += Finding(
                Severity.INFO, "Réglage à vérifier vous-même : « Désactiver le routage audio USB »",
                "Android ne me laisse pas lire ce réglage caché. Il doit être désactivé.",
                if (devEnabled) listOf(
                    "Touchez « Ouvrir les options développeur ».",
                    "Cherchez « Désactiver le routage audio USB » : l'interrupteur doit être à gauche (désactivé).",
                ) else listOf(
                    "Les options pour les développeurs ne sont pas activées : c'est bon signe, ce réglage est donc à sa valeur normale.",
                ),
                if (devEnabled) FixAction("Ouvrir les options développeur", SettingsScreens.developerOptions) else null,
                priority = 10,
            )
        }
    }

    private fun readHiddenSetting(name: String): Boolean? {
        val resolver = context.contentResolver
        for (read in listOf<() -> String?>(
            { Settings.Secure.getString(resolver, name) },
            { Settings.Global.getString(resolver, name) },
        )) {
            try {
                val value = read() ?: continue
                return value == "1"
            } catch (e: Exception) {
                // Android 12+ refuse la lecture des réglages cachés aux applications non système.
            }
        }
        return null
    }

    private fun checkOtherAppsPermissions() {
        progress("Vérification des permissions Micro des autres applications…")
        val allowed = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        for ((pkg, name) in knownApps) {
            val info = packageInfo(pkg) ?: continue
            val requestsMic = info.requestedPermissions?.contains(Manifest.permission.RECORD_AUDIO) == true
            if (!requestsMic || !seen.add(name)) continue
            if (pm.checkPermission(Manifest.permission.RECORD_AUDIO, pkg) == PackageManager.PERMISSION_GRANTED) {
                allowed += name
            } else {
                findings += Finding(
                    Severity.WARNING, "$name n'a pas accès au micro",
                    "$name ne peut pas utiliser de micro, ni interne ni externe, tant que vous ne l'autorisez pas.",
                    listOf("Touchez « Ouvrir les autorisations de $name ».", "Touchez « Micro », puis « Autoriser »."),
                    FixAction("Ouvrir les autorisations de $name", SettingsScreens.appPermissions(pkg)),
                    priority = 50,
                )
            }
        }
        if (allowed.isNotEmpty()) {
            findings += Finding(Severity.OK, "Accès au micro autorisé : ${allowed.joinToString(", ")}")
        }
    }

    private fun checkRoutesForOtherApps() {
        progress("Test : quel micro recevront les autres applications…")
        val camera = probeAudioRoute(MediaRecorder.AudioSource.CAMCORDER)
        val standard = probeAudioRoute(MediaRecorder.AudioSource.MIC)
        val calls = probeAudioRoute(MediaRecorder.AudioSource.VOICE_COMMUNICATION)

        fun external(d: AudioDeviceInfo?) = d != null && d.type in USB_INPUT_TYPES
        val openCameraInstalled = packageInfo("net.sourceforge.opencamera") != null

        if (camera != null && !external(camera)) {
            findings += Finding(
                Severity.WARNING, "L'appareil photo et TikTok utiliseront le micro interne",
                "Pour filmer, Android donne le micro interne aux applications, et aucune application ne peut changer ce choix à sa place.",
                listOf(
                    "Filmez avec une application qui permet de choisir le micro : Open Camera (gratuite) ou Blackmagic Camera.",
                    "Dans Open Camera : Réglages → Paramètres vidéo → Source audio → micro externe.",
                ),
                if (openCameraInstalled) FixAction("Ouvrir Open Camera", SettingsScreens.launch(context, "net.sourceforge.opencamera"))
                else FixAction("Installer Open Camera", SettingsScreens.playStore("net.sourceforge.opencamera")),
                priority = 45,
            )
        }
        if (standard != null && !external(standard)) {
            findings += Finding(
                Severity.WARNING, "Le dictaphone et la plupart des applications utiliseront le micro interne",
                "Android ne bascule pas automatiquement sur le micro USB pour l'enregistrement standard.",
                listOf("Débranchez puis rebranchez le micro, puis relancez le diagnostic.", "Vérifiez le réglage « Désactiver le routage audio USB »."),
                priority = 44,
            )
        }
        if (calls != null && !external(calls)) {
            findings += Finding(
                Severity.INFO, "Les appels (WhatsApp, Meet…) utiliseront le micro interne",
                "Pendant un appel, Android choisit le micro selon ses propres règles.",
                listOf("Pendant l'appel, touchez l'icône audio et choisissez l'appareil USB s'il est proposé."),
                priority = 20,
            )
        }
        val ok = listOfNotNull(
            "appareil photo".takeIf { external(camera) },
            "dictaphone".takeIf { external(standard) },
            "appels".takeIf { external(calls) },
        )
        if (ok.isNotEmpty()) {
            findings += Finding(Severity.OK, "Le micro externe sera utilisé pour : ${ok.joinToString(", ")}")
        }
    }

    private fun packageInfo(pkg: String): PackageInfo? = try {
        pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    // ---------------------------------------------------------------- conclusion

    private fun buildReport(): Report {
        progress("Analyse des résultats…")
        val sorted = findings.sortedWith(compareBy<Finding> { it.severity.ordinal }.thenByDescending { it.priority })
        val problems = sorted.filter { it.severity == Severity.PROBLEM }
        val warnings = sorted.filter { it.severity == Severity.WARNING }

        return when {
            problems.isNotEmpty() -> Report(
                Severity.PROBLEM,
                "Cause la plus probable : ${problems.first().title.replaceFirstChar { it.lowercase() }}",
                "J'ai trouvé ${plural(problems.size, "problème")}" +
                    (if (warnings.isNotEmpty()) " et ${plural(warnings.size, "point")} à surveiller" else "") +
                    ". Commencez par le premier : c'est celui qui bloque le plus.",
                sorted,
            )
            warnings.isNotEmpty() -> Report(
                Severity.WARNING,
                "Pas de panne, mais ${plural(warnings.size, "point")} à corriger",
                "Le micro fonctionne. Les points ci-dessous expliquent pourquoi certaines applications ne l'utilisent pas.",
                sorted,
            )
            else -> Report(
                Severity.OK,
                "Tout est en ordre",
                "Le micro externe est reconnu, il envoie du son, et les autres applications peuvent l'utiliser.",
                sorted,
            )
        }
    }

    private fun plural(n: Int, word: String) = "$n $word" + if (n > 1) "s" else ""
}

// ==================================================================== assistant IA en ligne

/** Services d'IA gratuits utilisables sans compte ni clé API, ouverts dans le navigateur interne. */
internal enum class AiService(val label: String, val queryUrl: String) {
    CHATGPT("ChatGPT", "https://chatgpt.com/?q="),
    COPILOT("Copilot", "https://copilot.microsoft.com/?q="),
    PERPLEXITY("Perplexity", "https://www.perplexity.ai/search?q="),
}

/** Prépare la question envoyée à l'IA : le téléphone, les micros, la question et le diagnostic. */
internal object AiPrompt {

    private fun label(type: Int) = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "micro interne"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "micro USB"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "micro jack"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "micro Bluetooth"
        else -> null
    }

    private fun severityLabel(severity: Severity) = when (severity) {
        Severity.PROBLEM -> "PROBLÈME"
        Severity.WARNING -> "À SURVEILLER"
        Severity.INFO -> "INFO"
        Severity.OK -> "OK"
    }

    /** Les faits sur le téléphone et le diagnostic, pour l'IA hors ligne (sans consigne ni question). */
    fun facts(context: Context, report: Report?): String = buildString {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val mics = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .mapNotNull { d -> label(d.type)?.let { "$it (${d.productName})" } }
            .distinct()
        appendLine("Téléphone : ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}.")
        appendLine("Micros vus par Android : " + mics.ifEmpty { listOf("aucun") }.joinToString(", ") + ".")
        if (report == null) {
            append("Diagnostic : pas encore lancé.")
        } else {
            appendLine("Conclusion du diagnostic : ${report.headline}")
            report.findings.forEach { f ->
                append("- [${severityLabel(f.severity)}] ${f.title}")
                if (f.severity != Severity.OK && f.explanation.isNotBlank()) append(" : ${f.explanation}")
                appendLine()
            }
        }
    }.trim()

    /**
     * [compact] = version courte pour l'adresse web (sans les explications) ;
     * la version complète est copiée dans le presse-papiers.
     */
    fun build(context: Context, report: Report?, question: String, compact: Boolean): String = buildString {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val mics = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .mapNotNull { d -> label(d.type)?.let { "$it (${d.productName})" } }
            .distinct()

        appendLine("Tu es un expert en audio et en smartphones Android. Aide-moi à faire fonctionner mon micro externe.")
        appendLine()
        appendLine("Mon téléphone : ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}.")
        appendLine("Micros vus par Android : " + mics.ifEmpty { listOf("aucun") }.joinToString(", ") + ".")
        appendLine("Mon problème : " + question.ifBlank { "mon micro externe USB-C ne fonctionne pas correctement." })

        if (report != null) {
            appendLine()
            appendLine("Résultats du diagnostic automatique de mon application :")
            appendLine("Conclusion : ${report.headline}")
            report.findings
                .filter { !compact || it.severity != Severity.OK }
                .forEach { f ->
                    append("- [${severityLabel(f.severity)}] ${f.title}")
                    if (!compact && f.explanation.isNotBlank()) append(" : ${f.explanation}")
                    appendLine()
                }
        }
        appendLine()
        append("Explique-moi simplement, en français, la cause la plus probable et les étapes à suivre sur ce téléphone. " +
            "Si tu as besoin d'une information, pose-moi une question.")
    }
}
