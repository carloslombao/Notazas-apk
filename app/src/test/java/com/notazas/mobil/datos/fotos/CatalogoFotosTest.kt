package com.notazas.mobil.datos.fotos

import com.notazas.mobil.datos.modelos.ColumnaOut
import com.notazas.mobil.datos.modelos.FilaAlumnoGradebook
import com.notazas.mobil.datos.offline.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogoFotosTest {
    private val traballo = SnapshotColumna("Mapa", "traballo", uid = "mapa")
    private val alumnado = listOf(
        SnapshotAlumnoCentro("Ana", "Pérez", "q1"),
        SnapshotAlumnoCentro("Iago", "Paz", "q2", activo = false),
        SnapshotAlumnoCentro("Lúa", "Seoane", "q3")
    )
    private val entrada = CacheAsignacionEntrada(8, "", SnapshotAsignacion(
        materia = "Plástica", curso_nome = "5º", ano_academico = "2026", grupo_letra = "A",
        alumnado = listOf(SnapshotAlumnoBase("Ana", "Pérez"), SnapshotAlumnoBase("Iago", "Paz")),
        trimestres = mapOf("T1" to SnapshotTrimestre(columnas = listOf(traballo))),
        modificado_en = ""
    ))

    private fun materia(filas: List<SnapshotAlumnoCentro> = alumnado): MateriaFotos {
        val curso = SnapshotCurso("5º", "2026", listOf(SnapshotGrupo("A", filas)))
        return catalogoFotos(listOf(entrada), SnapshotCentro(listOf(curso), modificado_en = "")).single()
    }

    private val columna = ColumnaOut(123, 8, 9, "traballo", "Mapa")
    private val foto = DestinoFoto("conta", materia(), "T1", "Mapa", null, "mapa").metadatos("q1")

    @Test fun soContaFotosGardadasUnhaVezPorAlumnoETraballo() {
        val destino = DestinoFoto("conta", materia(), "T1", "Mapa", null, "mapa")
        var feitos = emptySet<String>()
        repeat(5) { assertEquals("q1", lerQr("q1", destino.alumnos)) }
        feitos = feitos.conFotoGardada(destino, null)
        feitos = feitos.conFotoGardada(destino, foto.copy(columnaUid = "outro"))
        assertEquals(0, feitos.size)
        repeat(3) { feitos = feitos.conFotoGardada(destino, foto) }
        assertEquals(setOf("q1"), feitos)
    }

    @Test fun fotoCompartidaContaUnhaVezPorDestinatario() {
        val grupo = materia().copy(alumnos = mapOf("q1" to "Ana Pérez", "q3" to "Lúa Seoane"))
        val destino = DestinoFoto("conta", grupo, "T1", "Mapa", null, "mapa")
        val iniciais = emptySet<String>().conFotoGardada(destino, foto)
        val copia = destino.metadatos("q3")
        assertEquals(1, iniciais.conFotoGardada(destino, copia.copy(qr = "q2")).size)
        val compartidas = iniciais.conFotoGardada(destino, copia).conFotoGardada(destino, copia)
        assertEquals(destino.alumnos.keys, compartidas)
    }

    @Test fun exclueBaixasAlleosEDuplicados() {
        assertEquals(mapOf("q1" to "Ana Pérez"), materia().alumnos)
        assertNull(lerQr("q2", materia().alumnos))
        assertNull(lerQr(null, materia().alumnos))
        assertNull(lerQr("q1", materia(alumnado + alumnado.first()).alumnos))
    }

    @Test fun senBoxGardaIdRealEExclueOutrosCursos() {
        val curso = SnapshotCurso("5º", "2026", listOf(SnapshotGrupo("A", alumnado)))
        val centro = SnapshotCentro(listOf(curso), modificado_en = "")
        val materias = listOf(entrada.comoAsignacion())
        val datos = catalogoSenBox(materias, centro, emptyList()).single()
            .conTraballos("T1", listOf(columna, columna.copy(tipo = "exame")))
        assertEquals("q1", lerQr("q1", datos.alumnos))
        assertEquals(listOf(123), datos.idsPorTrimestre["T1"])
        assertEquals(123, foto.copy(columnaId = 123, columnaUid = null).resolverColumna(datos, listOf(columna)))
        val ambiguo = centro.copy(cursos = listOf(curso, curso.copy(ano_academico = "2025")))
        assertEquals(emptyList<MateriaFotos>(), catalogoSenBox(materias, ambiguo, emptyList()))
    }

    @Test fun esixeUnSoAlumnoNaMatriculaReal() {
        val fila = FilaAlumnoGradebook(37, "Pérez, Ana")
        assertEquals(37, foto.resolverAlumno(listOf(fila)))
        assertNull(foto.resolverAlumno(listOf(fila, fila.copy(alumno_id = 39))))
        assertNull(foto.resolverAlumno(emptyList()))
    }

    @Test fun requireMesmoGrupoAnoEIdentidade() {
        assertEquals(123, foto.resolverColumna(materia(), listOf(columna)))
        assertNull(foto.resolverColumna(materia().copy(ano = "2027"), listOf(columna)))
        assertNull(foto.resolverColumna(materia().copy(alumnos = mapOf("q1" to "Outra persoa")), listOf(columna)))
        assertNull(foto.resolverColumna(materia(), listOf(columna.copy(asignacion_id = 12))))
    }

    @Test fun nonSubstitueTraballoBorradoPorOutroCoMesmoNome() {
        assertNull(foto.copy(columnaUid = "antigo").resolverColumna(materia(), listOf(columna)))
        assertNull(foto.copy(columnaId = 99).resolverColumna(materia(), listOf(columna)))
        assertNull(foto.resolverColumna(materia(), listOf(columna, columna.copy(id = 124))))
        assertNull(foto.resolverColumna(materia(), listOf(columna.copy(tipo = "exame"))))
    }

    @Test fun segueUidTrasRenomear() {
        val nova = materia().copy(traballos = mapOf("T1" to listOf(traballo.copy(nome = "Mapa físico"))))
        assertEquals(123, foto.resolverColumna(nova, listOf(columna.copy(nome = "Mapa físico"))))
    }

    @Test fun galeriaRequireUnUnicoQrDoGrupo() {
        val galeria = GaleriaLocal(materia().destinoLocal("conta", "T1", -1))
        assertEquals(foto, galeria.datos(checkNotNull(galeria.detectar(listOf(" q1 ")))))
        assertNull(galeria.detectar(emptyList()))
        assertNull(galeria.detectar(listOf(null)))
        assertNull(galeria.detectar(listOf("q3")))
        assertNull(galeria.detectar(listOf("q1", "q3")))
    }

    @Test fun asignacionManualConservaCodigoEColumnaReais() {
        val local = materia().copy(alumnos = linkedMapOf("q3" to "Lúa Seoane", "q1" to "Ana Pérez"))
            .conTraballos("T1", listOf(columna.copy(id = 74, nome = "Outro"), columna))
        val galeria = GaleriaLocal(local.destinoLocal("conta", "T1", -2))
        val elixida = galeria.alumnos.sortedBy { it.nome_completo }.first()
        val datos = galeria.datos(elixida)
        assertEquals("q1", datos.qr)
        assertEquals("Ana Pérez", datos.alumno)
        assertEquals("Mapa", datos.traballo)
        assertEquals(123, datos.columnaId)
    }
}
