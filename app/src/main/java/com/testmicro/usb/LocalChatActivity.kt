package com.testmicro.usb

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

// Palette dorée (#DECD75)
private val L_BG = Color.parseColor("#F6F1DA")
private val L_CARD = Color.parseColor("#FCFAF0")
private val L_CHASSIS = Color.parseColor("#ECE3BE")
private val L_STROKE = Color.parseColor("#E6DBB0")
private val L_MUTED = Color.parseColor("#D9CDA0")
private val L_ACCENT = Color.parseColor("#7A6418")
private val L_TEAL = Color.parseColor("#2F9A85")
private val L_TEXT = Color.parseColor("#2E2608")
private val L_TEXT_2 = Color.parseColor("#76683A")
private val L_RED = Color.parseColor("#D8402B")

/**
 * Discussion avec une IA qui tourne entièrement dans le téléphone (MediaPipe + modèle Qwen).
 * Gratuit, sans compte, sans clé ; Internet n'est utile qu'une fois, pour télécharger le modèle.
 */
class LocalChatActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var store: ModelStore
    private lateinit var content: LinearLayout
    private lateinit var subtitle: TextView
    private lateinit var menuButton: TextView

    private var facts = ""
    @Volatile private var llm: LocalLlm? = null
    private var conversation: LocalConversation? = null
    @Volatile private var generating = false
    private var closed = false

    // Éléments de l'écran de discussion
    private var messages: LinearLayout? = null
    private var scroll: ScrollView? = null
    private var input: EditText? = null
    private var sendButton: TextView? = null

    private val pollDownload = object : Runnable {
        override fun run() {
            if (closed) return
            refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ModelStore(applicationContext)
        facts = intent.getStringExtra(EXTRA_FACTS).orEmpty().ifBlank { "Diagnostic : pas encore lancé." }

        window.statusBarColor = L_BG
        window.navigationBarColor = L_BG
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(10), dp(8))
            addView(label("‹", 26f, L_TEXT).apply {
                gravity = Gravity.CENTER
                contentDescription = "Retour"
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("IA du téléphone", 17f, L_TEXT, bold = true))
                subtitle = label("Hors ligne · gratuite · privée", 12f, L_TEXT_2)
                addView(subtitle)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            menuButton = label("⋮", 22f, L_TEXT).apply {
                gravity = Gravity.CENTER
                contentDescription = "Options"
                visibility = View.GONE
                setOnClickListener { showMenu() }
            }
            addView(menuButton, LinearLayout.LayoutParams(dp(40), dp(44)))
        }

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(L_BG)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (llm == null) refresh()
    }

    override fun onDestroy() {
        closed = true
        handler.removeCallbacksAndMessages(null)
        val toClose = llm
        llm = null
        // Fermer pendant une génération peut planter le moteur : on attend la fin en arrière-plan.
        Thread {
            while (generating) Thread.sleep(100)
            try { toClose?.close() } catch (e: Exception) { }
        }.start()
        super.onDestroy()
    }

    // ==================================================================== états

    /** Choisit l'écran à afficher : téléchargement, choix du modèle, chargement ou discussion. */
    private fun refresh() {
        handler.removeCallbacks(pollDownload)
        if (llm != null) return
        when (val state = store.downloadState()) {
            is ModelStore.DownloadState.Running -> {
                showDownloading(state)
                handler.postDelayed(pollDownload, 700)
                return
            }
            is ModelStore.DownloadState.Failed -> {
                showSetup(error = "Le téléchargement a échoué (code ${state.reason}). Vérifiez la connexion et " +
                    "l'espace libre, puis réessayez.")
                return
            }
            else -> Unit
        }
        val installed = store.installed()
        if (installed == null) showSetup(null) else loadModel(installed)
    }

    private fun showSetup(error: String?) {
        menuButton.visibility = View.GONE
        subtitle.text = "Hors ligne · gratuite · privée"
        val body = column(
            card(
                label("Une vraie IA, dans votre téléphone", 17f, L_TEXT, bold = true),
                label("Elle répond à vos questions sur le micro sans Internet, sans compte et sans payer. " +
                    "Rien ne quitte le téléphone. Il faut d'abord télécharger le modèle une seule fois " +
                    "(de préférence en Wi-Fi).", 13.5f, L_TEXT_2).apply { setPadding(0, dp(6), 0, 0) },
            ),
        )
        if (error != null) {
            body.addView(label(error, 13f, L_RED).apply {
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = rounded(Color.parseColor("#FBEDE6"), 14f, L_RED)
            }, matchWrap(top = 10))
        }
        val free = store.freeSpace() / 1_000_000_000.0
        LocalModel.values().forEach { model ->
            body.addView(card(
                row(
                    column(
                        label(model.label, 15f, L_TEXT, bold = true),
                        label(model.detail, 12.5f, L_TEXT_2),
                        label("Taille : ${model.sizeLabel}", 12.5f, L_TEXT_2),
                    ),
                    button("Télécharger", L_ACCENT) { confirmDownload(model) },
                ),
            ), matchWrap(top = 10))
        }
        body.addView(label("Espace libre : %.1f Go".format(free), 12f, L_TEXT_2).apply {
            setPadding(dp(4), dp(10), 0, 0)
        })
        body.addView(outlineButton("Importer un fichier .task déjà téléchargé") { pickFile() }, matchWrap(top = 12))
        setBody(body)
    }

    private fun confirmDownload(model: LocalModel) {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Télécharger ${model.label} ?")
            .setMessage("Le fichier fait ${model.sizeLabel}. Il est gratuit (licence Apache 2.0) et vient de " +
                "Hugging Face. Utilisez le Wi-Fi si vos données mobiles sont limitées. Le téléchargement " +
                "continue même si vous quittez cet écran.")
            .setPositiveButton("Télécharger") { _, _ ->
                try {
                    store.startDownload(model)
                } catch (e: Exception) {
                    showSetup("Impossible de lancer le téléchargement : ${e.message}")
                    return@setPositiveButton
                }
                refresh()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun showDownloading(state: ModelStore.DownloadState.Running) {
        val percent = if (state.total > 0) (state.done * 100 / state.total).toInt() else 0
        val doneMo = state.done / 1_000_000
        val totalLabel = if (state.total > 0) "${state.total / 1_000_000} Mo" else state.model.sizeLabel
        setBody(column(card(
            label("Téléchargement de l'IA…", 16f, L_TEXT, bold = true),
            label(state.model.label, 13f, L_TEXT_2),
            ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = percent
                isIndeterminate = state.total <= 0
                progressTintList = ColorStateList.valueOf(L_TEAL)
            }.also { it.layoutParams = matchWrap(top = 12) },
            label("$doneMo Mo sur $totalLabel · $percent %", 13f, L_TEXT).apply { setPadding(0, dp(6), 0, 0) },
            label("Vous pouvez quitter cet écran : le téléchargement continue. Le téléphone affiche une " +
                "notification.", 12.5f, L_TEXT_2).apply { setPadding(0, dp(8), 0, 0) },
            outlineButton("Annuler le téléchargement") {
                store.cancelDownload()
                refresh()
            }.also { it.layoutParams = matchWrap(top = 12) },
        )))
    }

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        try {
            startActivityForResult(intent, REQUEST_IMPORT)
        } catch (e: Exception) {
            showSetup("Aucun gestionnaire de fichiers disponible.")
        }
    }

    @Deprecated("API simple sans dépendance AndroidX.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode != REQUEST_IMPORT || resultCode != RESULT_OK || uri == null) return
        val status = label("Copie du fichier…", 14f, L_TEXT)
        setBody(column(card(label("Importation", 16f, L_TEXT, bold = true), status)))
        Thread {
            val ok = store.import(uri) { copied ->
                handler.post { status.text = "Copie du fichier… ${copied / 1_000_000} Mo" }
            }
            handler.post {
                if (closed) return@post
                if (ok) refresh() else showSetup("Le fichier n'a pas pu être copié.")
            }
        }.start()
    }

    private fun loadModel(model: InstalledModel) {
        menuButton.visibility = View.GONE
        subtitle.text = model.name
        setBody(column(card(
            row(
                ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
                    indeterminateTintList = ColorStateList.valueOf(L_TEAL)
                },
                label("Démarrage de l'IA…", 15f, L_TEXT, bold = true).apply { setPadding(dp(10), 0, 0, 0) },
            ),
            label("Le modèle se charge en mémoire. Comptez 10 à 30 secondes la première fois.", 13f, L_TEXT_2)
                .apply { setPadding(0, dp(8), 0, 0) },
        )))
        Thread {
            val loaded = try {
                LocalLlm(applicationContext, model)
            } catch (e: Throwable) {
                handler.post {
                    if (closed) return@post
                    showBroken(model, e.message ?: e.javaClass.simpleName)
                }
                return@Thread
            }
            handler.post {
                if (closed) { loaded.close(); return@post }
                llm = loaded
                conversation = LocalConversation(facts, model.maxTokens)
                showChat()
            }
        }.start()
    }

    private fun showBroken(model: InstalledModel, reason: String) {
        menuButton.visibility = View.VISIBLE
        setBody(column(card(
            label("L'IA n'a pas pu démarrer", 16f, L_RED, bold = true),
            label("Le fichier est peut-être incomplet ou d'un format non pris en charge. Détail : $reason",
                13f, L_TEXT_2).apply { setPadding(0, dp(6), 0, 0) },
            button("Supprimer ce modèle et recommencer", L_ACCENT) {
                store.delete(model)
                refresh()
            }.also { it.layoutParams = matchWrap(top = 12) },
        )))
    }

    // ==================================================================== discussion

    private fun showChat() {
        menuButton.visibility = View.VISIBLE
        subtitle.text = "${llm?.model?.name} · hors ligne"

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(12))
        }
        messages = list
        val scrollView = ScrollView(this).apply { addView(list) }
        scroll = scrollView

        addBubble(fromUser = false, text = "Bonjour ! Je suis l'IA de votre téléphone. Je connais le résultat de " +
            "votre dernier diagnostic. Posez-moi votre question sur le micro.")

        val suggestions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(4), dp(12), dp(4))
            listOf(
                "Que dois-je faire en premier ?",
                "Pourquoi le son ne passe pas ?",
                "Comment utiliser le micro sur TikTok ?",
                "Mon micro est-il compatible ?",
            ).forEach { q ->
                addView(label(q, 12.5f, L_ACCENT, bold = true).apply {
                    setPadding(dp(12), dp(7), dp(12), dp(7))
                    background = ripple(rounded(L_CARD, 18f, L_ACCENT))
                    setOnClickListener { send(q) }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = dp(8) })
            }
        }
        val suggestionScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(suggestions)
        }

        val field = EditText(this).apply {
            hint = "Votre question…"
            setHintTextColor(L_TEXT_2)
            setTextColor(L_TEXT)
            textSize = 15f
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = rounded(L_CARD, 22f, L_MUTED)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        input = field
        val send = label("➤", 18f, L_CARD).apply {
            gravity = Gravity.CENTER
            contentDescription = "Envoyer"
            background = ripple(oval(L_ACCENT))
            setOnClickListener { send(field.text.toString()) }
        }
        sendButton = send

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(12), dp(6), dp(12), dp(10))
            addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(send, LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginStart = dp(8) })
        }

        content.removeAllViews()
        content.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(suggestionScroll)
        content.addView(inputRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun send(raw: String) {
        val question = raw.trim()
        val engine = llm ?: return
        val chat = conversation ?: return
        if (question.isEmpty() || generating) return
        input?.setText("")
        addBubble(fromUser = true, text = question)
        chat.turns += LocalConversation.Turn(fromUser = true, text = question)

        val answerView = addBubble(fromUser = false, text = "…")
        setGenerating(true)
        val answer = StringBuilder()
        try {
            engine.generate(chat.prompt()) { chunk, done ->
                // Signalé tout de suite (et pas via handler) pour que onDestroy puisse fermer le moteur.
                if (done) generating = false
                handler.post {
                    answer.append(chunk)
                    val shown = LocalConversation.clean(answer.toString())
                    answerView.text = if (shown.isBlank() && !done) "…" else shown
                    scrollToEnd()
                    if (done) {
                        chat.turns += LocalConversation.Turn(fromUser = false, text = shown)
                        setGenerating(false)
                    }
                }
            }
        } catch (e: Exception) {
            answerView.text = "Je n'ai pas pu répondre (${e.message}). Réessayez avec une question plus courte."
            chat.turns.removeAt(chat.turns.lastIndex)
            setGenerating(false)
        }
    }

    private fun setGenerating(value: Boolean) {
        generating = value
        sendButton?.apply {
            isEnabled = !value
            alpha = if (value) 0.4f else 1f
        }
        subtitle.text = if (value) "Réfléchit…" else "${llm?.model?.name} · hors ligne"
    }

    private fun addBubble(fromUser: Boolean, text: String): TextView {
        val bubble = label(text, 14.5f, if (fromUser) L_CARD else L_TEXT).apply {
            setTextIsSelectable(!fromUser)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setLineSpacing(0f, 1.15f)
            background = if (fromUser) rounded(L_ACCENT, 18f) else rounded(L_CARD, 18f, L_STROKE)
        }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (fromUser) Gravity.END else Gravity.START
            if (!fromUser) {
                addView(label("✦", 13f, L_CARD).apply {
                    gravity = Gravity.CENTER
                    background = oval(L_TEAL)
                }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(8); topMargin = dp(2) })
            }
            addView(bubble, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { if (fromUser) marginStart = dp(48) else marginEnd = dp(24) })
        }
        messages?.addView(wrapper, matchWrap(top = 10))
        scrollToEnd()
        return bubble
    }

    private fun scrollToEnd() {
        scroll?.post { scroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun showMenu() {
        val model = store.installed() ?: return
        val options = arrayOf("Nouvelle conversation", "Changer de modèle / supprimer « ${model.name} »")
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> if (!generating) {
                        conversation = LocalConversation(facts, model.maxTokens)
                        showChat()
                    }
                    1 -> confirmDelete(model)
                }
            }
            .show()
    }

    private fun confirmDelete(model: InstalledModel) {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setTitle("Supprimer le modèle ?")
            .setMessage("« ${model.name} » sera effacé du téléphone (${model.file.length() / 1_000_000} Mo libérés). " +
                "Vous pourrez le télécharger à nouveau.")
            .setPositiveButton("Supprimer") { _, _ ->
                if (generating) return@setPositiveButton
                val old = llm
                llm = null
                conversation = null
                Thread { try { old?.close() } catch (e: Exception) { } }.start()
                store.delete(model)
                refresh()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    // ==================================================================== petits outils d'interface

    private fun setBody(view: View) {
        content.removeAllViews()
        content.addView(ScrollView(this).apply {
            addView(view)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun matchWrap(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun rounded(color: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius * resources.displayMetrics.density
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun ripple(drawable: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), drawable, null)

    private fun column(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(8), dp(14), dp(16))
        views.forEach { v ->
            if (v.layoutParams == null) addView(v, matchWrap()) else addView(v)
        }
    }

    private fun card(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(16))
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(L_CARD, Color.parseColor("#F8F3E0"))).apply {
            cornerRadius = 20 * resources.displayMetrics.density
            setStroke(dp(1), L_STROKE)
        }
        views.forEach { v ->
            if (v.layoutParams == null) addView(v, matchWrap()) else addView(v)
        }
    }.also { it.layoutParams = matchWrap(top = 10) }

    private fun row(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        views.forEachIndexed { i, v ->
            if (i == 0 && views.size > 1 && v is LinearLayout) {
                addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            } else addView(v)
        }
    }.also { r ->
        // une colonne interne ne doit pas garder le retrait de column()
        (0 until r.childCount).map { r.getChildAt(it) }.filterIsInstance<LinearLayout>()
            .forEach { it.setPadding(0, 0, dp(10), 0) }
    }

    private fun button(text: String, color: Int, onClick: () -> Unit) = label(text, 13.5f, L_CARD, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(9), dp(14), dp(9))
        background = ripple(rounded(color, 20f))
        setOnClickListener { onClick() }
    }

    private fun outlineButton(text: String, onClick: () -> Unit) = label(text, 13.5f, L_ACCENT, bold = true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = ripple(GradientDrawable().apply {
            setColor(L_CARD)
            cornerRadius = 20 * resources.displayMetrics.density
            setStroke(dp(2), L_ACCENT)
        })
        setOnClickListener { onClick() }
    }

    companion object {
        private const val EXTRA_FACTS = "faits"
        private const val REQUEST_IMPORT = 41

        internal fun intent(context: Context, facts: String): Intent =
            Intent(context, LocalChatActivity::class.java).putExtra(EXTRA_FACTS, facts)
    }
}
