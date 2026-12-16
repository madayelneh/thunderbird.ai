package com.fsck.k9.activity

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

object GeminiHelper {
    private const val PREFS_NAME = "thunderbird_ai_prefs"
    private const val KEY_API_KEY = "gemini_api_key"
    private const val MODEL = "gemini-2.5-flash"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun getApiKey(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_API_KEY, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun showKeyDialog(context: Context, onSaved: (() -> Unit)? = null) {
        val input = EditText(context).apply {
            hint = "Paste Gemini API Key (AI Studio)"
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
                val key = input.text.toString().trim()
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_API_KEY, key)
                    .apply()
                Toast.makeText(context, "API Key saved", Toast.LENGTH_SHORT).show()
                if (key.isNotEmpty()) onSaved?.invoke()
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

        val options = arrayOf(
            "Draft reply / email from subject",
            "Polish & fix grammar",
            "Make shorter & more direct",
            "Make more professional",
            "Change Gemini API Key"
        )

        AlertDialog.Builder(activity)
            .setTitle("Gemini AI Compose")
            .setItems(options) { _, which ->
                if (which == 4) {
                    showKeyDialog(activity)
                    return@setItems
                }
                val instruction = when (which) {
                    0 -> "Write a clear, natural email body based on this subject and context. Output ONLY the email body text with no subject line or commentary."
                    1 -> "Fix grammar, spelling, and flow while keeping the exact meaning and tone. Output ONLY the revised email text."
                    2 -> "Rewrite this email to be concise and direct. Output ONLY the revised email text."
                    else -> "Rewrite this email in a polite, professional tone. Output ONLY the revised email text."
                }
                runPrompt(activity, apiKey, instruction, subject, currentBody, onResult)
            }
            .show()
    }

    private fun runPrompt(
        activity: Activity,
        apiKey: String,
        instruction: String,
        subject: String,
        body: String,
        onResult: (String) -> Unit
    ) {
        Toast.makeText(activity, "Generating with Gemini...", Toast.LENGTH_SHORT).show()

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
        }

        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent?key=$apiKey")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                activity.runOnUiThread {
                    Toast.makeText(activity, "Network error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val raw = response.body?.string().orEmpty()
                activity.runOnUiThread {
                    if (!response.isSuccessful) {
                        Toast.makeText(activity, "Gemini error (${response.code})", Toast.LENGTH_LONG).show()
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
                        Toast.makeText(activity, "Parse error: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        })
    }
}
