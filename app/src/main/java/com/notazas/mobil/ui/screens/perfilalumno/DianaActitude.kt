package com.notazas.mobil.ui.screens.perfilalumno

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.notazas.mobil.datos.modelos.ActitudeSemanalOut
import com.notazas.mobil.datos.modelos.AspectoActitudeOut
import kotlin.math.*

internal fun mediasDiana(aspectos: List<AspectoActitudeOut>, semanas: List<ActitudeSemanalOut>) =
    aspectos.map { a ->
        semanas.flatMap { it.detalles }.filter { it.aspecto_id == a.id && it.valor in 1..5 }
            .map { it.valor }.takeIf { it.isNotEmpty() }?.average()
    }

internal enum class Lado { ARRIBA, ABAIXO, ESQUERDA, DEREITA }

internal fun etiquetasDiana(n: Int): Map<Lado, List<Int>> {
    fun medio(i: Int) = (i + 0.5) * 2 * PI / n - PI / 2
    return (0 until n).groupBy { i ->
        val a = medio(i)
        when {
            n == 1 || sin(a) < -0.55 -> Lado.ARRIBA
            sin(a) > 0.55 -> Lado.ABAIXO
            cos(a) < 0 -> Lado.ESQUERDA
            else -> Lado.DEREITA
        }
    }.mapValues { (lado, indices) ->
        indices.sortedBy { i ->
            if (lado == Lado.ARRIBA || lado == Lado.ABAIXO) cos(medio(i)) else sin(medio(i))
        }
    }
}

private fun cor(i: Int) = PALETA_ASPECTOS[i % PALETA_ASPECTOS.size]

@Composable
private fun Etiqueta(nome: String, i: Int, modifier: Modifier) {
    Column(modifier.padding(2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(nome, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center)
        Spacer(Modifier.padding(top = 3.dp).height(3.dp).width(28.dp).background(cor(i), RoundedCornerShape(3.dp)))
    }
}

@Composable
internal fun DianaActitude(aspectos: List<AspectoActitudeOut>, semanas: List<ActitudeSemanalOut>) {
    if (aspectos.isEmpty() || semanas.isEmpty()) return
    var ultima by rememberSaveable { mutableStateOf(false) }
    val medias = mediasDiana(aspectos, if (ultima) listOf(semanas.maxBy { it.semana }) else semanas)
    val lados = remember(aspectos.size) { etiquetasDiana(aspectos.size) }
    val lateral = Lado.ESQUERDA in lados || Lado.DEREITA in lados
    @Composable fun banda(lado: Lado) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            lados[lado]?.forEach { i -> Etiqueta(aspectos[i].nome, i, Modifier.weight(1f)) }
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Diana de actitude", style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (ultima) "Última semana rexistrada" else "Media das semanas", modifier = Modifier.weight(1f))
            Switch(checked = ultima, onCheckedChange = { ultima = it })
        }
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(vertical = 10.dp)) {
            banda(Lado.ARRIBA)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val diametro = maxWidth * (if (lateral) 0.54f else 0.82f)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    if (lateral) Column(Modifier.weight(1f).heightIn(min = diametro), verticalArrangement = Arrangement.SpaceEvenly) {
                        lados[Lado.ESQUERDA]?.forEach { i -> Etiqueta(aspectos[i].nome, i, Modifier.fillMaxWidth()) }
                    }
                    Canvas(Modifier.size(diametro)) {
                        val r = size.minDimension / 2.2f
                        val paso = 360f / medias.size
                        val guia = Color(0xFF273444)
                        val ancho = (r / 80f).coerceAtLeast(1.dp.toPx())
                        drawCircle(Color(0xFFFAFBFD), r)
                        medias.forEachIndexed { i, v ->
                            if (v != null) {
                                val raio = r * v.toFloat() / 5
                                drawArc(cor(i), -90f + paso * i, paso, true,
                                    center - Offset(raio, raio), Size(raio * 2, raio * 2))
                            }
                        }
                        for (n in 1..5) drawCircle(guia, r * n / 5, style = Stroke(ancho))
                        if (medias.size > 1) medias.indices.forEach { i ->
                            val a = 2 * PI * i / medias.size - PI / 2
                            val fin = Offset(cos(a).toFloat(), sin(a).toFloat()) * (1.07f * r)
                            drawLine(guia, center, center + fin, ancho)
                        }
                    }
                    if (lateral) Column(Modifier.weight(1f).heightIn(min = diametro), verticalArrangement = Arrangement.SpaceEvenly) {
                        lados[Lado.DEREITA]?.forEach { i -> Etiqueta(aspectos[i].nome, i, Modifier.fillMaxWidth()) }
                    }
                }
            }
            banda(Lado.ABAIXO)
        }
        aspectos.forEachIndexed { i, a ->
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(cor(i), RoundedCornerShape(4.dp)))
                Text(a.nome, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium)
                Text(medias[i]?.let { "%.2f / 5".format(it) } ?: "Sen datos", fontWeight = FontWeight.Bold)
            }
        }
    }
}
