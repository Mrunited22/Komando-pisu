package com.mrunited.musepisu.data

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Izin Otomatis Proyek KomandoPisu v1.0.3.
 *
 * Klasifikasi deny-first: kata berisiko selalu menang. Hanya aksi
 * rutin proyek video/aplikasi yang jelas boleh disetujui otomatis.
 * Yang berisiko / tidak dikenal TIDAK pernah disetujui otomatis;
 * pengguna ditanya (tombol Izinkan/Tolak atau suara), dan timeout
 * berarti tidak disetujui.
 */
object PermissionClassifier {
    enum class Verdict { AUTO, ASK }

    private val risky = listOf(
        // pembayaran / uang
        "bayar", "pembayaran", "payment", "pay ", "beli", "purchase", "checkout",
        "transfer", "uang", "money", "price", "harga", "qris", "invoice",
        "billing", "berlangganan", "subscription", "unsubscribe",
        "cancel subscription", "batalkan langganan", "berhenti langganan",
        // hapus permanen
        "hapus permanen", "delete permanently", "permanently delete",
        "hapus", "delete", "remove", "trash", "buang", "kosongkan",
        // kirim / posting ke orang / publik
        "kirim pesan", "send message", "send email", "kirim email",
        "whatsapp", "posting", "post to", "publish", "publikasikan",
        "facebook", "instagram", "tiktok", "youtube", "threads",
        // login / kredensial
        "login", "log in", "sign in", "masuk akun", "password", "kata sandi",
        "otp", "credential", "api key", "apikey", "token", "secret",
        "verifikasi identitas", "two-factor", "2-step",
        // akses / berbagi
        "share", "bagikan", "berbagi", "ubah akses", "change access",
        "grant access", "beri akses", "public", "publik", "anyone with",
        "siapa saja yang memiliki", "invite", "undang",
        // lain berisiko
        "cancel order", "batalkan pesanan", "refund", "format", "factory reset"
    )

    private val routine = listOf(
        "github", "commit", "push", "pull request", "merge", "branch",
        "build", "compile", "test", "render", "export video", "ekspor video",
        "edit file", "create file", "write file", "read file",
        "buat file", "tulis file", "baca file", "edit kode", "ubah kode",
        "google drive", "drive", "upload file", "download file",
        "unggah file", "unduh file", "download", "upload",
        "run command", "jalankan perintah", "run script", "jalankan skrip",
        "gradle", "npm", "ffmpeg", "video", "aplikasi", "app project",
        "proyek", "project", "kode", "code", "subtitle", "caption"
    )

    fun classify(cardText: String): Verdict {
        val t = " " + cardText.lowercase(Locale("id", "ID")) + " "
        if (t.isBlank()) return Verdict.ASK
        if (risky.any { t.contains(it) }) return Verdict.ASK
        if (routine.any { t.contains(it) }) return Verdict.AUTO
        return Verdict.ASK
    }
}

object PermissionAutoSettings {
    private const val PREF = "komando_permission_auto"
    private const val KEY_ON = "on"
    private const val KEY_LOG = "log_json"

    fun isOn(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_ON, true)

    fun setOn(context: Context, on: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ON, on).apply()
    }

    fun log(context: Context, accountLabel: String, cardText: String) {
        try {
            val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString(KEY_LOG, "[]") ?: "[]")
            val entry = JSONObject().apply {
                put("timeMs", System.currentTimeMillis())
                put("account", accountLabel)
                put("text", cardText.take(300))
            }
            val next = JSONArray()
            next.put(entry)
            for (i in 0 until minOf(arr.length(), 19)) next.put(arr.opt(i))
            prefs.edit().putString(KEY_LOG, next.toString()).apply()
        } catch (_: Exception) {}
    }

    fun recentLog(context: Context): List<String> {
        return try {
            val arr = JSONArray(
                context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .getString(KEY_LOG, "[]") ?: "[]"
            )
            val fmt = SimpleDateFormat("dd MMM HH:mm", Locale("id", "ID"))
            (0 until minOf(arr.length(), 5)).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                "${fmt.format(Date(o.optLong("timeMs")))} · ${o.optString("account")}: " +
                    o.optString("text").take(120)
            }
        } catch (_: Exception) { emptyList() }
    }
}

data class PendingPermission(
    val accountLabel: String,
    val cardText: String
)

/**
 * Jembatan tanya-izin: runner WebView menunggu di sini, UI utama /
 * Papan Komando menampilkan tombol Izinkan/Tolak, dan suara
 * "izinkan"/"tolak" juga bisa menjawab. Timeout = tidak disetujui.
 */
object PermissionGate {
    val pending = mutableStateOf<PendingPermission?>(null)
    private var deferred: CompletableDeferred<Boolean>? = null

    suspend fun ask(accountLabel: String, cardText: String): Boolean? {
        val d = CompletableDeferred<Boolean>()
        deferred = d
        pending.value = PendingPermission(accountLabel, cardText)
        return try {
            withTimeoutOrNull(180_000L) { d.await() }
        } finally {
            if (deferred === d) {
                deferred = null
                pending.value = null
            }
        }
    }

    fun answer(approved: Boolean) {
        deferred?.complete(approved)
    }

    fun isWaiting(): Boolean = pending.value != null
}
