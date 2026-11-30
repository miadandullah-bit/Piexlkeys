package com.pixelkeys.ime.benchmark

import android.os.Bundle
import android.os.Debug
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pixelkeys.ime.PixelKeysApp
import com.pixelkeys.ime.data.prefs.InputLanguage
import com.pixelkeys.ime.data.prefs.KeyboardPreferences
import com.pixelkeys.ime.engine.VoiceTypingController
import com.pixelkeys.ime.ime.PlaygroundTargetAdapter
import com.pixelkeys.ime.keyboard.KeySpec
import com.pixelkeys.ime.keyboard.KeyType
import com.pixelkeys.ime.keyboard.KeyboardController
import com.pixelkeys.ime.keyboard.PixelKeysBoard
import com.pixelkeys.ime.theme.BuiltInThemes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Debug-only typing benchmark harness for Step 0 / Phase 0 measurements.
 *
 * Launch via:
 *   adb shell am start -n com.pixelkeys.ime/com.pixelkeys.ime.benchmark.DebugBenchmarkActivity
 *
 * Not included in release builds.
 */
class DebugBenchmarkActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val createStartNs = System.nanoTime()
        val app = application as PixelKeysApp

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                DebugBenchmarkScreen(app = app, createStartNs = createStartNs)
            }
        }
    }
}

private data class BenchmarkReport(
    val label: String,
    val count: Int,
    val totalMs: Double,
    val p50Ms: Double,
    val p95Ms: Double,
    val maxMs: Double,
    val jankyFrames: Int,
    val totalFrames: Int,
    val gcDelta: Long
) {
    fun format(): String {
        val jankPct = if (totalFrames > 0) (jankyFrames * 100.0 / totalFrames) else 0.0
        return "$label ($count ops): total=${"%.1f".format(totalMs)}ms, " +
            "p50=${"%.2f".format(p50Ms)}ms, p95=${"%.2f".format(p95Ms)}ms, max=${"%.2f".format(maxMs)}ms | " +
            "jank=$jankyFrames/$totalFrames (${"%.1f".format(jankPct)}%) | gcDelta=$gcDelta"
    }
}

