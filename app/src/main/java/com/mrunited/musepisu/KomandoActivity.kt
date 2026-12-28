package com.mrunited.musepisu

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.mrunited.musepisu.data.CookieVault
import com.mrunited.musepisu.data.GeminiClient
import com.mrunited.musepisu.data.GeminiSettings
import com.mrunited.musepisu.data.KomandoVoiceService
import com.mrunited.musepisu.data.PermissionAutoSettings
import com.mrunited.musepisu.data.PermissionGate
import com.mrunited.musepisu.data.TunnelLock
import com.mrunited.musepisu.model.AppState
import com.mrunited.musepisu.ui.CommandBoardScreen
import com.mrunited.musepisu.ui.CommandHistoryStore
import com.mrunited.musepisu.ui.CommandResultItem
import com.mrunited.musepisu.ui.CommandRun
import com.mrunited.musepisu.ui.runCommandOnAccount
import com.mrunited.musepisu.ui.theme.AppTheme
import com.mrunited.musepisu.ui.theme.OnepisuTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

private val Navy = Color(0xFF0B1220)
private val NavyCard = Color(0xFF16223A)
private val Gold = Color(0xFFC9A86A)
private val GoldLight = Color(0xFFE8CF9A)
private val Ink = Color(0xFFEEF2F8)
private val Muted = Color(0xFF93A4BD)

class KomandoActivity : ComponentActivity() {
    private var toggleMicRequest by mutableStateOf(0)

    private val micReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            toggleMicRequest++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val vault = CookieVault(this)
        val state = vault.loadState()
        // Premium navy default; pastel terang pilihan di pengaturan tema.
        AppTheme.init(this, if (state.darkModeSet) state.darkMode else true)
        // TunnelLock tidak punya init(): ikuti pola MainActivity.
        TunnelLock.syncFromPrefs(this)
        if (BuildConfig.HAS_LOCK_SWITCH && state.lockSwitchSet &&
            state.lockSwitchOn != TunnelLock.switchOn()
        ) {
            TunnelLock.setSwitch(this, state.lockSwitchOn)
        }
        if (intent?.getBooleanExtra(EXTRA_TOGGLE_MIC, false) == true) toggleMicRequest++
        ContextCompat.registerReceiver(
            this, micReceiver,
            IntentFilter(KomandoVoiceService.ACTION_TOGGLE_MIC),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        setContent {
            OnepisuTheme {
                KomandoScreen(vault, toggleMicRequest)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_TOGGLE_MIC, false)) toggleMicRequest++
    }

    override fun onDestroy() {
        try { unregisterReceiver(micReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TOGGLE_MIC = "toggle_mic"
    }
}

@Composable
private fun KomandoScreen(vault: CookieVault, toggleMicRequest: Int) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var appState by remember { mutableStateOf(vault.loadState()) }
    var showBoard by remember { mutableStateOf(false) }
    var showGemini by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Siap perintah, Bos") }
    var lastReport by remember { mutableStateOf("") }
    var typedCommand by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var currentRun by remember { mutableStateOf<CommandRun?>(null) }
    var history by remember { mutableStateOf(CommandHistoryStore.load(context)) }
    var headsetOn by remember { mutableStateOf(false) }
    var geminiReady by remember { mutableStateOf(GeminiSettings.isVerified(context)) }
    var speechRate by remember { mutableStateOf(1.0f) }
    var queueJob by remember { mutableStateOf<Job?>(null) }

    val accounts = appState.accounts.filter { it.serviceId == "museai" }
        .ifEmpty { appState.accounts }

    val tts = remember {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context) { result ->
            if (result == TextToSpeech.SUCCESS) {
                engine?.language = Locale("id", "ID")
            }
        }
        // engine ditangkap callback di atas, jadi Kotlin tidak bisa
        // smart-cast ke non-null; tanpa !! tts bertipe TextToSpeech?
        // dan semua tts.setSpeechRate/speak/stop gagal compile.
        engine!!
    }
    fun speak(text: String) {
        if (text.isBlank()) return
        lastReport = text
        tts.setSpeechRate(speechRate)
        tts.speak(text.take(3500), TextToSpeech.QUEUE_FLUSH, null, "komando")
    }

    val hiddenWebView = remember { WebView(context) }
    DisposableEffect(Unit) {
        onDispose {
            queueJob?.cancel()
            try { hiddenWebView.destroy() } catch (_: Exception) {}
            tts.stop(); tts.shutdown()
        }
    }

