package ru.storage.app

import android.Manifest
import kotlinx.coroutines.delay
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.view.MotionEvent
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

val allFormats = listOf(
    "QR-код" to Barcode.FORMAT_QR_CODE,
    "EAN-13" to Barcode.FORMAT_EAN_13,
    "EAN-8" to Barcode.FORMAT_EAN_8,
    "UPC-A" to Barcode.FORMAT_UPC_A,
    "UPC-E" to Barcode.FORMAT_UPC_E,
    "Code 128" to Barcode.FORMAT_CODE_128,
    "Code 39" to Barcode.FORMAT_CODE_39,
    "Code 93" to Barcode.FORMAT_CODE_93,
    "ITF" to Barcode.FORMAT_ITF,
    "Codabar" to Barcode.FORMAT_CODABAR,
    "Data Matrix" to Barcode.FORMAT_DATA_MATRIX,
    "PDF417" to Barcode.FORMAT_PDF417,
    "Aztec" to Barcode.FORMAT_AZTEC
)

/** Контрольная цифра GTIN (EAN-8, UPC-A, EAN-13, GTIN-14). false — код прочитан с ошибкой. */
fun gtinOk(s: String): Boolean {
    if (s.length !in intArrayOf(8, 12, 13, 14) || !s.all { it in '0'..'9' }) return false
    val d = s.reversed()
    var sum = 0
    for (i in 1 until d.length) sum += (d[i] - '0') * (if (i % 2 == 1) 3 else 1)
    return (10 - sum % 10) % 10 == d[0] - '0'
}

/** Один и тот же товарный код в разной записи: UPC-A (12) и EAN-13 с нулём впереди — это один код. */
fun barcodeVariants(code: String): List<String> {
    val c = code.trim()
    if (c.isEmpty() || !c.all { it in '0'..'9' }) return listOf(c)
    val core = c.trimStart('0')
    if (core.isEmpty()) return listOf(c)
    val out = linkedSetOf(c, core)
    for (len in intArrayOf(8, 12, 13, 14)) if (len >= core.length) out.add(core.padStart(len, '0'))
    return out.toList()
}

fun sameBarcode(a: String, b: String): Boolean =
    a.isNotBlank() && b.isNotBlank() && (a.trim() == b.trim() || b.trim() in barcodeVariants(a))

/** Сколько раз подряд (с паузой между кадрами) код должен прочитаться одинаково, чтобы считаться верным. */
private const val CONFIRM_GAP_MS = 400L
private const val CONFIRM_WINDOW_MS = 3000L
/** Непрерывный режим: тот же код считается снова, только если он пропал из кадра на это время. */
private const val REARM_MS = 600L

/** Из результатов кадра берём только код, у которого сходится контрольная цифра (EAN/UPC), — ошибочные чтения отбрасываются. */
private fun validValue(list: List<Barcode>, any: Boolean = false): String? =
    // на этикетке возврата несколько штрих-кодов: номер AB берётся раньше остальных
    list.firstNotNullOfOrNull { it.rawValue?.trim()?.takeIf { v -> ReturnRef.find(v) != null } } ?: if (any) {
    list.firstNotNullOfOrNull { it.rawValue?.trim()?.takeIf { v -> v.isNotEmpty() } }
} else list.firstOrNull { b ->
    val v = b.rawValue?.trim()
    v != null && v.isNotEmpty() && (
        (b.format != Barcode.FORMAT_EAN_13 && b.format != Barcode.FORMAT_EAN_8 && b.format != Barcode.FORMAT_UPC_A) || gtinOk(v)
        )
}?.rawValue?.trim()?.let { Gs1.gtin(it) ?: it }

private fun ownerOf(ctx: android.content.Context): LifecycleOwner? {
    var c: android.content.Context? = ctx
    while (c is android.content.ContextWrapper) {
        if (c is LifecycleOwner) return c
        c = c.baseContext
    }
    return null
}

/** Контрольная цифра GS1 (EAN-8, UPC-A, EAN-13, ITF-14): защита от «выдумок» ИИ. */
private fun gs1Valid(code: String): Boolean {
    if (code.length !in listOf(8, 12, 13, 14) || !code.all { it.isDigit() }) return false
    val d = code.map { it - '0' }
    var sum = 0
    for (i in 0 until d.size - 1) {
        val fromRight = d.size - 1 - i
        sum += d[i] * (if (fromRight % 2 == 1) 3 else 1)
    }
    return (10 - sum % 10) % 10 == d.last()
}

