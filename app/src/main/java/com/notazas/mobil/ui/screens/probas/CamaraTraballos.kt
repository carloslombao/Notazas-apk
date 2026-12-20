package com.notazas.mobil.ui.screens.probas

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.notazas.mobil.datos.fotos.DestinoFoto
import com.notazas.mobil.datos.fotos.lerQr
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream

internal val opcionsQr = BarcodeScannerOptions.Builder()
    .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
    .build()

private data class Lectura(val uid: String, val zona: Rect, val instante: Long)

@Composable
internal fun CamaraTraballos(
    destino: DestinoFoto,
    pendentes: Int,
    gardando: Boolean,
    aviso: String?,
    onFoto: (ImageProxy, String) -> Unit,
    onErro: () -> Unit,
    onPechar: () -> Unit
) {
    val contexto = LocalContext.current
    var permiso by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(contexto, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED)
    }
    val pedir = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permiso = it }
    LaunchedEffect(Unit) { if (!permiso) pedir.launch(Manifest.permission.CAMERA) }
    var disparando by remember { mutableStateOf(false) }
    val ocupada = disparando || gardando
    val pechar = { if (!ocupada) onPechar() }

    Dialog(onDismissRequest = pechar, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(destino.traballo, Modifier.weight(1f), color = Color.White, maxLines = 1)
                TextButton(onClick = pechar, enabled = !ocupada) { Text("Rematar", color = Color.White) }
            }
            if (!permiso) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Button(onClick = { pedir.launch(Manifest.permission.CAMERA) }) { Text("Permitir cámara") }
                }
                return@Column
            }
            val horizontal = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            val ciclo = LocalLifecycleOwner.current
            val executor = remember { ContextCompat.getMainExecutor(contexto) }
            val controlador = remember { LifecycleCameraController(contexto) }
            val vista = remember { PreviewView(contexto).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FIT_CENTER
            } }
            var lectura by remember { mutableStateOf<Lectura?>(null) }
            var mensaxe by remember { mutableStateOf("Enfoca o QR da mesa") }
            var lista by remember { mutableStateOf(false) }
            val bloqueada by rememberUpdatedState(ocupada)

            DisposableEffect(ciclo, destino) {
                val lector = BarcodeScanning.getClient(opcionsQr)
                var activa = true
                val observador = LifecycleEventObserver { _, evento ->
                    if (evento == Lifecycle.Event.ON_PAUSE) lectura = null
                }
                ciclo.lifecycle.addObserver(observador)
                try {
                    controlador.setEnabledUseCases(CameraController.IMAGE_CAPTURE or CameraController.IMAGE_ANALYSIS)
                    controlador.setImageAnalysisAnalyzer(executor, MlKitAnalyzer(
                        listOf(lector), ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED, executor
                    ) { resultado ->
                        if (!activa || bloqueada || !ciclo.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            return@MlKitAnalyzer
                        }
                        val codigos = resultado.getValue(lector).orEmpty()
                        val unico = codigos.singleOrNull()
                        val uid = lerQr(unico?.rawValue, destino.alumnos)
                        val zona = unico?.boundingBox
                        lectura = if (uid != null && zona != null &&
                            Rect(0, 0, vista.width, vista.height).contains(zona)
                        ) Lectura(uid, zona, SystemClock.elapsedRealtime()) else null
                        mensaxe = when {
                            codigos.size > 1 -> "Enfoca un só QR"
                            unico != null && uid == null -> "QR alleo ao grupo ou descoñecido"
                            else -> "Enfoca o QR da mesa"
                        }
                    })
                    vista.controller = controlador
                    controlador.bindToLifecycle(ciclo)
                    val inicio = controlador.initializationFuture
                    inicio.addListener({
                        if (activa) {
                            lista = runCatching { inicio.get() }.isSuccess
                            if (!lista) mensaxe = "Non se puido abrir a cámara"
                        }
                    }, executor)
                } catch (_: Exception) {
                    mensaxe = "Non se puido abrir a cámara"
                }
                onDispose {
                    activa = false
                    ciclo.lifecycle.removeObserver(observador)
                    controlador.clearImageAnalysisAnalyzer()
                    vista.controller = null
                    controlador.unbind()
                    lector.close()
                }
            }

            // CameraX actualiza a rotación da captura. A caixa do QR anterior
            // xa non corresponde ás coordenadas da nova vista.
            LaunchedEffect(horizontal) { lectura = null }

            // Se o fluxo de imaxes se interrompe tampouco se conserva o último alumno.
            LaunchedEffect(lectura) {
                delay(700)
                lectura = null
            }
            val actual = lectura
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(factory = { vista }, modifier = Modifier.fillMaxSize())
                if (actual != null) {
                    val zona = actual.zona
                    Text(
                        destino.alumnos.getValue(actual.uid),
                        modifier = Modifier.layout { medible, limites ->
                            val etiqueta = medible.measure(limites.copy(minWidth = 0, minHeight = 0))
                            val x = if (zona.right + etiqueta.width <= limites.maxWidth) zona.right else zona.left - etiqueta.width
                            val y = if (x < 0) zona.top - etiqueta.height else zona.centerY() - etiqueta.height / 2
                            layout(limites.maxWidth, limites.maxHeight) {
                                etiqueta.place(x.coerceAtLeast(0), y.coerceIn(0, limites.maxHeight - etiqueta.height))
                            }
                        }.background(Color(0xFF006C49), RoundedCornerShape(12.dp)).padding(8.dp),
                        fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2
                    )
                }
            }
            val estado = if (ocupada) "Gardando…" else actual?.let { destino.alumnos.getValue(it.uid) } ?: mensaxe
            val envio = listOfNotNull(aviso, "Pendentes de envío: $pendentes").joinToString(" · ")
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (!horizontal) {
                    Text(estado, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2)
                    Text(envio, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(6.dp))
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    if (horizontal) Text(estado, Modifier.weight(1f).padding(end = 8.dp),
                        color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2)
                    FilledIconButton(
                        modifier = Modifier.size(if (horizontal) 60.dp else 72.dp),
                        shape = androidx.compose.foundation.shape.CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = Color.White, contentColor = Color.Black,
                            disabledContainerColor = Color.DarkGray, disabledContentColor = Color.LightGray
                        ),
                        enabled = lista && actual != null && !ocupada,
                        onClick = {
                            val seleccion = lectura
                            if (disparando || bloqueada || seleccion == null || seleccion.uid != actual?.uid ||
                                SystemClock.elapsedRealtime() - seleccion.instante > 700
                            ) return@FilledIconButton
                            disparando = true
                            lectura = null
                            try {
                                controlador.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                                    override fun onCaptureSuccess(image: ImageProxy) {
                                        onFoto(image, seleccion.uid)
                                        disparando = false
                                    }
                                    override fun onError(exception: ImageCaptureException) {
                                        disparando = false
                                        onErro()
                                    }
                                })
                            } catch (_: Exception) {
                                disparando = false
                                onErro()
                            }
                        }
                    ) {
                        Icon(Icons.Filled.PhotoCamera, contentDescription = "Sacar foto", modifier = Modifier.size(32.dp))
                    }
                    if (horizontal) Text(envio, Modifier.weight(1f).padding(start = 8.dp),
                        color = Color.LightGray, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                }
            }
        }
    }
}

