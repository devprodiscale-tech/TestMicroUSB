package com.testmicro.usb

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import java.io.Closeable
import java.io.File

// ==================================================================== modèles disponibles

/**
 * Modèles gratuits (licence Apache 2.0), téléchargeables sans compte depuis Hugging Face,
 * au format « .task » lu par MediaPipe. [maxTokens] = taille de mémoire de conversation du fichier.
 */
internal enum class LocalModel(
    val label: String,
    val detail: String,
    val sizeLabel: String,
    val fileName: String,
    val url: String,
    val maxTokens: Int,
) {
    QWEN_1_5B(
        "Qwen 2.5 · 1,5 milliard",
        "Recommandé : meilleures réponses en français.",
        "1,6 Go",
        "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task",
        "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/" +
            "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task",
        4096,
    ),
    QWEN_0_5B(
        "Qwen 2.5 · 0,5 milliard",
        "Léger et rapide, mais réponses moins précises.",
        "550 Mo",
        "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
        "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/" +
            "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
        1280,
    ),
}

/** Un modèle présent sur le téléphone. */
internal data class InstalledModel(val name: String, val file: File, val maxTokens: Int)

// ==================================================================== stockage et téléchargement

/**
 * Les modèles sont rangés dans le dossier privé de l'application (aucune permission de stockage
 * nécessaire ; supprimés avec l'application).
 */
internal class ModelStore(private val context: Context) {

    private val prefs = context.getSharedPreferences("ia_locale", Context.MODE_PRIVATE)
    private val downloads = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    val folder: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "modeles").apply { mkdirs() }

    private fun finalFile(model: LocalModel) = File(folder, model.fileName)
    private fun partFile(model: LocalModel) = File(folder, model.fileName + ".telechargement")
    val importedFile get() = File(folder, IMPORTED_NAME)

    /** Le modèle à utiliser : le dernier choisi s'il est présent, sinon le premier trouvé. */
    fun installed(): InstalledModel? {
        val preferred = prefs.getString(KEY_CHOSEN, null)
        val candidates = LocalModel.values()
            .filter { finalFile(it).length() > 0 }
            .map { InstalledModel(it.label, finalFile(it), it.maxTokens) } +
            listOfNotNull(importedFile.takeIf { it.length() > 0 }
                ?.let { InstalledModel("Modèle importé", it, IMPORTED_MAX_TOKENS) })
        return candidates.firstOrNull { it.file.name == preferred } ?: candidates.firstOrNull()
    }

    fun choose(file: File) = prefs.edit().putString(KEY_CHOSEN, file.name).apply()

    fun delete(model: InstalledModel) {
        model.file.delete()
        prefs.edit().remove(KEY_CHOSEN).apply()
    }

    // ---- téléchargement par le gestionnaire de téléchargements d'Android
    // (continue en arrière-plan, reprend après une coupure, notification visible)

    fun startDownload(model: LocalModel) {
        cancelDownload()
        partFile(model).delete()
        val request = DownloadManager.Request(Uri.parse(model.url))
            .setTitle("Test Micro USB : ${model.label}")
            .setDescription("IA hors ligne · ${model.sizeLabel}")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(true)
            .setDestinationUri(Uri.fromFile(partFile(model)))
        val id = downloads.enqueue(request)
        prefs.edit().putLong(KEY_DOWNLOAD_ID, id).putString(KEY_DOWNLOAD_MODEL, model.name).apply()
    }

    fun cancelDownload() {
        val id = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        if (id != -1L) downloads.remove(id)
        downloadingModel()?.let { partFile(it).delete() }
        prefs.edit().remove(KEY_DOWNLOAD_ID).remove(KEY_DOWNLOAD_MODEL).apply()
    }

    private fun downloadingModel(): LocalModel? =
        prefs.getString(KEY_DOWNLOAD_MODEL, null)?.let { name -> LocalModel.values().firstOrNull { it.name == name } }

    sealed class DownloadState {
        object None : DownloadState()
        data class Running(val model: LocalModel, val done: Long, val total: Long) : DownloadState()
        data class Failed(val model: LocalModel, val reason: Int) : DownloadState()
        data class Finished(val model: LocalModel) : DownloadState()
    }

    /** État du téléchargement en cours ; à la fin, renomme le fichier pour le rendre utilisable. */
    fun downloadState(): DownloadState {
        val id = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        val model = downloadingModel()
        if (id == -1L || model == null) return DownloadState.None
        downloads.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (c == null || !c.moveToFirst()) {
                prefs.edit().remove(KEY_DOWNLOAD_ID).remove(KEY_DOWNLOAD_MODEL).apply()
                return DownloadState.Failed(model, -1)
            }
            val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            return when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    prefs.edit().remove(KEY_DOWNLOAD_ID).remove(KEY_DOWNLOAD_MODEL).apply()
                    val target = finalFile(model)
                    target.delete()
                    if (partFile(model).renameTo(target)) {
                        choose(target)
                        DownloadState.Finished(model)
                    } else DownloadState.Failed(model, -2)
                }
                DownloadManager.STATUS_FAILED -> {
                    val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                    downloads.remove(id)
                    prefs.edit().remove(KEY_DOWNLOAD_ID).remove(KEY_DOWNLOAD_MODEL).apply()
                    DownloadState.Failed(model, reason)
                }
                else -> DownloadState.Running(model, done, total)
            }
        }
    }

    /** Copie un fichier .task choisi par l'utilisateur (déjà téléchargé sur un ordinateur, par ex.). */
    fun import(uri: Uri, onProgress: (Long) -> Unit): Boolean {
        val tmp = File(folder, "$IMPORTED_NAME.copie")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 20)
                    var copied = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        copied += n
                        onProgress(copied)
                    }
                }
            } ?: return false
            importedFile.delete()
            val ok = tmp.renameTo(importedFile)
            if (ok) choose(importedFile)
            ok
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    fun freeSpace(): Long = folder.usableSpace

    companion object {
        private const val KEY_CHOSEN = "modele_choisi"
        private const val KEY_DOWNLOAD_ID = "telechargement_id"
        private const val KEY_DOWNLOAD_MODEL = "telechargement_modele"
        private const val IMPORTED_NAME = "modele_importe.task"
        /** Valeur prudente : tous les fichiers .task de litert-community acceptent au moins 1 280. */
        private const val IMPORTED_MAX_TOKENS = 1280
    }
}