    fun saveState(next: AppState) {
        appState = next
        vault.saveState(next)
    }

    fun mainAccount() =
        accounts.firstOrNull { it.id == appState.commandMainSlotId }
            ?: accounts.firstOrNull { it.id in appState.commandSelectedIds }
            ?: accounts.firstOrNull()

    suspend fun askMainAccount(prompt: String): String {
        val main = mainAccount()
            ?: throw IllegalStateException("Belum ada akun Muse. Import backup Musepisu dulu bro.")
        val serviceUrl = appState.services.firstOrNull { it.id == "museai" }?.url
            ?: "https://muse.ai"
        return runCommandOnAccount(
            context, vault, hiddenWebView, main, serviceUrl, prompt
        ) { s -> status = "${main.label} (mandor): $s" }
    }

    fun execute(command: String) {
        val text = command.trim()
        if (text.isBlank() || running) return
        val lower = text.lowercase(Locale("id", "ID"))
        when {
            lower.contains("bacakan lagi") || lower.contains("ulangi") -> {
                speak(lastReport.ifBlank { "Belum ada laporan, Bos." }); return
            }
            lower == "stop" || lower.contains("berhenti bicara") -> {
                tts.stop(); status = "Bacaan dihentikan"; return
            }
            lower.contains("pelan") -> {
                speechRate = 0.75f; speak(lastReport); return
            }
        }
        running = true
        status = if (geminiReady) "Gemini membagi tugas..." else "Mandor Muse membagi tugas..."
        queueJob = scope.launch {
            try {
                if (lower.contains("pendapatmu") || lower.contains("menurutmu")) {
                    val results = history.firstOrNull()?.items
                        ?.joinToString("\n\n") { "${it.label}: ${it.text}" }.orEmpty()
                    val answer = if (geminiReady) {
                        GeminiClient.opinion(context, text, results)
                    } else {
                        askMainAccount(
                            "Kamu mandor KomandoPisu. Bos bertanya: \"$text\"\n" +
                                "Hasil kerja akun Muse:\n${results.take(8000)}\n" +
                                "Jawab singkat bahasa Indonesia santai untuk dibacakan, beri pendapat dan alasan."
                        )
                    }
                    status = if (geminiReady) "Gemini menjawab" else "Mandor Muse menjawab"
                    speak(answer)
                    return@launch
                }
                val roster = accounts.map {
                    Triple(it.id, it.label, appState.commandRoles[it.id].orEmpty())
                }
                val plan = if (geminiReady) {
                    GeminiClient.plan(context, text, roster)
                } else {
                    GeminiClient.parsePlan(
                        askMainAccount(GeminiClient.planPrompt(text, roster)), roster
                    )
                }
                if (plan.assignments.isEmpty()) {
                    status = if (geminiReady) "Gemini menjawab langsung"
                        else "Mandor Muse menjawab langsung"
                    speak(plan.directAnswer.ifBlank { plan.reply })
                    return@launch
                }
                speak(plan.reply)
                val targets = plan.assignments.mapNotNull { a ->
                    accounts.firstOrNull { it.id == a.slotId }?.let { it to a.task }
                }
                val items = targets.map { CommandResultItem(it.first.id, it.first.label) }
                val run = CommandRun(command = text, items = items)
                currentRun = run
                val serviceUrl = appState.services.firstOrNull { it.id == "museai" }?.url
                    ?: "https://muse.ai"
                // Sekuensial: cookie WebView Android global per proses.
                targets.forEachIndexed { index, (account, task) ->
                    val item = items[index]
                    status = "${account.label} bekerja..."
                    try {
                        item.text = runCommandOnAccount(
                            context, vault, hiddenWebView, account, serviceUrl, task
                        ) { s ->
                            item.status = s
                            currentRun = run.copy(items = items.toList())
                        }
                        item.status = "Selesai"
                    } catch (e: CancellationException) {
                        item.status = "Dibatalkan"; throw e
                    } catch (e: Exception) {
                        item.status = "Gagal"
                        item.error = e.message ?: "Gagal tanpa pesan"
                    }
                    currentRun = run.copy(items = items.toList())
                    speak("${account.label} ${item.status.lowercase()}.")
                }
                history = listOf(run) + history
                CommandHistoryStore.save(context, history)
                val results = items.joinToString("\n\n") {
                    "${it.label} (${it.status}): ${it.text.ifBlank { it.error }}"
                }
                val summary = try {
                    if (geminiReady) GeminiClient.summarize(context, results)
                    else askMainAccount(
                        "Ringkas hasil kerja akun Muse berikut untuk dibacakan ke bos, " +
                            "maksimal 5 kalimat bahasa Indonesia santai:\n${results.take(8000)}"
                    )
                } catch (_: Exception) {
                    "Semua tugas selesai, Bos. Hasil lengkap ada di kartu hasil."
                }
                status = "Semua selesai"
                speak(summary)
            } catch (e: CancellationException) {
                status = "Dibatalkan"
            } catch (e: Exception) {
                status = e.message ?: "Gagal"
                speak(status)
            } finally {
                running = false
            }
        }
    }

