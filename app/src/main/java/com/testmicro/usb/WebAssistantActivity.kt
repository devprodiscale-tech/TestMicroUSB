package com.testmicro.usb

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast

// Couleurs de la palette dorée (#DECD75)
private val W_BG = Color.parseColor("#F6F1DA")
private val W_CREAM = Color.parseColor("#FCFAF0")
private val W_HINT_BG = Color.parseColor("#F3EAC0")
private val W_STROKE = Color.parseColor("#E6DBB0")
private val W_ACCENT = Color.parseColor("#7A6418")
private val W_TEAL = Color.parseColor("#2F9A85")
private val W_TEXT = Color.parseColor("#2E2608")
private val W_TEXT_2 = Color.parseColor("#76683A")

/**
 * Navigateur interne qui ouvre une IA gratuite (ChatGPT, Copilot, Perplexity) avec la question
 * déjà préparée. Aucune clé API : c'est le site public du service, utilisable sans compte.
 */
class WebAssistantActivity : Activity() {

    private lateinit var webView: WebView
    private var prompt = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL) ?: run { finish(); return }
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Assistant IA"
        prompt = intent.getStringExtra(EXTRA_PROMPT).orEmpty()

        window.statusBarColor = W_BG
        window.navigationBarColor = W_BG
        window.decorView.systemUiVisibility = // icônes sombres sur fond clair
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        if (savedInstanceState == null) copyPrompt(showToast = false)

        // ---- Barre du haut
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
            setBackgroundColor(W_BG)
            addView(label("✕", 20f, W_TEXT).apply {
                gravity = Gravity.CENTER
                contentDescription = "Fermer"
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 17f, W_TEXT, bold = true))
                addView(label("Assistant IA en ligne · gratuit, sans compte", 12f, W_TEXT_2))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(label("⧉  Copier", 13f, W_CREAM, bold = true).apply {
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = GradientDrawable().apply { setColor(W_ACCENT); cornerRadius = dp(18).toFloat() }
                setOnClickListener { copyPrompt(showToast = true) }
            })
        }

        // ---- Chargement
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(W_TEAL)
        }

        // ---- Conseil
        val hint = label(
            "Votre question et le diagnostic sont déjà copiés. S'ils n'apparaissent pas dans la zone de saisie : " +
                "appui long dans la zone → Coller, puis Envoyer.   ✕",
            12.5f, W_TEXT,
        ).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply { setColor(W_HINT_BG); setStroke(dp(1), W_STROKE) }
            setOnClickListener { visibility = View.GONE }
        }

        // ---- Page de l'IA
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.setSupportMultipleWindows(false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val target = request.url
                    if (target.scheme == "http" || target.scheme == "https") return false
                    // Liens vers une autre application (intent://, market://…) : on les ouvre à l'extérieur.
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, target))
                    } catch (e: Exception) {
                        // aucune application pour ce lien
                    }
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    progress.progress = newProgress
                    progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                }
            }
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(W_BG)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))
            addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })

        if (savedInstanceState == null) webView.loadUrl(url) else webView.restoreState(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    @Deprecated("Retour dans l'historique de la page avant de fermer l'écran.")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    private fun copyPrompt(showToast: Boolean) {
        if (prompt.isBlank()) return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Question pour l'IA", prompt))
        if (showToast) Toast.makeText(this, "Question copiée", Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PROMPT = "prompt"

        /**
         * [fullPrompt] est copié dans le presse-papiers ; [shortPrompt] est placé dans l'adresse
         * pour pré-remplir la question quand le service le permet.
         */
        internal fun intent(context: Context, service: AiService, fullPrompt: String, shortPrompt: String): Intent =
            Intent(context, WebAssistantActivity::class.java)
                .putExtra(EXTRA_URL, service.queryUrl + Uri.encode(shortPrompt))
                .putExtra(EXTRA_TITLE, service.label)
                .putExtra(EXTRA_PROMPT, fullPrompt)
    }
}
