package com.fsck.k9.activity

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

object GeminiHelper {
    private const val PREFS_NAME = "thunderbird_ai_prefs"
    private const val KEY_API_KEY = "gemini_api_key"
    private const val KEY_MODEL = "gemini_model"
    private const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
    private const val CONNECT_TIMEOUT_MS = 30_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val ERROR_DETAIL_MAX_LENGTH = 140

    fun getApiKey(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_API_KEY, null)
            ?.replace("\\s".toRegex(), "")
            ?.takeIf { it.isNotEmpty() }
    }

    fun getModel(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODEL, DEFAULT_MODEL)
            ?.trim()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_MODEL
    }

    fun showKeyDialog(context: Context, onSaved: (() -> Unit)? = null) {
        val input = EditText(context).apply {
            hint = "Paste Gemini API Key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(getApiKey(context) ?: "")
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 24, 56, 8)
            addView(input)
        }

        AlertDialog.Builder(context)
            .setTitle("Gemini API Key")
            .setMessage("Stored locally on your device only.")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val key = input.text.toString().replace("\\s".toRegex(), "")
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_API_KEY, key)
                    .apply()
                Toast.makeText(
                    context, "API Key saved (${key.length} chars)", Toast.LENGTH_SHORT
                ).show()
                if (key.isNotEmpty()) onSaved?.invoke()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showModelDialog(context: Context) {
        val models = arrayOf(
            "gemini-3.5-flash-lite",
            "gemini-3.5-flash",
            "gemini-3.8-flash",
            "gemini-4-argon",
            "gemini-flash-latest"
        )
        val current = getModel(context)
        val checked = models.indexOf(current).coerceAtLeast(0)

        AlertDialog.Builder(context)
            .setTitle("Select Gemini Model")
            .setSingleChoiceItems(models, checked) { dialog, which ->
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_MODEL, models[which])
                    .apply()
                Toast.makeText(
                    context, "Model set to ${models[which]}", Toast.LENGTH_SHORT
                ).show()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun showComposeAiMenu(
        activity: Activity,
        subject: String,
        currentBody: String,
        onResult: (String) -> Unit
    ) {
        val apiKey = getApiKey(activity)
        if (apiKey == null) {
            showKeyDialog(activity) {
                showComposeAiMenu(activity, subject, currentBody, onResult)
            }
            return
        }

        val currentModel = getModel(activity)
        val options = arrayOf(
            "Draft reply / email from subject",
            "Polish & fix grammar",
            "Make shorter & more direct",
            "Make more professional",
            "Model: $currentModel",
            "Change Gemini API Key"
        )

        AlertDialog.Builder(activity)
            .setTitle("Gemini AI Compose")
            .setItems(options) { _, which ->
                when (which) {
                    options.lastIndex - 1 -> {
                        showModelDialog(activity)
                        return@setItems
                    }
                    options.lastIndex -> {
                        showKeyDialog(activity)
                        return@setItems
                    }
                }
                val instruction = when (which) {
                    0 -> "Write a clear, natural email body based on this subject and context. " +
                        "Output ONLY the email body text with no subject line or commentary."
                    1 -> "Fix grammar, spelling, and flow while keeping the exact meaning " +
                        "and tone. Output ONLY the revised email text."
                    2 -> "Rewrite this email to be concise and direct. " +
                        "Output ONLY the revised email text."
                    else -> "Rewrite this email in a polite, professional tone. " +
                        "Output ONLY the revised email text."
                }
                runPrompt(
                    activity, apiKey, currentModel, instruction, subject, currentBody, onResult
                )
            }
            .show()
    }

    private fun runPrompt(
        activity: Activity,
        apiKey: String,
        model: String,
        instruction: String,
        subject: String,
        body: String,
        onResult: (String) -> Unit
    ) {
        Toast.makeText(activity, "Generating with $model...", Toast.LENGTH_SHORT).show()
        val payload = buildPayload(instruction, subject, body)
        thread {
            try {
                val (code, raw) = executeRequest(apiKey, model, payload)
                activity.runOnUiThread { handleResponse(activity, code, raw, onResult) }
            } catch (e: IOException) {
                activity.runOnUiThread {
                    Toast.makeText(
                        activity, "Network error: ${e.message}", Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun buildPayload(instruction: String, subject: String, body: String): String {
        val fullPrompt = buildString {
            appendLine(instruction)
            if (subject.isNotBlank()) appendLine("\nSubject: $subject")
            if (body.isNotBlank()) appendLine("\nCurrent Draft / Quoted Text:\n$body")
        }
        return JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", fullPrompt))
                    )
                )
            )
        }.toString()
    }

    private fun executeRequest(apiKey: String, model: String, payload: String): Pair<Int, String> {
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
        val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" +
            "$model:generateContent?key=$encodedKey"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            connection.outputStream.use { os ->
                os.write(payload.toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val stream = if (isSuccess(code)) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return code to raw
        } finally {
            connection.disconnect()
        }
    }

    private fun isSuccess(code: Int): Boolean {
        return code in HttpURLConnection.HTTP_OK until HttpURLConnection.HTTP_MULT_CHOICE
    }

    private fun handleResponse(
        activity: Activity,
        code: Int,
        raw: String,
        onResult: (String) -> Unit
    ) {
        if (!isSuccess(code)) {
            Toast.makeText(
                activity, "Gemini error ($code): ${errorDetail(raw)}", Toast.LENGTH_LONG
            ).show()
            return
        }
        try {
            onResult(parseResponseText(raw))
        } catch (e: JSONException) {
            Toast.makeText(
                activity, "Parse error: ${e.message}", Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun errorDetail(raw: String): String {
        return try {
            JSONObject(raw).getJSONObject("error").getString("message")
        } catch (_: JSONException) {
            raw.take(ERROR_DETAIL_MAX_LENGTH)
        }
    }

    private fun parseResponseText(raw: String): String {
        return JSONObject(raw)
            .getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
            .trim()
    }
}
