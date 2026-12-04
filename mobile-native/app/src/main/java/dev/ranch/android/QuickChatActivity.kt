package dev.ranch.android

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * H6.6 — Quick chat: the ask-class companion to the 📞 voice call.
 *
 * One question → mule `POST /api/v1/ask` → the forge MESSAGE ROUTER
 * picks the project (laya fast lane → LLM classifier) and answers
 * with a single tool-less completion on that project's model. No
 * session is created, no agent turn runs — it is the "simple
 * question" path, instant and disposable.
 *
 * 👍/👎 posts `POST /api/v1/ask/confirm` — the SAME routing-decision
 * confirm door the voice label harvest uses, so every judgment here
 * is laya fit-corpus data (docs/ROUTING.md). Wrong project? Thumbs
 * it down; that is the training loop.
 *
 * The phone never learns the forge URL/key: mule resolves them from
 * the router-mode voice_call step. Base/key resolution mirrors
 * CallActivity (cloud gateway vs direct mule prefs).
 */
class QuickChatActivity : Activity() {

    private val exec = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var answer: TextView
    private lateinit var via: TextView
    private lateinit var goodBtn: Button
    private lateinit var badBtn: TextView
    private var decisionId: String? = null
    private var busy = false

    private val app get() = application as App
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = 0xFF101418.toInt()
        val fg = 0xFFE5E5E5.toInt()
        val mut = 0xFF9AA0A6.toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(dark)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(Button(this).apply { text = "←"; setOnClickListener { finish() } })
        bar.addView(TextView(this).apply {
            text = "⚡ Quick chat"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(fg); gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        root.addView(bar)

        status = TextView(this).apply {
            text = "Ask a simple question — the router answers from the right project. No conversation is created."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(mut); setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(status)

        input = EditText(this).apply {
            hint = "e.g. what port does the layad service listen on?"
            setTextColor(fg); setHintTextColor(mut)
            setBackgroundColor(0xFF1B2128.toInt())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            maxLines = 4
            minLines = 2
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        root.addView(input, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))

        root.addView(Button(this).apply {
            text = "Ask"
            setPadding(0, dp(8), 0, dp(8))
            setOnClickListener { ask() }
        }.also { askBtn = it })

        val scroll = ScrollView(this)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        answer = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(fg); setPadding(dp(12), dp(12), dp(12), dp(4))
            setTextIsSelectable(true)
            typeface = Typeface.DEFAULT
            visibility = android.view.View.GONE
        }
        body.addView(answer)
        val meta = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(4), dp(4))
            visibility = android.view.View.GONE
        }
        via = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(mut)
        }
        goodBtn = Button(this).apply {
            text = "👍"; setOnClickListener { feedback(true) }
        }
        badBtn = Button(this).apply {
            text = "👎"; setOnClickListener { feedback(false) }
        }
        meta.addView(via, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        meta.addView(goodBtn)
        meta.addView(badBtn)
        body.addView(meta)
        metaRow = meta
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        applyEdgeToEdgeInsets(findViewById(android.R.id.content))
    }

    private lateinit var askBtn: Button
    private lateinit var metaRow: LinearLayout

    private fun muleBaseKey(): Pair<String, String>? {
        val cloud = CloudVoice.enabled(app.prefs)
        val base = if (cloud) CloudVoice.BASE
        else app.prefs.get(CallActivity.PKEY_MULE_BASE, "").trim().trimEnd('/')
        val key = if (cloud) CloudVoice.token(app.prefs)
        else app.prefs.get(CallActivity.PKEY_MULE_KEY, "").trim()
        if (base.isEmpty() || key.isEmpty()) return null
        return base to key
    }

    private fun ask() {
        val content = input.text.toString().trim()
        if (content.isEmpty() || busy) return
        val bk = muleBaseKey()
        if (bk == null) {
            status.text = "mule is not configured (Settings → mule base / key, or enable cloud voice)"
            return
        }
        busy = true
        askBtn.text = "Asking…"
        askBtn.isEnabled = false
        status.text = "routing + answering…"
        answer.visibility = android.view.View.GONE
        metaRow.visibility = android.view.View.GONE
        decisionId = null
        exec.execute {
            try {
                val body = JSONObject().put("content", content).toString()
                    .toRequestBody("application/json".toMediaType())
                val req = Request.Builder()
                    .url(bk.first + "/api/v1/ask")
                    .header("Authorization", "Bearer ${bk.second}")
                    .post(body)
                    .build()
                http.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        runOnUiThread {
                            status.text = "ask failed (HTTP ${resp.code}): ${text.take(200)}"
                            askBtn.text = "Ask"; askBtn.isEnabled = true; busy = false
                        }
                        return@use
                    }
                    val j = JSONObject(text)
                    val ans = j.optString("answer")
                    val pname = j.optString("profile_name")
                    val lane = j.optString("lane")
                    val did = j.optString("decision_id").takeIf { it.isNotEmpty() }
                    runOnUiThread {
                        status.text = "answered"
                        answer.text = ans
                        answer.visibility = android.view.View.VISIBLE
                        via.text = "via $pname · $lane"
                        metaRow.visibility = if (did != null) android.view.View.VISIBLE
                        else android.view.View.GONE
                        goodBtn.visibility = android.view.View.VISIBLE
                        badBtn.visibility = android.view.View.VISIBLE
                        decisionId = did
                        askBtn.text = "Ask"; askBtn.isEnabled = true; busy = false
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "ask failed: ${e.message}"
                    askBtn.text = "Ask"; askBtn.isEnabled = true; busy = false
                }
            }
        }
    }

    private fun feedback(correct: Boolean) {
        val did = decisionId ?: return
        val bk = muleBaseKey() ?: return
        decisionId = null
        goodBtn.visibility = android.view.View.GONE
        badBtn.visibility = android.view.View.GONE
        via.text = "${via.text}  ·  feedback recorded"
        exec.execute {
            try {
                val body = JSONObject()
                    .put("decision_id", did)
                    .put("correct", correct)
                    .toString()
                    .toRequestBody("application/json".toMediaType())
                val req = Request.Builder()
                    .url(bk.first + "/api/v1/ask/confirm")
                    .header("Authorization", "Bearer ${bk.second}")
                    .post(body)
                    .build()
                http.newCall(req).execute().use { }
            } catch (_: Exception) {
                // Best-effort: a lost label must never break the chat.
            }
        }
    }
}