/** En IO. Confirma tamén a foto fixa: entre o último fotograma e o disparo
 * o docente puido pasar xa á mesa seguinte. */
internal fun prepararFoto(imaxe: ImageProxy, destino: DestinoFoto, uid: String): ByteArray? {
    val graos = imaxe.imageInfo.rotationDegrees
    val orixinal = try { imaxe.toBitmap() } finally { imaxe.close() }
    val escala = minOf(1f, 2500f / maxOf(orixinal.width, orixinal.height))
    val matriz = Matrix().apply {
        postRotate(graos.toFloat())
        postScale(escala, escala)
    }
    val foto = Bitmap.createBitmap(orixinal, 0, 0, orixinal.width, orixinal.height, matriz, true)
    if (foto !== orixinal) orixinal.recycle()
    try {
        val lector = BarcodeScanning.getClient(opcionsQr)
        val codigos = try {
            Tasks.await(lector.process(InputImage.fromBitmap(foto, 0)))
        } finally {
            lector.close()
        }
        if (lerQr(codigos.singleOrNull()?.rawValue, destino.alumnos) != uid) return null
        return foto.comoJpeg()
    } finally {
        foto.recycle()
    }
}

internal fun Bitmap.comoJpeg(): ByteArray = ByteArrayOutputStream().use {
    check(compress(Bitmap.CompressFormat.JPEG, 88, it))
    it.toByteArray()
}
