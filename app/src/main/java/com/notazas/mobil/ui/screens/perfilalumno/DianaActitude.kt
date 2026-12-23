package com.notazas.mobil.ui.screens.perfilalumno

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.notazas.mobil.datos.modelos.ActitudeSemanalOut
import com.notazas.mobil.datos.modelos.AspectoActitudeOut
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun mediasDiana(aspectos: List<AspectoActitudeOut>, semanas: List<ActitudeSemanalOut>) =
    aspectos.map { a ->
        semanas.flatMap { it.detalles }.filter { it.aspecto_id == a.id && it.valor in 1..5 }
            .map { it.valor }.takeIf { it.isNotEmpty() }?.average()
    }

@Composable
internal fun DianaActitude(aspectos: List<AspectoActitudeOut>, semanas: List<ActitudeSemanalOut>) {
    if (aspectos.isEmpty() || semanas.isEmpty()) return
    var ultima by rememberSaveable { mutableStateOf(false) }
    val medias = mediasDiana(aspectos, if (ultima) semanas.takeLast(1) else semanas)
    val cor = MaterialTheme.colorScheme.primary
    val guia = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Text("Diana de actitude", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (ultima) "Última semana rexistrada" else "Media das semanas", modifier = Modifier.weight(1f))
            Switch(checked = ultima, onCheckedChange = { ultima = it })
        }
        Canvas(Modifier.size(232.dp).align(Alignment.CenterHorizontally)) {
            val paso = size.minDimension / 12f
            fun punto(j: Int, valor: Double): Offset {
                val angulo = 2 * PI * j / medias.size - PI / 2
                return center + Offset((cos(angulo) * paso * valor).toFloat(), (sin(angulo) * paso * valor).toFloat())
            }
            for (i in 5 downTo 1) {
                drawCircle(cor.copy(alpha = 0.035f), paso * i)
                drawCircle(guia, paso * i, style = Stroke(1.dp.toPx()))
            }
            val texto = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = cor.toArgb()
                textSize = 12.dp.toPx()
                textAlign = android.graphics.Paint.Align.CENTER
                isFakeBoldText = true
            }
            medias.indices.forEach { j ->
                drawLine(guia, center, punto(j,5.0), 1.dp.toPx())
                val pos = punto(j,5.6)
                drawContext.canvas.nativeCanvas.drawText((j+1).toString(), pos.x, pos.y + 4.dp.toPx(), texto)
            }
            if (medias.size >= 3 && medias.all { it != null }) {
                val poligono = Path()
                medias.forEachIndexed { j, v ->
                    val p = punto(j, checkNotNull(v))
                    if (j == 0) poligono.moveTo(p.x,p.y) else poligono.lineTo(p.x,p.y)
                }
                poligono.close()
                drawPath(poligono, cor.copy(alpha = 0.18f))
                drawPath(poligono, cor, style = Stroke(2.dp.toPx()))
            }
            medias.forEachIndexed { j, v -> if (v != null) drawCircle(cor, 4.dp.toPx(), punto(j,v)) }
        }
        aspectos.forEachIndexed { i, a ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text("${i+1}. ${a.nome}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(medias[i]?.let { "%.2f / 5".format(it) } ?: "Sen datos", color = cor)
            }
        }
        Text("O bordo exterior indica 5. Só se contan os aspectos avaliados.", style = MaterialTheme.typography.bodySmall)
    }
}
