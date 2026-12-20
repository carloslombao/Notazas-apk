package com.notazas.mobil.ui.componentes

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import retrofit2.HttpException
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage

/**
 * Unha imaxe a pantalla completa con zoom: pellizco con dous dedos, dobre toque (ampliar / volver
 * ao tamaño normal) e arrastre cando está ampliada. Pensado para ler con calma, por exemplo, o
 * nome manuscrito dun alumno nunha foto de traballo sen QR.
 */
@Composable
fun VisorImaxe(
    url: String?,
    onPechar: () -> Unit,
    descricion: String = "Foto ampliada",
    onEliminar: (suspend () -> Unit)? = null
) {
    Dialog(onDismissRequest = onPechar, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var escala by remember { mutableFloatStateOf(1f) }
        var desprazamento by remember { mutableStateOf(Offset.Zero) }

        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val ancho = constraints.maxWidth.toFloat()
            val alto = constraints.maxHeight.toFloat()

            // O desprazamento limítase ao que se amplia, para non perder a imaxe fóra da pantalla.
            fun limitar(o: Offset, e: Float): Offset {
                val maxX = (e - 1f) * ancho / 2f
                val maxY = (e - 1f) * alto / 2f
                return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
            }

            AsyncImage(
                model = url,
                contentDescription = descricion,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = {
                            if (escala > 1f) {
                                escala = 1f
                                desprazamento = Offset.Zero
                            } else {
                                escala = 2.5f
                            }
                        })
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val novaEscala = (escala * zoom).coerceIn(1f, 6f)
                            escala = novaEscala
                            desprazamento = if (novaEscala > 1f) limitar(desprazamento + pan, novaEscala) else Offset.Zero
                        }
                    }
                    .graphicsLayer(
                        scaleX = escala, scaleY = escala,
                        translationX = desprazamento.x, translationY = desprazamento.y
                    )
            )

            if (onEliminar != null) {
                Box(Modifier.align(Alignment.TopStart).padding(12.dp)) {
                    BotonEliminarFoto(descricion, onEliminar)
                }
            }
            IconButton(
                onClick = onPechar,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Pechar", tint = Color.White)
            }

            Text(
                "Pellizca ou toca dúas veces para ampliar",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.75f),
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)
            )
        }
    }
}

@Composable
internal fun BotonEliminarFoto(descricion: String, onEliminar: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirmar by remember { mutableStateOf(false) }
    var borrando by remember { mutableStateOf(false) }
    var erro by remember { mutableStateOf<String?>(null) }
    IconButton(onClick = { erro = null; confirmar = true },
        modifier = Modifier.clip(CircleShape).background(Color.Black.copy(alpha = 0.6f))) {
        Icon(Icons.Filled.Delete, contentDescription = "Eliminar foto", tint = Color.White)
    }
    if (confirmar) AlertDialog(
        onDismissRequest = { if (!borrando) confirmar = false },
        title = { Text("Eliminar esta foto de Notazas?") },
        text = {
            Text(erro ?: "$descricion\n\nEliminarase só esta foto. Conservaranse a nota, as demais fotos e o orixinal da galería.")
        },
        confirmButton = {
            TextButton(enabled = !borrando && erro == null, onClick = {
                if (borrando) return@TextButton
                borrando = true
                scope.launch {
                    try {
                        onEliminar()
                        confirmar = false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        erro = when ((e as? HttpException)?.code()) {
                            403 -> "Non tes permiso para eliminar esta foto."
                            404, 405 -> "Non se atopou a foto ou falta actualizar o servidor de Notazas."
                            409 -> "A foto cambiou ou está en sincronización. Abre de novo o traballo."
                            else -> "Non se puido confirmar a eliminación. Revisa a foto no caderno."
                        }
                    } finally {
                        borrando = false
                    }
                }
            }) { Text(if (borrando) "Eliminando…" else "Eliminar", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(enabled = !borrando, onClick = { confirmar = false }) {
                Text(if (erro == null) "Cancelar" else "Pechar")
            }
        }
    )
}