    val recognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else null
    }
    DisposableEffect(recognizer) {
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { status = "Mendengar... tekan lagi untuk berhenti" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { listening = false }
            override fun onError(error: Int) {
                listening = false
                status = "Suara tidak tertangkap, coba lagi Bos"
            }
            override fun onResults(results: Bundle?) {
                listening = false
                val heard = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty()
                val heardLower = heard.lowercase(Locale("id", "ID"))
                if (PermissionGate.isWaiting() &&
                    (heardLower.contains("izinkan") || heardLower.contains("setujui") ||
                        heardLower.contains("tolak") || heardLower.contains("jangan"))
                ) {
                    val approved = heardLower.contains("izinkan") ||
                        heardLower.contains("setujui")
                    PermissionGate.answer(approved)
                    status = if (approved) "Diizinkan lewat suara" else "Ditolak lewat suara"
                } else if (heard.isNotBlank()) execute(heard)
                else status = "Perintah kosong, coba lagi Bos"
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        onDispose { recognizer?.destroy() }
    }

    fun toggleMic() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            (context as? ComponentActivity)?.requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO), 77
            )
            status = "Izinkan mikrofon dulu, Bos"
            return
        }
        val rec = recognizer ?: run {
            status = "Pengenalan suara tidak tersedia di HP ini"
            return
        }
        if (listening) {
            rec.stopListening()
            listening = false
            status = "Memproses perintah..."
        } else {
            tts.stop()
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            rec.startListening(intent)
            listening = true
        }
    }

    androidx.compose.runtime.LaunchedEffect(toggleMicRequest) {
        if (toggleMicRequest > 0) toggleMic()
    }

    val pendingPermission = PermissionGate.pending.value
    androidx.compose.runtime.LaunchedEffect(pendingPermission) {
        pendingPermission?.let {
            speak(
                "Bos, " + it.accountLabel + " minta izin. " + it.cardText.take(300) +
                    ". Ini tidak disetujui otomatis. Bilang izinkan atau tolak, " +
                    "atau tekan tombolnya."
            )
        }
    }
    if (pendingPermission != null && !showBoard) {
        AlertDialog(
            onDismissRequest = { /* wajib pilih Izinkan/Tolak */ },
            title = { Text("Muse minta izin") },
            text = {
                Text(
                    pendingPermission.accountLabel + " meminta izin:\n\n" +
                        pendingPermission.cardText.take(600) +
                        "\n\nIzin ini berisiko atau tidak dikenal, jadi tidak " +
                        "disetujui otomatis. Kamu juga bisa tekan mikrofon lalu " +
                        "bilang \"izinkan\" atau \"tolak\"."
                )
            },
            confirmButton = {
                Button(onClick = { PermissionGate.answer(true) }) { Text("Izinkan") }
            },
            dismissButton = {
                TextButton(onClick = { PermissionGate.answer(false) }) { Text("Tolak") }
            }
        )
    }

    if (showBoard) {
        CommandBoardScreen(
            vault = vault,
            appState = appState,
            onStateChange = { saveState(it) },
            onOpenAccount = {
                showBoard = false
                context.startActivity(Intent(context, MainActivity::class.java))
            },
            onClose = {
                showBoard = false
                appState = vault.loadState()
                history = CommandHistoryStore.load(context)
            }
        )
        return
    }

    val dark = AppTheme.dark
    val bg = if (dark) Brush.verticalGradient(listOf(Navy, Color(0xFF111C30), Navy))
    else Brush.verticalGradient(
        listOf(Color(0xFFFFDFC9), Color(0xFFF3E4F7), Color(0xFFD8E9FF))
    )
    val ink = if (dark) Ink else Color(0xFF26324D)
    val muted = if (dark) Muted else Color(0xFF5A6B8F)
    val card = if (dark) NavyCard else Color.White

    Column(
        Modifier.fillMaxSize().background(bg).statusBarsPadding()
            .navigationBarsPadding().padding(horizontal = 18.dp)
    ) {
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("KOMANDOPISU", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text("Selamat datang, Bos", color = ink, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    "${accounts.size} akun terhubung · " + if (geminiReady) "Gemini mandor" else "Mandor Muse, tanpa API key",
                    color = muted, fontSize = 13.sp
                )
            }
            Text(
                "⚙", fontSize = 24.sp, color = ink,
                modifier = Modifier.clip(RoundedCornerShape(12.dp))
                    .clickable { showGemini = true }.padding(8.dp)
            )
        }
        Spacer(Modifier.height(14.dp))

        // Kartu Gemini
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .background(card).border(1.dp, Gold.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(Gold),
                    contentAlignment = Alignment.Center
                ) { Text("G", fontWeight = FontWeight.ExtraBold, color = Navy) }
                Column(Modifier.padding(start = 12.dp)) {
                    Text(if (geminiReady) "Gemini  ·  MANDOR" else "Mandor Muse  ·  TANPA API KEY", color = ink, fontWeight = FontWeight.Bold)
                    Text(status, color = muted, fontSize = 13.sp)
                }
            }
            if (lastReport.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("“$lastReport”", color = ink, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(14.dp))

        Text("TIM KAMU", color = muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(accounts.chunked(2)) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { account ->
                        val item = currentRun?.items?.firstOrNull { it.slotId == account.id }
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                                .background(card).padding(14.dp)
                        ) {
                            Text(
                                if (account.id == appState.commandMainSlotId) "👑" else "✦",
                                fontSize = 20.sp
                            )
                            Text(account.label, color = ink, fontWeight = FontWeight.Bold)
                            Text(
                                appState.commandRoles[account.id]?.ifBlank { "Pekerja" }
                                    ?: "Pekerja",
                                color = muted, fontSize = 12.sp
                            )
                            Text(
                                "● ${item?.status ?: "Siap"}",
                                color = when (item?.status) {
                                    "Selesai" -> Color(0xFF4ADE80)
                                    "Gagal" -> Color(0xFFF87171)
                                    null -> muted
                                    else -> Color(0xFFFBBF24)
                                },
                                fontSize = 11.sp
                            )
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            val last = currentRun ?: history.firstOrNull()
            if (last != null) {
                item {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                            .background(card).padding(14.dp)
                    ) {
                        Text("HASIL TERAKHIR", color = muted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        last.items.forEach { item ->
                            Spacer(Modifier.height(6.dp))
                            Text("${item.label} — ${item.status}", color = ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            if (item.text.isNotBlank()) {
                                Text(item.text.take(500), color = muted, fontSize = 13.sp)
                            }
                            if (item.error.isNotBlank()) {
                                Text(item.error, color = Color(0xFFF87171), fontSize = 12.sp)
                            }
                        }
                        Row {
                            TextButton(onClick = { speak(lastReport) }) {
                                Text("▶ Bacakan lagi", color = Gold)
                            }
                            TextButton(onClick = {
                                clipboard.setText(
                                    AnnotatedString(
                                        last.items.joinToString("\n\n") {
                                            "${it.label}: ${it.text}"
                                        }
                                    )
                                )
                                Toast.makeText(context, "Hasil disalin", Toast.LENGTH_SHORT).show()
                            }) { Text("Salin", color = Gold) }
                        }
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = typedCommand,
                onValueChange = { typedCommand = it },
                placeholder = { Text("atau ketik perintah singkat...", color = muted) },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            TextButton(onClick = {
                execute(typedCommand); typedCommand = ""
            }) { Text("Kirim", color = Gold, fontWeight = FontWeight.Bold) }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            TextButton(onClick = {
                context.startActivity(Intent(context, MainActivity::class.java))
            }) { Text("Akun & Backup", color = ink) }
            TextButton(onClick = { showBoard = true }) {
                Text("Papan Komando", color = ink)
            }
            TextButton(onClick = { showGemini = true }) {
                Text("Mandor", color = ink)
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(88.dp).clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                if (listening) listOf(Color(0xFFF87171), Color(0xFFDC2626))
                                else listOf(GoldLight, Gold)
                            )
                        )
                        .clickable { toggleMic() },
                    contentAlignment = Alignment.Center
                ) { Text("🎤", fontSize = 36.sp) }
                Spacer(Modifier.height(8.dp))
                Text(
                    if (listening) "Tekan lagi untuk berhenti" else "Tekan untuk perintah",
                    color = ink, fontWeight = FontWeight.Bold
                )
                Text("atau tombol headset", color = muted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
    }

    if (showGemini) {
        var keyInput by remember { mutableStateOf("") }
        var modelInput by remember { mutableStateOf(GeminiSettings.model(context)) }
        var testStatus by remember {
            mutableStateOf(
                if (GeminiSettings.isVerified(context)) "Gemini aktif: kunci API bekerja."
                else "Mode tinggal pakai aktif: mandor akun Muse utama, tanpa API key."
            )
        }
        AlertDialog(
            onDismissRequest = { showGemini = false },
            title = { Text("Pengaturan Mandor") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "API key Gemini itu PILIHAN saja bro. Tanpa key, akun Muse utama " +
                            "langsung jadi mandor dan aplikasi tetap bisa dipakai. " +
                            "Kalau mau pakai Gemini, ambil kunci gratis di Google AI Studio. Jangan aktifkan billing " +
                            "kalau mau tetap gratis. Di paket gratis, isi percakapan bisa " +
                            "dipakai Google memperbaiki produk, jadi jangan kirim data rahasia. " +
                            "Kunci disimpan terenkripsi di HP ini, tidak ikut backup.",
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text("Kunci API Gemini") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = modelInput,
                        onValueChange = { modelInput = it },
                        label = { Text("Model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(testStatus, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Mode headset/background", Modifier.weight(1f))
                        Switch(checked = headsetOn, onCheckedChange = { on ->
                            headsetOn = on
                            if (on) {
                                if (Build.VERSION.SDK_INT >= 33 &&
                                    context.checkSelfPermission(
                                        Manifest.permission.POST_NOTIFICATIONS
                                    ) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    (context as? ComponentActivity)?.requestPermissions(
                                        arrayOf(Manifest.permission.POST_NOTIFICATIONS), 78
                                    )
                                }
                                KomandoVoiceService.start(context)
                            } else KomandoVoiceService.stop(context)
                        })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Tema gelap premium", Modifier.weight(1f))
                        Switch(checked = AppTheme.dark, onCheckedChange = { dark ->
                            AppTheme.set(context, dark)
                            saveState(appState.copy(darkMode = dark, darkModeSet = true))
                        })
                    }
                    Spacer(Modifier.height(10.dp))
                    var autoPermOn by remember {
                        mutableStateOf(PermissionAutoSettings.isOn(context))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Izin Otomatis Proyek", Modifier.weight(1f))
                        Switch(checked = autoPermOn, onCheckedChange = { on ->
                            autoPermOn = on
                            PermissionAutoSettings.setOn(context, on)
                        })
                    }
                    Text(
                        "Boleh otomatis: baca/edit/buat file proyek, commit/push GitHub, " +
                            "build/test/render video atau aplikasi, upload/download file " +
                            "proyek & Drive, jalankan perintah proyek biasa.\n" +
                            "Tetap tanya kamu dulu: bayar/beli/transfer, hapus, posting, " +
                            "kirim pesan/email/WhatsApp, login/password/OTP/API key, " +
                            "ubah akses/berbagi publik, batalkan langganan, dan izin " +
                            "yang tidak dikenal. Kalau ragu, aplikasi bertanya, " +
                            "tidak menyetujui sendiri.",
                        fontSize = 12.sp
                    )
                    val permLog = PermissionAutoSettings.recentLog(context)
                    if (permLog.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("Izin otomatis terakhir:", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        permLog.forEach { Text("• " + it, fontSize = 11.sp) }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (keyInput.isNotBlank()) {
                            GeminiSettings.saveApiKey(context, keyInput)
                            keyInput = ""
                        }
                        GeminiSettings.saveModel(context, modelInput)
                        testStatus = "Menguji kunci..."
                        scope.launch {
                            testStatus = try {
                                val msg = GeminiClient.testKey(context)
                                geminiReady = true
                                msg
                            } catch (e: Exception) {
                                e.message ?: "Tes gagal"
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Gold)
                ) { Text("Simpan & Tes", color = Navy) }
            },
            dismissButton = {
                TextButton(onClick = { showGemini = false }) { Text("Tutup") }
            }
        )
    }
}
