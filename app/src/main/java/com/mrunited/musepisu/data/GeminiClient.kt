package com.mrunited.musepisu.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class GeminiAssignment(val slotId: String, val task: String)
data class GeminiPlan(
    val reply: String,
    val assignments: List<GeminiAssignment>,
    val directAnswer: String = ""
)

/**
 * Kunci API Gemini: terenkripsi Android Keystore, hanya di HP ini.
 * Tidak pernah masuk backup, log, atau source.
 */
object GeminiSettings {
    private const val PREF = "komandopisu_gemini"
    private const val ALIAS = "komandopisu_gemini_key"
    const val DEFAULT_MODEL = "gemini-3.8-flash"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun saveApiKey(context: Context, plain: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.doFinal(plain.trim().toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("data", Base64.encodeToString(data, Base64.NO_WRAP))
            .apply()
    }

    fun apiKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val iv = prefs.getString("iv", null) ?: return ""
        val data = prefs.getString("data", null) ?: return ""
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Exception) { "" }
    }

    fun hasApiKey(context: Context): Boolean = apiKey(context).isNotBlank()

    fun model(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString("model", DEFAULT_MODEL)?.trim()?.ifBlank { DEFAULT_MODEL }
            ?: DEFAULT_MODEL

    fun saveModel(context: Context, model: String) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("model", model.trim().ifBlank { DEFAULT_MODEL }).apply()
    }
}

object GeminiClient {

    suspend fun testKey(context: Context): String {
        val text = generate(context, "Balas singkat saja: siap")
        return "Kunci API bekerja. Gemini menjawab: ${text.take(80)}"
    }

    suspend fun plan(
        context: Context,
        command: String,
        accounts: List<Triple<String, String, String>> // slotId, label, role
    ): GeminiPlan {
        val roster = accounts.joinToString("\n") { (id, label, role) ->
            "- slotId=$id label=$label peran=${role.ifBlank { "pekerja umum" }}"
        }
        val prompt = """
Kamu mandor suara KomandoPisu. Bos memberi perintah singkat bahasa Indonesia.
Daftar akun Muse pekerja:
$roster

Perintah bos: "$command"

Tugasmu:
- Jika perintah perlu dikerjakan akun Muse, bagi tugas ke akun yang paling cocok perannya. Tulis tugas rapi dan lengkap untuk tiap akun.
- Jika bos hanya bertanya pendapat/pertanyaan ringan, jawab langsung tanpa tugas akun.
- Balas HANYA JSON valid tanpa markdown, bentuk:
{"reply":"kalimat laporan singkat untuk dibacakan ke bos","assignments":[{"slotId":"...","task":"..."}],"directAnswer":"jawaban langsung bila tanpa akun, kosongkan bila ada assignments"}
""".trimIndent()
        val raw = generate(context, prompt)
        val jsonText = raw.substringAfter("{").let { "{$it" }
            .substringBeforeLast("}").let { "$it}" }
        val obj = try { JSONObject(jsonText) } catch (_: Exception) {
            return GeminiPlan("Siap bos.", emptyList(), raw)
        }
        val arr = obj.optJSONArray("assignments") ?: JSONArray()
        val validIds = accounts.map { it.first }.toSet()
        val assignments = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("slotId")
            val task = o.optString("task").trim()
            if (id in validIds && task.isNotBlank()) GeminiAssignment(id, task) else null
        }
        return GeminiPlan(
            reply = obj.optString("reply", "Siap bos."),
            assignments = assignments,
            directAnswer = obj.optString("directAnswer")
        )
    }

    suspend fun opinion(context: Context, question: String, results: String): String =
        generate(
            context,
            "Kamu mandor KomandoPisu. Bos bertanya: \"$question\"\n" +
                "Hasil kerja akun Muse:\n${results.take(8000)}\n" +
                "Jawab singkat bahasa Indonesia santai untuk dibacakan, beri pendapat dan alasan."
        )

    suspend fun summarize(context: Context, results: String): String =
        generate(
            context,
            "Ringkas hasil kerja akun Muse berikut untuk dibacakan ke bos, " +
                "maksimal 5 kalimat bahasa Indonesia santai:\n${results.take(8000)}"
        )

    private suspend fun generate(context: Context, prompt: String): String =
        withContext(Dispatchers.IO) {
            val apiKey = GeminiSettings.apiKey(context)
            if (apiKey.isBlank()) {
                throw IllegalStateException(
                    "Kunci API Gemini belum diisi. Buka Pengaturan Gemini dulu bro."
                )
            }
            val model = GeminiSettings.model(context)
            val url = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/" +
                    "$model:generateContent"
            )
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = 90_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            val body = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                }))
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.readText().orEmpty()
            if (code == 429) {
                throw IllegalStateException(
                    "Kuota gratis Gemini habis untuk saat ini (429). " +
                        "Tunggu reset kuota atau ganti model di Pengaturan."
                )
            }
            if (code !in 200..299) {
                val msg = try {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                } catch (_: Exception) { null }
                throw IllegalStateException(
                    "Gemini gagal ($code): ${msg?.take(200) ?: "cek kunci API dan nama model"}"
                )
            }
            val candidates = JSONObject(text).optJSONArray("candidates")
            val parts = candidates?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")
            val out = StringBuilder()
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    out.append(parts.optJSONObject(i)?.optString("text").orEmpty())
                }
            }
            if (out.isBlank()) throw IllegalStateException("Gemini menjawab kosong.")
            out.toString()
        }
}
