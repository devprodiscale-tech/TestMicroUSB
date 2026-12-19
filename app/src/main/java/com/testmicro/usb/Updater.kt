package com.testmicro.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Une version publiée sur GitHub (onglet « Releases »). */
internal data class AppRelease(
    val versionCode: Int,
    val versionName: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
)

/**
 * Mises à jour automatiques depuis les Releases GitHub du projet.
 * Chaque push sur « main » fait compiler un APK par GitHub Actions et publie une Release « v1.<code> ».
 * L'application la détecte, la télécharge et demande à Android de l'installer (un toucher sur « Installer »).
 */
internal object Updater {

    private const val REPO = "devprodiscale-tech/TestMicroUSB"
    private const val APK_NAME = "TestMicroUSB.apk"
    private val TAG = Regex("""^v1\.(\d+)$""")

    fun currentVersionCode(context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    fun currentVersionName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"

    /** Interroge GitHub (sans compte). Renvoie la nouvelle version, ou null s'il n'y en a pas. À appeler hors du fil principal. */
    fun findUpdate(context: Context): AppRelease? {
        val connection = (URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "TestMicroUSB-Android")
        }
        try {
            if (connection.responseCode != 200) return null
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name")
            val code = TAG.find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            if (code <= currentVersionCode(context)) return null
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.optString("name") == APK_NAME) {
                    return AppRelease(
                        versionCode = code,
                        versionName = tag.removePrefix("v"),
                        notes = json.optString("body").lineSequence()
                            .map { it.trim().removePrefix("- ").removePrefix("* ") }
                            .filter { it.isNotBlank() && !it.startsWith("#") }
                            .take(4).joinToString("\n"),
                        apkUrl = asset.getString("browser_download_url"),
                        apkSize = asset.optLong("size"),
                    )
                }
            }
            return null
        } finally {
            connection.disconnect()
        }
    }

    /** Android exige que l'utilisateur autorise une fois cette application à installer des mises à jour. */
    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * Télécharge l'APK directement dans l'installateur d'Android, puis lance l'installation.
     * [onProgress] reçoit un pourcentage (0-100). À appeler hors du fil principal ; lève une exception en cas d'échec.
     */
    fun downloadAndInstall(context: Context, release: AppRelease, onProgress: (Int) -> Unit) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (release.apkSize > 0) setSize(release.apkSize)
        }
        val sessionId = installer.createSession(params)
        val session = installer.openSession(sessionId)
        try {
            val connection = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "TestMicroUSB-Android")
            }
            try {
                val total = connection.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
                connection.inputStream.use { input ->
                    session.openWrite(APK_NAME, 0, total.coerceAtLeast(-1)).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        var done = 0L
                        var lastPercent = -1
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            done += n
                            val percent = if (total > 0) (done * 100 / total).toInt() else 0
                            if (percent != lastPercent) { lastPercent = percent; onProgress(percent) }
                        }
                        session.fsync(output)
                    }
                }
            } finally {
                connection.disconnect()
            }
            val callback = PendingIntent.getBroadcast(
                context, sessionId,
                Intent(context, InstallResultReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(callback.intentSender)
            session.close()
        } catch (e: Exception) {
            session.abandon()
            throw e
        }
    }
}

/** Reçoit la réponse de l'installateur : affiche l'écran « Installer » d'Android, ou l'erreur. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // l'application redémarre dans sa nouvelle version
            PackageInstaller.STATUS_FAILURE_ABORTED -> Unit // l'utilisateur a annulé
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                Toast.makeText(context, "Mise à jour impossible : désinstallez l'ancienne version de test, " +
                    "puis installez la dernière depuis testmicrousb.vercel.app.", Toast.LENGTH_LONG).show()
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "erreur inconnue"
                Toast.makeText(context, "Mise à jour échouée : $message", Toast.LENGTH_LONG).show()
            }
        }
    }
}