// ==================================================================== moteur

/** Le modèle chargé en mémoire. À créer hors du fil principal (10 à 30 s), puis à fermer. */
internal class LocalLlm(context: Context, val model: InstalledModel) : Closeable {

    private val llm: LlmInference = LlmInference.createFromOptions(
        context,
        LlmInference.LlmInferenceOptions.builder()
            .setModelPath(model.file.absolutePath)
            .setMaxTokens(model.maxTokens)
            .setMaxTopK(40)
            .build(),
    )

    /** Génère une réponse morceau par morceau ; [onChunk] reçoit chaque nouveau morceau de texte. */
    fun generate(prompt: String, onChunk: (chunk: String, done: Boolean) -> Unit) {
        llm.generateResponseAsync(prompt) { partial, done -> onChunk(partial ?: "", done) }
    }

    override fun close() = llm.close()
}

// ==================================================================== conversation

/** Construit la consigne et l'historique dans le format de discussion de Qwen (ChatML). */
internal class LocalConversation(private val facts: String, private val maxTokens: Int) {

    data class Turn(val fromUser: Boolean, val text: String)

    val turns = mutableListOf<Turn>()

    private val system = """
Tu es l'assistant de l'application « Test Micro USB ». Tu aides une personne à faire fonctionner un micro externe USB-C sur son téléphone Android.
Réponds toujours en français, simplement, en 3 à 8 phrases ou en étapes numérotées. N'invente pas de menu : si tu n'es pas sûr, dis-le.

Ce que tu sais :
- Sur Xiaomi (MIUI/HyperOS) il n'y a pas d'interrupteur OTG : l'USB-C accepte les micros directement.
- Un micro USB-C numérique est reconnu comme « USB Audio ». Un micro analogique (prévu pour une prise jack) ne marche pas sans adaptateur DAC.
- Les micros sans fil ont un émetteur et un récepteur : il faut les allumer, les appairer, vérifier la sourdine et la batterie.
- Options pour les développeurs (À propos du téléphone → toucher 7 fois « Version de MIUI ») : le réglage « Désactiver le routage audio USB » doit être désactivé.
- Android 12+ : la tuile « Accès au micro » des réglages rapides peut couper tous les micros.
- Chaque application a besoin de la permission Micro (Paramètres → Applications → l'application → Autorisations). Sur MIUI, l'application Sécurité peut aussi la bloquer.
- L'appareil photo Xiaomi, TikTok et Instagram choisissent souvent le micro interne même quand un micro USB est branché. Solution : filmer avec Open Camera (Réglages → Paramètres vidéo → Source audio → micro externe) ou Blackmagic Camera, puis importer la vidéo.
- Les appels et WhatsApp utilisent en général le micro USB s'il est branché avant l'appel.
- Un casque Bluetooth connecté peut prendre la place du micro USB : le déconnecter.
- Une application ne peut pas forcer les autres applications à utiliser un micro ; seul le choix de l'application ou du système compte.

Situation actuelle de la personne :
$facts
""".trim()

    private fun block(role: String, text: String) = "<|im_start|>$role\n$text<|im_end|>\n"

    /** Le texte complet à envoyer au modèle ; supprime les plus vieux échanges si la mémoire déborde. */
    fun prompt(): String {
        // Estimation prudente : ~3 caractères par jeton en français ; on garde de la place pour la réponse.
        val budgetChars = (maxTokens - RESERVED_FOR_ANSWER).coerceAtLeast(300) * 3
        val head = block("system", system)
        val history = turns.map { block(if (it.fromUser) "user" else "assistant", it.text) }.toMutableList()
        val tail = "<|im_start|>assistant\n"
        while (history.size > 1 && head.length + history.sumOf { it.length } + tail.length > budgetChars) {
            history.removeAt(0)
        }
        val shortHead = if (head.length + history.sumOf { it.length } > budgetChars) {
            head.take((budgetChars - history.sumOf { it.length }).coerceAtLeast(600)) + "<|im_end|>\n"
        } else head
        return shortHead + history.joinToString("") + tail
    }

    companion object {
        private const val RESERVED_FOR_ANSWER = 500

        /** Retire les balises techniques que certains modèles laissent dans la réponse. */
        fun clean(text: String) = text
            .replace("<|im_end|>", "")
            .replace("<|im_start|>assistant", "")
            .replace("<|endoftext|>", "")
            .trimStart()
    }
}
