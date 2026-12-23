package com.notazas.mobil.datos.fotos

import com.notazas.mobil.datos.modelos.Asignacion
import com.notazas.mobil.datos.modelos.ColumnaOut
import com.notazas.mobil.datos.modelos.FilaAlumnoGradebook
import com.notazas.mobil.datos.offline.CacheAsignacionEntrada
import com.notazas.mobil.datos.offline.SnapshotCentro
import com.notazas.mobil.datos.offline.SnapshotColumna
import com.notazas.mobil.datos.offline.comoAsignacion
import kotlinx.serialization.Serializable

@Serializable
internal data class MateriaFotos(
    val asignacion: Asignacion,
    val ano: String,
    val alumnos: Map<String, String>,
    val traballos: Map<String, List<SnapshotColumna>>,
    val idsPorTrimestre: Map<String, List<Int>> = emptyMap(),
    val modificadoEn: String = ""
)

internal fun catalogoFotos(
    entradas: List<CacheAsignacionEntrada>,
    centro: SnapshotCentro
): List<MateriaFotos> = entradas.map { entrada ->
    val materia = entrada.snapshot
    val grupo = centro.cursos.singleOrNull {
        it.nome == materia.curso_nome && it.ano_academico == materia.ano_academico
    }?.grupos?.singleOrNull { it.letra == materia.grupo_letra }
    val matricula = materia.alumnado.filter { it.qr_uid.isNullOrBlank() }.map { it.apelidos to it.nome }.toSet()
    val coaChave = materia.alumnado.mapNotNull { it.qr_uid }.toSet()
    val nomes = grupo?.alumnado.orEmpty().filter { it.activo }.groupingBy { it.apelidos to it.nome }.eachCount()
    val codigos = centro.cursos.filter { it.ano_academico == materia.ano_academico }
        .flatMap { it.grupos }.flatMap { it.alumnado }.filter { it.activo }.groupingBy { it.qr_uid }.eachCount()
    val alumnos = grupo?.alumnado.orEmpty()
        .filter { it.activo && it.qr_uid.isNotBlank() &&
            (it.qr_uid in coaChave || ((it.apelidos to it.nome) in matricula && nomes[it.apelidos to it.nome] == 1)) }
        .filter { codigos[it.qr_uid] == 1 }
        .associate { it.qr_uid to "${it.nome} ${it.apelidos}".trim() }
    MateriaFotos(
        entrada.comoAsignacion(), materia.ano_academico, alumnos,
        materia.trimestres.mapValues { (_, t) -> t.columnas.filter { it.tipo == "traballo" } },
        modificadoEn = materia.modificado_en
    )
}

/** Se o docente non usa BoxAbalar, o servidor aínda permite consultar
 * o centro e as materias propias. Só admitir un grupo inequívoco. */
internal fun catalogoSenBox(
    asignacions: List<Asignacion>,
    centro: SnapshotCentro,
    anterior: List<MateriaFotos>
): List<MateriaFotos> = asignacions.filter { it.esMina }.mapNotNull { materia ->
    val grupos = centro.cursos.filter { it.nome == materia.curso }.flatMap { curso ->
        curso.grupos.filter { curso.nome + it.letra == materia.grupo && it.alumnado.any { a -> a.activo } }
            .map { curso.ano_academico to it }
    }
    val (ano, grupo) = grupos.singleOrNull() ?: return@mapNotNull null
    val alumnos = grupo.alumnado.filter { it.activo && it.qr_uid.isNotBlank() }
        .groupBy { it.qr_uid }.filterValues { it.size == 1 }
        .mapValues { (_, filas) -> filas.single().let { "${it.nome} ${it.apelidos}".trim() } }
    val gardada = anterior.singleOrNull {
        it.asignacion.id == materia.id && it.ano == ano && it.asignacion.grupo == materia.grupo
    }
    MateriaFotos(materia, ano, alumnos, gardada?.traballos.orEmpty(), gardada?.idsPorTrimestre.orEmpty())
}

internal fun MateriaFotos.conTraballos(trimestre: String, columnas: List<ColumnaOut>): MateriaFotos {
    val reais = columnas.filter { it.tipo == "traballo" && it.asignacion_id == asignacion.id }
    val copia = reais.map { SnapshotColumna(it.nome, it.tipo, it.data, uid = it.uid, rubrica = it.rubrica) }
    return copy(
        traballos = traballos + (trimestre to copia),
        idsPorTrimestre = idsPorTrimestre + (trimestre to reais.map { it.id })
    )
}

internal fun lerQr(texto: String?, alumnos: Map<String, String>): String? =
    texto?.trim()?.takeIf { it.isNotEmpty() && it in alumnos }

internal fun MateriaFotos.destinoLocal(conta: String, trimestre: String, idLocal: Int): DestinoFoto {
    val indice = -1 - idLocal
    val columna = traballos.getValue(trimestre)[indice]
    return DestinoFoto(conta, this, trimestre, columna.nome, idsPorTrimestre[trimestre]?.getOrNull(indice), columna.uid)
}

