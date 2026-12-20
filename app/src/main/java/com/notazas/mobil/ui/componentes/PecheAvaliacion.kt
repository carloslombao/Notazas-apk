package com.notazas.mobil.ui.componentes

import androidx.compose.material3.*
import androidx.compose.runtime.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun pecheAvaliacion(cambios: Boolean, gardando: Boolean, pechar: () -> Unit): Pair<SheetState, () -> Unit> {
    var preguntar by remember { mutableStateOf(false) }
    val ocupado by rememberUpdatedState(gardando)
    val editado by rememberUpdatedState(cambios)
    val estado = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { novo ->
        if (novo != SheetValue.Hidden) true
        else {
            if (editado && !ocupado) preguntar = true
            !editado && !ocupado
        }
    })
    if (preguntar) AlertDialog(
        onDismissRequest = { preguntar = false },
        title = { Text("Cambios sen gardar") },
        text = { Text("Se saes perderás os cambios desta avaliación.") },
        confirmButton = { TextButton(onClick = { preguntar = false }) { Text("Seguir editando") } },
        dismissButton = { TextButton(onClick = { preguntar = false; pechar() }) { Text("Descartar") } }
    )
    return estado to { if (!ocupado) { if (editado) preguntar = true else pechar() } }
}
