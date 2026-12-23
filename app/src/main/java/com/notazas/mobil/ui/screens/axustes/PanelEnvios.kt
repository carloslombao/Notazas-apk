package com.notazas.mobil.ui.screens.axustes

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.notazas.mobil.datos.offline.EstadoEnvios
import com.notazas.mobil.datos.offline.ResumoEnvios
import kotlinx.coroutines.delay

@Composable
internal fun PanelEnvios(actualizar: Boolean) {
    val c = LocalContext.current
    var aberto by remember { mutableStateOf(false) }
    var resumo by remember { mutableStateOf<ResumoEnvios?>(null) }
    LaunchedEffect(actualizar, aberto) {
        do {
            resumo = EstadoEnvios.resumo(c)
            delay(5000)
        } while (aberto || resumo?.fotos?.isNotEmpty() == true || resumo?.traballos?.isNotEmpty() == true)
    }
    resumo?.let { r ->
        TextButton(onClick = { aberto = !aberto }) {
            Text("${r.notas.size} materias · ${r.traballos.size} traballos · ${r.fotos.size} fotos pendentes · " + if (aberto) "Ocultar" else "Ver detalle")
        }
        r.avisos.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
        if (aberto) {
            Text("Últimas confirmacións", style = MaterialTheme.typography.titleSmall)
            r.datas.forEach { Text(it) }
            if (r.notas.isNotEmpty()) Text("Notas e avaliacións", style = MaterialTheme.typography.titleSmall)
            r.notas.forEach { Text(it) }
            if (r.traballos.isNotEmpty()) Text("Traballos pendentes do servidor", style = MaterialTheme.typography.titleSmall)
            r.traballos.forEach { Text(it) }
            if (r.fotos.isNotEmpty()) Text("Fotos por enviar ou revisar", style = MaterialTheme.typography.titleSmall)
            r.fotos.groupingBy { it }.eachCount().forEach { (nome, n) -> Text("$nome × $n") }
        }
    }
}