/** Os identificadores locais só serven para seleccionar unha fila. Ao enviar úsase o QR. */
internal class GaleriaLocal(val destino: DestinoFoto) {
    private val porQr = destino.alumnos.entries.mapIndexed { i, (qr, nome) ->
        qr to FilaAlumnoGradebook(-1 - i, nome)
    }.toMap()
    val alumnos = porQr.values.toList()

    fun detectar(codigos: List<String?>): FilaAlumnoGradebook? =
        lerQr(codigos.singleOrNull(), destino.alumnos)?.let { porQr[it] }

    fun datos(alumno: FilaAlumnoGradebook): DatosFoto {
        val qr = porQr.entries.single { it.value == alumno }.key
        return destino.metadatos(qr)
    }
}

internal data class DestinoFoto(
    val conta: String,
    val materia: MateriaFotos,
    val trimestre: String,
    val traballo: String,
    val columnaId: Int?,
    val columnaUid: String?
) {
    val alumnos get() = materia.alumnos
    fun metadatos(qr: String) = DatosFoto(
        materia.asignacion.id, materia.ano, trimestre, traballo, columnaId, columnaUid,
        qr, alumnos.getValue(qr),
        nomeMateria = materia.asignacion.materia, grupo = materia.asignacion.grupo
    )
}

@Serializable
internal data class AvaliacionFoto(
    val datos: DatosFoto,
    val rubrica: com.notazas.mobil.datos.modelos.Rubrica,
    val estrelas: List<Int>,
    val instante: String
)

@Serializable
internal data class DatosFoto(
    val asignacionId: Int,
    val ano: String,
    val trimestre: String,
    val traballo: String,
    val columnaId: Int?,
    val columnaUid: String?,
    val qr: String,
    val alumno: String,
    val ficheirosPrevios: Set<Int>? = null,
    val nomeMateria: String? = null,
    val grupo: String? = null
) {
    // BoxAbalar non ten os ids da BD. As fotos de versións anteriores
    // levan sempre un id real e poden carecer de nomeMateria e grupo.
    fun corresponde(materia: MateriaFotos): Boolean {
        val a = materia.asignacion
        if (ano != materia.ano || !a.esMina) return false
        if (asignacionId > 0 && a.id != asignacionId) return false
        if (nomeMateria == null || grupo == null) return asignacionId > 0
        return nomeMateria == a.materia && grupo == a.grupo
    }

    fun doTraballo(destino: DestinoFoto): Boolean {
        if (!corresponde(destino.materia) || trimestre != destino.trimestre) return false
        return when {
            columnaUid != null && destino.columnaUid != null -> columnaUid == destino.columnaUid
            columnaId != null && destino.columnaId != null -> columnaId == destino.columnaId
            else -> traballo == destino.traballo && destino.materia.traballos[trimestre].orEmpty().count { it.nome == traballo } == 1
        }
    }

    fun resolverAlumno(filas: List<FilaAlumnoGradebook>): Int? =
        if (filas.any { !it.qr_uid.isNullOrBlank() }) filas.singleOrNull { it.qr_uid == qr }?.alumno_id
        else filas.singleOrNull { fila ->
            fila.nome_completo.trim() == alumno ||
                fila.nome_completo.split(",", limit = 2).reversed().joinToString(" ") { it.trim() } == alumno
        }?.alumno_id

    /** O id sintético da vista sen conexión nunca sae do teléfono. */
    fun resolverColumna(materia: MateriaFotos, columnas: List<ColumnaOut>): Int? {
        if (!corresponde(materia) || materia.alumnos[qr] != alumno) return null
        val reais = columnas.filter { it.asignacion_id == materia.asignacion.id && it.tipo == "traballo" }
        if (columnaUid != null && reais.any { it.uid != null }) {
            return reais.singleOrNull { it.uid == columnaUid && (columnaId == null || it.id == columnaId) }?.id
        }
        val actuais = materia.traballos[trimestre].orEmpty()
        if (columnaId != null) {
            val nomeActual = if (columnaUid == null) traballo else {
                actuais.singleOrNull { it.uid == columnaUid }?.nome ?: return null
            }
            return reais.singleOrNull { it.id == columnaId && it.nome == nomeActual }?.id
        }
        val columna = if (columnaUid != null) {
            actuais.singleOrNull { it.uid == columnaUid }
        } else {
            actuais.singleOrNull { it.nome == traballo }
        } ?: return null
        if (actuais.count { it.nome == columna.nome } != 1) return null
        return reais.singleOrNull { it.nome == columna.nome }?.id
    }
}


/** Un QR lido non é unha entrega. Só se invoca tras persistir a foto. */
internal fun Set<String>.conFotoGardada(destino: DestinoFoto, foto: DatosFoto?): Set<String> =
    if (foto != null && foto.doTraballo(destino) && foto.qr in destino.alumnos) this + foto.qr else this