/** Кадр с камеры → JPEG до 1600 px по длинной стороне, с учётом поворота. */
private fun jpegFromProxy(proxy: ImageProxy): ByteArray {
    val buf = proxy.planes[0].buffer
    val raw = ByteArray(buf.remaining()).also { buf.get(it) }
    val rot = proxy.imageInfo.rotationDegrees
    val bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return raw
    val m = android.graphics.Matrix()
    if (rot != 0) m.postRotate(rot.toFloat())
    val k = 1600f / maxOf(bmp.width, bmp.height)
    if (k < 1f) m.postScale(k, k)
    val out = android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    val bos = java.io.ByteArrayOutputStream()
    out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, bos)
    return bos.toByteArray()
}

private const val AI_BARCODE_PROMPT =
    "На фото штрих-код (возможно, плохо читаемый, изогнутый или блестящий). Считай цифры, напечатанные под штрихами, " +
        "и/или распознай сами штрихи. Если кодов несколько — верни самый крупный и чёткий. " +
        "Ответь ТОЛЬКО цифрами кода без пробелов и пояснений. Если код разобрать нельзя — ответь словом NONE. Ничего не выдумывай."

@Composable
fun ScannerScreen(
    prefs: Prefs,
    onResult: (String) -> Unit,
    onClose: () -> Unit,
    onlyQr: Boolean = false,
    /** true — сканер не закрывается после кода: каждый код уходит в onResult, пока не нажмут «Закрыть» */
    continuous: Boolean = false,
    /** подпись сверху (для непрерывного режима: что добавилось) */
    status: String = "",
    /** не null — полоса внизу экрана сканера (например, срок годности последнего товара) */
    bottomContent: (@Composable () -> Unit)? = null,
    /** false — код не сверяется с «Регистром» (когда сканируют в сам регистр) */
    watchRegister: Boolean = true,
    /** true — без фильтра: все типы кодов, значение отдаётся как есть */
    anyCode: Boolean = false,
    /** true — открыт список заказов: ищем номер возврата AB, коды маршрута DHL пропускаем, «Снимок» читает номер текстом */
    returnRef: Boolean = false
) {
    val context = LocalContext.current
    val wantRef by rememberUpdatedState(returnRef)
    // каждый код с камеры сверяется с «Регистром», потом уходит в окно, открывшее сканер
    val deliver: (String) -> Unit = { c ->
        if (watchRegister && !onlyQr) Register.check(context, c)
        onResult(c)
    }
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }
    LaunchedEffect(Unit) {
        if (!hasPermission) launcher.launch(Manifest.permission.CAMERA)
    }
    BackHandler(onBack = onClose)

    if (!hasPermission) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Нужен доступ к камере")
            Spacer(Modifier.height(12.dp))
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Разрешить") }
            TextButton(onClick = onClose) { Text("Закрыть") }
        }
        return
    }

    val executor = remember { Executors.newSingleThreadExecutor() }
    val done = remember { AtomicBoolean(false) }
    val alive = remember { AtomicBoolean(true) }
    // двойная проверка: код принимается, только когда два чтения подряд (с паузой) совпали
    val cand = remember { arrayOf<String?>(null) }
    val candAt = remember { longArrayOf(0L) }
    var hint by remember { mutableStateOf("") }
    val lastOk = remember { arrayOf<String?>(null) }
    val lastSeen = remember { longArrayOf(0L) }
    val scannerRef = remember { arrayOfNulls<com.google.mlkit.vision.barcode.BarcodeScanner>(1) }
    val captureRef = remember { arrayOfNulls<ImageCapture>(1) }
    var aiBusy by remember { mutableStateOf(false) }
    // фонарик, 3 режима: 0 — выключен, 1 — включён сразу и постоянно, 2 — включится через 5 секунд (в темноте код не читается)
    val torchPrefs = remember { context.getSharedPreferences("scanner_ui", android.content.Context.MODE_PRIVATE) }
    var torchMode by remember { mutableIntStateOf(torchPrefs.getInt("torch_mode", 0).coerceIn(0, 2)) }
    val cameraRef = remember { arrayOfNulls<Camera>(1) }
    var cameraReady by remember { mutableStateOf(false) }
    var torchAvailable by remember { mutableStateOf(false) }
    LaunchedEffect(torchMode, cameraReady) {
        if (!cameraReady) return@LaunchedEffect
        val cam = cameraRef[0] ?: return@LaunchedEffect
        fun torch(on: Boolean) { try { cam.cameraControl.enableTorch(on) } catch (e: Exception) { } }
        when (torchMode) {
            0 -> torch(false)
            1 -> torch(true)
            else -> {
                torch(false)
                delay(5000)
                if (alive.get()) torch(true)
            }
        }
    }
    val mainH = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    // Порядок важен: сначала отвязать камеру, потом гасить поток, иначе кадр уходит в закрытый executor и приложение падает.
    DisposableEffect(Unit) {
        onDispose {
            alive.set(false)
            try {
                ProcessCameraProvider.getInstance(context).get().unbindAll()
            } catch (e: Exception) {
            }
            executor.shutdown()
            try { scannerRef[0]?.close() } catch (e: Exception) {}
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val previewView = PreviewView(ctx)
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener({
                  try {
                    if (!alive.get()) return@addListener
                    val provider = providerFuture.get()
                    val preview = Preview.Builder().build()
                    preview.setSurfaceProvider(previewView.surfaceProvider)

                    val codes = if (onlyQr) listOf(Barcode.FORMAT_QR_CODE) else if (anyCode) emptyList() else prefs.formats.toList()
                    val options = BarcodeScannerOptions.Builder().apply {
                        if (codes.isEmpty()) setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                        else setBarcodeFormats(codes.first(), *codes.drop(1).toIntArray())
                    }.build()
                    val scanner = BarcodeScanning.getClient(options)
                    scannerRef[0] = scanner

                    // по умолчанию кадр анализируется в 640×480 — тонкие полосы EAN на изогнутом пакете сливаются; берём Full HD
                    val hiRes = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(android.util.Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        )
                        .build()
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(hiRes)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(executor) { proxy ->
                        val media = proxy.image
                        if (media != null && !done.get() && alive.get()) {
                            try {
                                val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                                scanner.process(image)
                                    .addOnSuccessListener { result ->
                                        // на списке заказов длинные цифровые коды DHL (12, 14, 20 знаков) не нужны
                                        val value = validValue(result, anyCode)?.takeUnless { v ->
                                            wantRef && v.length >= 12 && v.length != 13 && v.all { it.isDigit() }
                                        }
                                        if (alive.get() && !done.get()) {
                                            val now = SystemClock.elapsedRealtime()
                                            if (value == null) {
                                                // код пропал из кадра — следующий такой же код снова считается
                                                if (continuous && now - lastSeen[0] > REARM_MS) lastOk[0] = null
                                            } else {
                                                lastSeen[0] = now
                                                if (continuous && value == lastOk[0]) {
                                                    // тот же код всё ещё в кадре — второй раз не считаем
                                                } else if (cand[0] != value || now - candAt[0] > CONFIRM_WINDOW_MS) {
                                                    // первое чтение (или другое значение) — запоминаем и ждём подтверждения
                                                    cand[0] = value
                                                    candAt[0] = now
                                                    hint = "Проверяю код…"
                                                } else if (now - candAt[0] >= CONFIRM_GAP_MS) {
                                                    if (continuous) {
                                                        cand[0] = null
                                                        lastOk[0] = value
                                                        hint = ""
                                                        deliver(value)
                                                    } else if (done.compareAndSet(false, true)) {
                                                        deliver(value)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    .addOnCompleteListener { proxy.close() }
                            } catch (e: Exception) {
                                proxy.close()
                            }
                        } else {
                            proxy.close()
                        }
                    }

                    val owner = ownerOf(ctx)
                    if (owner == null) { onClose(); return@addListener }
                    val selector = if (prefs.useFront && provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA))
                        CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                    provider.unbindAll()
                    val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build()
                    captureRef[0] = capture
                    val camera = try {
                        provider.bindToLifecycle(owner, selector, preview, analysis, capture)
                    } catch (e: Exception) {
                        // телефон не тянет три потока сразу — работаем без кнопки «Снимок»
                        captureRef[0] = null
                        provider.unbindAll()
                        provider.bindToLifecycle(owner, selector, preview, analysis)
                    }
                    cameraRef[0] = camera
                    torchAvailable = try { camera.cameraInfo.hasFlashUnit() } catch (e: Exception) { false }
                    cameraReady = true
                    // тап по экрану — навести фокус на штрих-код
                    previewView.setOnTouchListener { v, ev ->
                        if (ev.action == MotionEvent.ACTION_UP) {
                            try {
                                val pt = previewView.meteringPointFactory.createPoint(ev.x, ev.y)
                                camera.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
                            } catch (e: Exception) { }
                            v.performClick()
                        }
                        true
                    }
                  } catch (e: Exception) {
                    // камера занята или недоступна – закрываем сканер, а не роняем приложение
                    onClose()
                  }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            }
        )
        if (hint.isNotEmpty()) {
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).padding(start = 32.dp, end = 32.dp, bottom = if (bottomContent != null) 190.dp else 104.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.6f)
            ) {
                Text(hint, color = Color.White, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        if (status.isNotEmpty()) {
            Surface(
                modifier = Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 20.dp, end = 120.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                color = Color.Black.copy(alpha = 0.6f)
            ) {
                Text(status, color = Color.White, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp), maxLines = 3)
            }
        }
        Button(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)
        ) { Text(if (continuous) "Готово" else "Закрыть") }
        if (torchAvailable) {
            val tm = torchMode
            Button(
                onClick = {
                    val next = (tm + 1) % 3
                    torchMode = next
                    torchPrefs.edit().putInt("torch_mode", next).apply()
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (tm == 0) Color.DarkGray else Color(0xFFFFB300),
                    contentColor = if (tm == 0) Color.White else Color.Black
                ),
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = if (bottomContent != null) 118.dp else 32.dp)
            ) { Text(when (tm) { 0 -> "Фонарик: выкл"; 1 -> "Фонарик: вкл"; else -> "Фонарик: через 5 с" }) }
        }
        if (!onlyQr) {
            // «Снимок»: плохой штрих-код не читается — снимок уходит ИИ, он возвращает цифры кода
            Button(
                enabled = !aiBusy,
                onClick = {
                    if (!wantRef && !AiCfg.ready(context)) { hint = "Ключ ИИ не настроен (Ещё → Настройки)"; return@Button }
                    val cap = captureRef[0]
                    if (cap == null) { hint = "Снимок на этом телефоне недоступен"; return@Button }
                    aiBusy = true
                    hint = "Снимаю…"
                    cap.takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            hint = if (wantRef) "Читаю номер AB…" else "ИИ распознаёт код…"
                            val textRef = wantRef
                            Thread {
                                var msg = ""
                                var found: String? = null
                                try {
                                    val jpg = try { jpegFromProxy(image) } finally { image.close() }
                                    if (textRef) {
                                        // номер читает сам телефон с напечатанного текста, без ИИ
                                        val bmp = android.graphics.BitmapFactory.decodeByteArray(jpg, 0, jpg.size)
                                        val ocr = com.google.mlkit.vision.text.TextRecognition.getClient(
                                            com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS
                                        )
                                        val text = try {
                                            com.google.android.gms.tasks.Tasks.await(ocr.process(InputImage.fromBitmap(bmp, 0))).text
                                        } finally { ocr.close() }
                                        found = ReturnRef.find(text)
                                        if (found == null) msg = "Номер AB не виден — снимите ближе"
                                    } else {
                                    val ans = Ai.task(context, "barcode", org.json.JSONObject(), jpg, json = false) { AI_BARCODE_PROMPT }
                                    val digits = Regex("\\d[\\d\\s-]{6,20}\\d").find(ans)?.value?.filter { it.isDigit() }.orEmpty()
                                    msg = when {
                                        digits.isEmpty() -> "ИИ не смог разобрать код — снимите ближе и без бликов"
                                        !gs1Valid(digits) -> "ИИ прочитал $digits, но контрольная цифра не сходится — снимите ещё раз"
                                        else -> { found = digits; "" }
                                    }
                                    }
                                } catch (e: Exception) {
                                    msg = "Ошибка ИИ: " + (e.message ?: e.javaClass.simpleName)
                                }
                                mainH.post {
                                    aiBusy = false
                                    val code = found
                                    if (!alive.get()) return@post
                                    if (code == null) hint = msg
                                    else if (continuous) { hint = ""; deliver(code) }
                                    else if (done.compareAndSet(false, true)) deliver(code)
                                }
                            }.start()
                        }
                        override fun onError(exception: ImageCaptureException) {
                            aiBusy = false
                            hint = "Не удалось снять: " + (exception.message ?: "")
                        }
                    })
                },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (bottomContent != null) 118.dp else 32.dp)
            ) { Text(if (aiBusy) "ИИ…" else "Снимок") }
        }
        if (bottomContent != null) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) { bottomContent() }
        }
    }
}
