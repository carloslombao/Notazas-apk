package com.notazas.mobil.ui.screens.probas

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.notazas.mobil.datos.modelos.ItemRubrica
import com.notazas.mobil.datos.modelos.Rubrica
import com.notazas.mobil.datos.rede.ApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream

private val formato = Json { prettyPrint = true }

@Composable
internal fun EditorRubrica(local: Boolean, iniciais: List<Rubrica>, onCambio: (Rubrica?, Boolean) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var modo by rememberSaveable { mutableStateOf("Sen rúbrica") }
    var nome by rememberSaveable { mutableStateOf("") }
    var nomes by rememberSaveable { mutableStateOf(listOf("")) }
    var pesos by rememberSaveable { mutableStateOf(listOf("1")) }
    var modelos by remember { mutableStateOf(iniciais) }
    var aviso by rememberSaveable { mutableStateOf("") }
    var exportar by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var dispoñible by remember { mutableStateOf(false) }
    var gardando by remember { mutableStateOf(false) }
    val sen = modo == "Sen rúbrica"
    val r = if (sen) null else runCatching {
        Rubrica(1, nome, nomes.mapIndexed { i, t -> ItemRubrica(t, pesos[i].toIntOrNull() ?: 0) }).normalizada()
    }.getOrNull()
    LaunchedEffect(r, sen) { onCambio(r, sen || r != null) }
    LaunchedEffect(Unit) {
        if (local) return@LaunchedEffect
        try {
            modelos = (ApiClient.servizo.rubricas() + iniciais).distinct()
            dispoñible = true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { aviso = "Non se puideron cargar os modelos. Revisa a conexión e actualiza o servidor." }
    }
    fun usar(tipo: String, modelo: Rubrica? = null) {
        modo = tipo
        nome = modelo?.nome.orEmpty()
        nomes = modelo?.items?.map { it.nome } ?: listOf("")
        pesos = modelo?.items?.map { it.peso.toString() } ?: listOf("1")
        aviso = ""
        menu = false
    }
    val gardar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(resolver.openOutputStream(uri)).bufferedWriter().use { it.write(exportar) }
                }
                aviso = "JSON exportado."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { aviso = "Non se puido exportar o JSON." }
        }
    }
    val importar = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                val modelo = withContext(Dispatchers.IO) {
                    val bytes = ByteArrayOutputStream()
                    checkNotNull(resolver.openInputStream(uri)).use { entrada ->
                        val parte = ByteArray(4096)
                        while (true) {
                            val n = entrada.read(parte)
                            if (n < 0) break
                            require(bytes.size() + n <= 65536)
                            bytes.write(parte, 0, n)
                        }
                    }
                    formato.decodeFromString<Rubrica>(bytes.toString("UTF-8")).normalizada()
                }
                usar("Importada", modelo)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { aviso = "JSON non válido. Revisa o modelo, os nomes e os pesos (máx. 64 KB)." }
        }
    }
    Text("Rúbrica do traballo", style = MaterialTheme.typography.titleMedium)
    Box {
        OutlinedButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) { Text("$modo  ▾") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Sen rúbrica · nota manual") }, onClick = { usar("Sen rúbrica") })
            DropdownMenuItem(text = { Text("Proposta de Notazas") },
                onClick = { usar("Proposta de Notazas", Rubrica.proposta) })
            DropdownMenuItem(text = { Text("Crear unha nova") }, onClick = { usar("Nova rúbrica") })
            modelos.forEachIndexed { i, m ->
                DropdownMenuItem(text = { Text("Reutilizar · ${m.nome} (${m.items.size}) · nº ${i+1}") },
                    onClick = { usar("Reutilizar · ${m.nome}", m) })
            }
        }
    }
    if (!sen) {
        OutlinedTextField(nome, { nome = it.take(80) }, label = { Text("Nome da rúbrica") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        val total = pesos.sumOf { it.toIntOrNull() ?: 0 }
        nomes.forEachIndexed { j, titulo ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(titulo, { v -> nomes = nomes.toMutableList().apply { set(j, v.take(80)) } },
                    label = { Text("Indicador ${j+1}") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(pesos[j], { v -> pesos = pesos.toMutableList().apply { set(j, v.filter { it in '0'..'9' }.take(3)) } },
                    label = { Text("Peso") }, singleLine = true, modifier = Modifier.width(78.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Text(if (total>0) "%.1f%%".format(100.0*(pesos[j].toIntOrNull() ?: 0)/total) else "—", fontSize = 12.sp)
                IconButton(enabled = nomes.size > 1, onClick = {
                    nomes = nomes.filterIndexed { i,_ -> i != j }
                    pesos = pesos.filterIndexed { i,_ -> i != j }
                }) { Text("×", fontSize = 22.sp, modifier = Modifier.semantics { contentDescription = "Quitar indicador ${j+1}" }) }
            }
        }
        Text("Pesos relativos de 1 a 100. Non teñen que sumar 100. A nota é a media ponderada das estrelas multiplicada por dous.", style = MaterialTheme.typography.bodySmall)
        if (r == null) Text("Completa os nomes sen repetir indicadores e revisa os pesos.", color = MaterialTheme.colorScheme.error)
        Row {
            TextButton(onClick = { nomes = nomes + ""; pesos = pesos + "1" }, enabled = nomes.size < 20) { Text("+ Indicador") }
            if (dispoñible) TextButton(enabled = r != null && !gardando, onClick = {
                if (r != null) scope.launch {
                    gardando = true
                    try {
                        ApiClient.servizo.gardarRubrica(r)
                        modelos = (listOf(r) + modelos).distinct()
                        aviso = "Modelo gardado para reutilizar."
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { aviso = "Non se puido gardar. Comproba a conexión." }
                    finally { gardando = false }
                }
            }) { Text("Gardar modelo") }
        }
        if (local) Text("A rúbrica quedará gardada co traballo.", style = MaterialTheme.typography.bodySmall)
        if (r != null) TextButton(onClick = {
            exportar = formato.encodeToString(r)
            gardar.launch("rubrica-notazas.json")
        }) { Text("Exportar esta rúbrica") }
    }
    Text("Pídelle á IA un JSON coa mesma estrutura, de 1 a 20 indicadores distintos e pesos enteiros de 1 a 100. Nomes de ata 80 caracteres, sen datos de alumnado.", style = MaterialTheme.typography.bodySmall)
    Row {
        TextButton(onClick = {
            exportar = formato.encodeToString(Rubrica.proposta)
            gardar.launch("modelo-rubrica-notazas.json")
        }) { Text("Modelo JSON para IA") }
        TextButton(onClick = { importar.launch(arrayOf("application/json","text/plain","application/octet-stream")) }) { Text("Importar JSON") }
    }
    if (aviso.isNotBlank()) Text(aviso, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun EstrelasRubrica(r: Rubrica, valores: List<Int>, cambiar: (List<Int>) -> Unit) {
    Text(r.nome, style = MaterialTheme.typography.titleMedium)
    r.items.forEachIndexed { j, item ->
        Text("${item.nome} · peso ${item.peso}", style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            for (n in 1..5) {
                val marcada = n <= valores[j]
                IconButton(onClick = { cambiar(valores.toMutableList().apply { set(j,n) }) },
                    modifier = Modifier.weight(1f).semantics { contentDescription = "${item.nome}, $n de 5 estrelas" }) {
                    Text(if (marcada) "★" else "☆", fontSize = 27.sp,
                        color = if (marcada) Color(0xFFD58A05) else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    Text(r.nota(valores)?.let { "Nota · %.2f / 10".format(it) } ?: "Marca todos os indicadores", style = MaterialTheme.typography.titleMedium)
}
