package com.fsck.k9.activity

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

object GeminiHelper {
    private const val PREFS_NAME = "thunderbird_ai_prefs"
    private const val KEY_API_KEY = "gemini_api_key"
    private const val KEY_MODEL = "gemini_model"
    private const val DEFAULT_MODEL = "gemini-3.5-flash-lite"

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

        val fullPrompt = buildString {
            appendLine(instruction)
            if (subject.isNotBlank()) appendLine("\nSubject: $subject")
            if (body.isNotBlank()) appendLine("\nCurrent Draft / Quoted Text:\n$body")
        }

        val payload = JSONObject().apply {
            put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(
                    JSONObject().put("text", fullPrompt)
                ))
            ))
        }.toString()

        thread {
            var connection: HttpURLConnection? = null
            try {
                val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
                val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" +
                    "$model:generateContent?key=$encodedKey"
                val url = URL(endpoint)
                connection = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 30_000
                    readTimeout = 60_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }

                connection.outputStream.use { os ->
                    os.write(payload.toByteArray(Charsets.UTF_8))
                }

                val code = connection.responseCode
                val stream = if (code in 200..299) {
                    connection.inputStream
                } else {
                    connection.errorStream
                }
                val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

                activity.runOnUiThread {
                    if (code !in 200..299) {
                        val detail = try {
                            JSONObject(raw).getJSONObject("error").getString("message")
                        } catch (_: Exception) {
                            raw.take(140)
                        }
                        Toast.makeText(
                            activity, "Gemini error ($code): $detail", Toast.LENGTH_LONG
                        ).show()
                        return@runOnUiThread
                    }
                    try {
                        val text = JSONObject(raw)
                            .getJSONArray("candidates")
                            .getJSONObject(0)
                            .getJSONObject("content")
                            .getJSONArray("parts")
                            .getJSONObject(0)
                            .getString("text")
                            .trim()
                        onResult(text)
                    } catch (e: Exception) {
                        Toast.makeText(
                            activity, "Parse error: ${e.message}", Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (e: Exception) {
                activity.runOnUiThread {
                    Toast.makeText(
                        activity, "Network error: ${e.message}", Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                connection?.disconnect()
            }
        }
    }
}
