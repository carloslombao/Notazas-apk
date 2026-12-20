package com.notazas.mobil.ui.screens.perfilalumno

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.notazas.mobil.datos.modelos.ActitudeSemanalOut
import com.notazas.mobil.datos.modelos.AspectoActitudeOut
import com.notazas.mobil.datos.modelos.PerfilAlumnoOut
import com.notazas.mobil.datos.rede.ApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

data class PerfilAlumnoUiState(
    val fallos: Set<String> = emptySet(),
    val cargando: Boolean = true,
    val erro: String? = null,
    val perfil: PerfilAlumnoOut? = null,
    val aspectosActitude: List<AspectoActitudeOut> = emptyList(),
    val evolucionActitude: List<ActitudeSemanalOut> = emptyList()
)

class PerfilAlumnoViewModel : ViewModel() {

    var estado by mutableStateOf(PerfilAlumnoUiState())
        private set

    private var xeracion = 0

    fun cargar(alumnoId: Int) {
        xeracion++
        estado = PerfilAlumnoUiState()
        listOf("Ficha", "Aspectos", "Evolución").forEach { cargarParte(alumnoId, it) }
    }

    fun cargarParte(id: Int, parte: String) {
        val n = xeracion
        estado = estado.copy(fallos = estado.fallos - parte,
            cargando = estado.cargando || parte == "Ficha", erro = if (parte == "Ficha") null else estado.erro)
        viewModelScope.launch {
            try {
                val api = ApiClient.servizo
                when (parte) {
                    "Ficha" -> {
                        val datos = api.verPerfilAlumno(id)
                        if (n == xeracion) estado = estado.copy(cargando = false, perfil = datos)
                    }
                    "Aspectos" -> {
                        val datos = api.listarAspectosActitude()
                        if (n == xeracion) estado = estado.copy(aspectosActitude = datos)
                    }
                    "Evolución" -> {
                        val datos = api.verEvolucionActitude(id)
                        if (n == xeracion) estado = estado.copy(evolucionActitude = datos)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (n == xeracion) estado = estado.copy(fallos = estado.fallos + parte,
                    cargando = parte != "Ficha" && estado.cargando,
                    erro = if (parte == "Ficha") "Non se puido cargar a ficha." else estado.erro)
            }
        }
    }
}
