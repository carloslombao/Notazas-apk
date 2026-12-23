package com.notazas.mobil.ui.screens.probas

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.notazas.mobil.datos.fotos.DestinoFoto
import com.notazas.mobil.datos.modelos.Rubrica

@Composable
internal fun RevisarCaptura(
    destino: DestinoFoto, foto: RevisionFoto, modelo: Rubrica?, adicionais: Set<String>,
    anteriores: List<Int>?, gardando: Boolean, aviso: String?,
    aplicar: (RevisionFoto, Set<String>, List<Int>?, () -> Unit) -> Unit,
    pechar: () -> Unit, repetir: () -> Unit
) {
    var valores by rememberSaveable(foto.ficheiro.name) {
        mutableStateOf(anteriores ?: List(modelo?.items?.size ?: 0) { 0 })
    }
    var equipo by remember { mutableStateOf(false) }
    var seleccion by rememberSaveable(foto.ficheiro.name) { mutableStateOf(listOf<String>()) }
    val novos = seleccion.toSet() - adicionais
    val modificada = valores.any { it != 0 } && valores != anteriores
    val completa = modelo?.nota(valores) != null
    val enviar = completa && modificada
    AlertDialog(
        onDismissRequest = { if (!gardando) pechar() },
        title = { Text("${foto.datos.alumno} · ${foto.datos.traballo}", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                AsyncImage(model = foto.jpeg, contentDescription = "Foto gardada",
                    modifier = Modifier.fillMaxWidth().height(150.dp))
                TextButton(enabled = !gardando, onClick = { equipo = !equipo }) {
                    Text("Asignar a máis alumnos (${adicionais.size + novos.size})")
                }
                if (equipo) {
                    Text("Compártese a foto. A valoración é individual para ${foto.datos.alumno}.", style = MaterialTheme.typography.bodySmall)
                    destino.alumnos.toList().sortedBy { it.second }.forEach { (qr, nome) ->
                        if (qr != foto.datos.qr) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = qr in adicionais || qr in seleccion, enabled = !gardando && qr !in adicionais,
                                onCheckedChange = { seleccion = if (it) seleccion + qr else seleccion - qr })
                            Text(if (destino.alumnos.values.count { it == nome } > 1) "$nome · ${qr.takeLast(4)}" else nome)
                        }
                    }
                }
                if (modelo != null) EstrelasRubrica(modelo, valores) { if (!gardando) valores = it }
                if (aviso != null) Text(aviso, style = MaterialTheme.typography.bodySmall)
                if (adicionais.isEmpty() && novos.isEmpty() && !modificada) {
                    TextButton(onClick = repetir, enabled = !gardando) { Text("Repetir foto") }
                    Text("Se xa comezou o envío, conservaranse as dúas fotos.", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        dismissButton = { TextButton(onClick = pechar, enabled = !gardando) { Text("Volver") } },
        confirmButton = {
            Button(enabled = !gardando && (!modificada || completa) && (enviar || novos.isNotEmpty()),
                onClick = { aplicar(foto, novos, valores.takeIf { enviar }, pechar) }) {
                Text(if (gardando) "Gardando…" else "Gardar")
            }
        }
    )
}
