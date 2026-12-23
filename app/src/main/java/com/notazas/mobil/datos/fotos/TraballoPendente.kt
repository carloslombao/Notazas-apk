package com.notazas.mobil.datos.fotos

import com.notazas.mobil.datos.modelos.ColumnaCreate
import com.notazas.mobil.datos.modelos.Rubrica
import com.notazas.mobil.datos.offline.SnapshotColumna
import com.notazas.mobil.datos.offline.horaIsoUtcEstiloPython
import java.util.UUID
import kotlinx.serialization.Serializable

/** O número local dunha fila non identifica nin a materia nin a columna no servidor. */
@Serializable
internal data class TraballoPendente(
    val asignacionId: Int, val ano: String, val grupo: String, val materia: String,
    val trimestre: String, val columna: SnapshotColumna, val enBox: Boolean = false
) {
    val uid get() = checkNotNull(columna.uid)

    fun corresponde(m: MateriaFotos) = m.asignacion.esMina && m.ano == ano &&
        m.asignacion.grupo == grupo && m.asignacion.materia == materia &&
        (asignacionId <= 0 || m.asignacion.id <= 0 || asignacionId == m.asignacion.id)

    fun solicitude(idReal: Int): ColumnaCreate {
        require(idReal > 0)
        return ColumnaCreate(idReal, "traballo", columna.nome, columna.data, rubrica = columna.rubrica)
    }

    companion object {
        fun novo(m: MateriaFotos, trimestre: String, nome: String, data: String?, rubrica: Rubrica?): TraballoPendente {
            require(m.asignacion.esMina && nome.isNotBlank() && trimestre.isNotBlank())
            val c = SnapshotColumna(nome.trim(), "traballo", data, rubrica = rubrica?.normalizada(),
                uid = UUID.randomUUID().toString().replace("-", ""), modificado_en = horaIsoUtcEstiloPython())
            return TraballoPendente(m.asignacion.id, m.ano, m.asignacion.grupo, m.asignacion.materia, trimestre, c)
        }
    }
}

internal fun MateriaFotos.conPendentes(pendentes: List<TraballoPendente>): MateriaFotos {
    val todos = traballos.toMutableMap()
    for (p in pendentes.filter { it.corresponde(this) }) {
        val actuais = todos[p.trimestre].orEmpty()
        if (actuais.none { it.uid == p.uid }) todos[p.trimestre] = actuais + p.columna
    }
    return copy(traballos = todos)
}