@Composable
private fun DebugBenchmarkScreen(app: PixelKeysApp, createStartNs: Long) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by app.preferencesRepository.preferencesFlow.collectAsState(initial = KeyboardPreferences())
    val textState = remember { mutableStateOf(TextFieldValue("")) }
    val adapter = remember { PlaygroundTargetAdapter(textState) }
    val controller = remember {
        KeyboardController(
            scope = scope,
            prefsRepo = app.preferencesRepository,
            hapticController = app.hapticController,
            target = adapter
        )
    }
    val voiceController = remember {
        VoiceTypingController(context) { spoken -> controller.commitTextDirectly(spoken) }
    }

    var benchmarkLang by remember { mutableStateOf(prefs.activeLanguage) }
    val activePrefs = remember(prefs, benchmarkLang) {
        prefs.copy(activeLanguage = benchmarkLang, hapticStrengthMs = 0, soundEnabled = false)
    }
    LaunchedEffect(activePrefs) {
        controller.updatePreferences(activePrefs)
    }

    var firstShowMs by remember { mutableStateOf<Double?>(null) }
    var reportText by remember { mutableStateOf("Tap a benchmark button or type rapidly on the board below.") }
    var isRunning by remember { mutableStateOf(false) }

    // Frame timing monitor using Choreographer
    var totalFrames by remember { mutableLongStateOf(0L) }
    var jankyFrames by remember { mutableLongStateOf(0L) }
    DisposableEffect(Unit) {
        var lastFrameNs = 0L
        val choreographer = Choreographer.getInstance()
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (lastFrameNs != 0L) {
                    val deltaNs = frameTimeNanos - lastFrameNs
                    totalFrames++
                    if (deltaNs > 16_666_667L) {
                        jankyFrames++
                    }
                }
                lastFrameNs = frameTimeNanos
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(callback)
        onDispose { choreographer.removeFrameCallback(callback) }
    }

    fun buildKeySequence200(isAvro: Boolean): List<KeySpec> {
        val sample = if (isAvro) {
            "ami bangla likhte bhalobashi amader desh bangladesh kemon acho bondhu valo thako "
        } else {
            "the quick brown fox jumps over the lazy dog hello world pixelkeys android keyboard "
        }
        val seq = ArrayList<KeySpec>(200)
        var idx = 0
        while (seq.size < 200) {
            val ch = sample[idx % sample.length]
            seq.add(
                if (ch == ' ') {
                    KeySpec(id = "space", label = "pixelkeys", output = " ", type = KeyType.SPACE)
                } else {
                    KeySpec(id = "en_$ch", label = ch.toString(), output = ch.toString(), type = KeyType.CHAR)
                }
            )
            idx++
        }
        return seq
    }

    fun runLatencyBenchmark(label: String, isAvro: Boolean) {
        if (isRunning) return
        isRunning = true
        benchmarkLang = if (isAvro) InputLanguage.AVRO_BN else InputLanguage.EN_US
        textState.value = TextFieldValue("")
        controller.resetSession()

        scope.launch {
            // Allow composition to settle with updated language
            delay(50L)
            val keys = buildKeySequence200(isAvro)
            val latenciesNs = LongArray(keys.size)
            val gcBefore = gcCount()
            val framesBefore = totalFrames
            val jankBefore = jankyFrames
            val batchStart = System.nanoTime()

            for (i in keys.indices) {
                val t0 = System.nanoTime()
                controller.onKeyTap(keys[i])
                latenciesNs[i] = System.nanoTime() - t0
                // Yield between frames at ~60Hz-like cadence every 4 keys to let UI render
                if (i % 4 == 3) delay(16L)
            }

            val totalMs = (System.nanoTime() - batchStart) / 1_000_000.0
            val sorted = latenciesNs.sorted()
            val report = BenchmarkReport(
                label = label,
                count = keys.size,
                totalMs = totalMs,
                p50Ms = sorted[sorted.size / 2] / 1_000_000.0,
                p95Ms = sorted[(sorted.size * 95) / 100] / 1_000_000.0,
                maxMs = sorted.last() / 1_000_000.0,
                jankyFrames = (jankyFrames - jankBefore).toInt(),
                totalFrames = (totalFrames - framesBefore).toInt(),
                gcDelta = gcCount() - gcBefore
            )
            reportText = report.format()
            isRunning = false
        }
    }

    fun runBackspaceHold5s() {
        if (isRunning) return
        isRunning = true
        textState.value = TextFieldValue("pixelkeys ".repeat(25))
        controller.resetSession()

        scope.launch {
            delay(30L)
            val ticks = 111 // 111 * 45ms ~= 5.0s
            val latenciesNs = LongArray(ticks)
            val gcBefore = gcCount()
            val framesBefore = totalFrames
            val jankBefore = jankyFrames
            val batchStart = System.nanoTime()

            for (i in 0 until ticks) {
                val t0 = System.nanoTime()
                controller.onBackspaceRepeatTick()
                latenciesNs[i] = System.nanoTime() - t0
                delay(45L)
            }

            val totalMs = (System.nanoTime() - batchStart) / 1_000_000.0
            val sorted = latenciesNs.sorted()
            val report = BenchmarkReport(
                label = "Backspace 5s Hold",
                count = ticks,
                totalMs = totalMs,
                p50Ms = sorted[sorted.size / 2] / 1_000_000.0,
                p95Ms = sorted[(sorted.size * 95) / 100] / 1_000_000.0,
                maxMs = sorted.last() / 1_000_000.0,
                jankyFrames = (jankyFrames - jankBefore).toInt(),
                totalFrames = (totalFrames - framesBefore).toInt(),
                gcDelta = gcCount() - gcBefore
            )
            reportText = report.format()
            isRunning = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101012))
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "PixelKeys Debug Benchmark (Step 0)",
                color = Color.White,
                fontSize = 16.sp,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = "First-show: ${firstShowMs?.let { "%.1f ms".format(it) } ?: "measuring..."} | " +
                    "Frames: $totalFrames | Janky: $jankyFrames",
                color = Color(0xFFE3B736),
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !isRunning, onClick = { runLatencyBenchmark("EN 200-key", isAvro = false) }) {
                    Text("EN 200", fontSize = 12.sp)
                }
                Button(enabled = !isRunning, onClick = { runLatencyBenchmark("Avro 200-key", isAvro = true) }) {
                    Text("Avro 200", fontSize = 12.sp)
                }
                Button(enabled = !isRunning, onClick = { runBackspaceHold5s() }) {
                    Text("BS 5s", fontSize = 12.sp)
                }
            }
            Text(
                text = reportText,
                color = Color(0xFFD0D0D8),
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = "Output preview (${textState.value.text.length} chars): ${textState.value.text.takeLast(120)}",
                color = Color(0xFF8E8E93),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
        }

        PixelKeysBoard(
            controller = controller,
            prefs = activePrefs,
            prefsRepo = app.preferencesRepository,
            theme = BuiltInThemes.PixelBlock,
            clipboardItems = emptyList(),
            clipboardDao = app.database.clipboardDao(),
            clipboardSyncManager = app.clipboardSyncManager,
            voiceController = voiceController,
            modifier = Modifier.onGloballyPositioned {
                if (firstShowMs == null) {
                    Choreographer.getInstance().postFrameCallback { frameNs ->
                        if (firstShowMs == null) {
                            firstShowMs = (frameNs - createStartNs) / 1_000_000.0
                        }
                    }
                }
            }
        )
    }
}

private fun gcCount(): Long =
    Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: 0L
