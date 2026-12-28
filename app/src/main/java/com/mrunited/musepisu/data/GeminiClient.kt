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
    const val DEFAULT_MODEL = "gemini-helium"
    private const val OLD_DEFAULT_MODEL = "gemini-3.8-flash"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)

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
        // Terima key polos maupun teks curl quickstart yang ditempel utuh;
        // yang disimpan hanya nilai key-nya, terenkripsi di HP ini.
        val fromCurl = Regex(
            """x-goog-api-key\s*:\s*['\"]?([A-Za-z0-9._\-]+)""",
            RegexOption.IGNORE_CASE
        ).find(plain)?.groupValues?.getOrNull(1)
        val clean = (fromCurl ?: plain).trim().trim('"', '\'', ' ', '\n', '\r', '\t')
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.doFinal(clean.toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("data", Base64.encodeToString(data, Base64.NO_WRAP))
            .putBoolean("key_verified", false)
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

    /** Gemini hanya dipakai sesudah tes kunci berhasil; sebelum itu
     *  KomandoPisu memakai akun Muse utama sebagai mandor, tanpa API key. */
    fun isVerified(context: Context): Boolean =
        hasApiKey(context) && prefs(context).getBoolean("key_verified", false)

    fun setVerified(context: Context, verified: Boolean) {
        prefs(context).edit().putBoolean("key_verified", verified).apply()
    }

    fun model(context: Context): String {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val saved = prefs.getString("model", DEFAULT_MODEL)?.trim()
            ?.ifBlank { DEFAULT_MODEL } ?: DEFAULT_MODEL
        // v1.0.1: default lama Flash sekali saja dipindah ke Helium.
        // Sesudah itu pilihan model pengguna dihormati apa adanya.
        if (saved == OLD_DEFAULT_MODEL && !prefs.getBoolean("model_migrated_v101", false)) {
            prefs.edit()
                .putString("model", DEFAULT_MODEL)
                .putBoolean("model_migrated_v101", true)
                .apply()
            return DEFAULT_MODEL
        }
        return saved
    }

    fun saveModel(context: Context, model: String) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("model", model.trim().ifBlank { DEFAULT_MODEL }).apply()
    }
}

object GeminiClient {

    suspend fun testKey(context: Context): String {
        val text = generate(context, "Balas singkat saja: siap")
        GeminiSettings.setVerified(context, true)
        return "Kunci API bekerja. Gemini menjawab: ${text.take(80)}"
    }

    fun planPrompt(
        command: String,
        accounts: List<Triple<String, String, String>>
    ): String {
        val roster = accounts.joinToString("\n") { (id, label, role) ->
            "- slotId=$id label=$label peran=${role.ifBlank { "pekerja umum" }}"
        }
        return """
Kamu mandor KomandoPisu. Bos memberi perintah singkat bahasa Indonesia.
Daftar akun Muse pekerja:
$roster

Perintah bos: "$command"

Tugasmu:
- Jika perintah perlu dikerjakan akun Muse, bagi tugas ke akun yang paling cocok perannya. Tulis tugas rapi dan lengkap untuk tiap akun.
- Jika bos hanya bertanya pendapat/pertanyaan ringan, jawab langsung tanpa tugas akun.
- Balas HANYA JSON valid tanpa markdown, bentuk:
{"reply":"kalimat laporan singkat untuk dibacakan ke bos","assignments":[{"slotId":"...","task":"..."}],"directAnswer":"jawaban langsung bila tanpa akun, kosongkan bila ada assignments"}
""".trimIndent()
    }

    fun parsePlan(
        raw: String,
        accounts: List<Triple<String, String, String>>
    ): GeminiPlan {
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

    suspend fun plan(
        context: Context,
        command: String,
        accounts: List<Triple<String, String, String>> // slotId, label, role
    ): GeminiPlan = parsePlan(generate(context, planPrompt(command, accounts)), accounts)

    suspend fun opinion(context: Context, question: String, results: String): String =
        generate(
            context,
            "Kamu mandor KomandoPisu. Bos bertanya: \"$question\"\n" +
                "Hasil kerja akun Muse:\n${results.take(8000)}\n" +
                "Jawab singkat bahasa Indonesia santai untuk dibacakan, beri pendapat dan alasan.",
            thinkingLevel = "medium"
        )

    suspend fun summarize(context: Context, results: String): String =
        generate(
            context,
            "Ringkas hasil kerja akun Muse berikut untuk dibacakan ke bos, " +
                "maksimal 5 kalimat bahasa Indonesia santai:\n${results.take(8000)}",
            thinkingLevel = "medium"
        )

    private suspend fun generate(
        context: Context,
        prompt: String,
        thinkingLevel: String = "low"
    ): String =
        withContext(Dispatchers.IO) {
            val apiKey = GeminiSettings.apiKey(context)
            if (apiKey.isBlank()) {
                throw IllegalStateException(
                    "Kunci API Gemini belum diisi. Buka Pengaturan Gemini dulu bro."
                )
            }
            val model = GeminiSettings.model(context)
            // Jalur yang sama persis dengan curl quickstart AI Studio:
            // Interactions API + header x-goog-api-key.
            val url = URL("https://generativelanguage.googleapis.com/v1beta/interactions")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = 90_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            val body = JSONObject().apply {
                put("model", model)
                put("input", prompt)
                put("store", false)
                put("generation_config", JSONObject().apply {
                    put("thinking_level", thinkingLevel)
                    put("max_output_tokens", 8192)
                })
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
                val error = try {
                    JSONObject(text).optJSONObject("error")
                } catch (_: Exception) { null }
                val msg = error?.optString("message")?.takeIf { it.isNotBlank() }
                val status = error?.optString("status")?.takeIf { it.isNotBlank() }
                throw IllegalStateException(
                    "Gemini gagal ($code${status?.let { " $it" } ?: ""}): " +
                        (msg?.take(240) ?: "cek kunci API dan nama model")
                )
            }
            val root = JSONObject(text)
            val out = StringBuilder()
            // Interactions API: teks final ada di steps type=model_output.
            val steps = root.optJSONArray("steps")
            if (steps != null) {
                for (i in 0 until steps.length()) {
                    val step = steps.optJSONObject(i) ?: continue
                    if (step.optString("type") != "model_output") continue
                    val content = step.optJSONArray("content") ?: continue
                    for (j in 0 until content.length()) {
                        val block = content.optJSONObject(j) ?: continue
                        if (block.optString("type") == "text") {
                            out.append(block.optString("text"))
                        }
                    }
                }
            }
            if (out.isBlank()) out.append(root.optString("output_text"))
            if (out.isBlank()) {
                // Cadangan bila server menjawab format lama generateContent.
                val parts = root.optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        out.append(parts.optJSONObject(i)?.optString("text").orEmpty())
                    }
                }
            }
            if (out.isBlank()) throw IllegalStateException("Gemini menjawab kosong.")
            out.toString()
        }
}
