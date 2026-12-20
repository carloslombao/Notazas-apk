package com.notazas.mobil.datos.fotos

import com.notazas.mobil.datos.local.CredenciaisRemotasGardadas
import com.notazas.mobil.datos.local.NextcloudPersoalGardado
import com.notazas.mobil.datos.local.SesionGardada
import com.notazas.mobil.datos.modelos.ColumnaOut
import com.notazas.mobil.datos.modelos.UsuarioSelector
import com.notazas.mobil.datos.offline.SnapshotAlumnoCentro
import com.notazas.mobil.datos.offline.SnapshotAsignacion
import com.notazas.mobil.datos.offline.SnapshotColumna
import com.notazas.mobil.datos.offline.SnapshotCurso
import com.notazas.mobil.datos.offline.SnapshotGrupo
import com.notazas.mobil.datos.offline.SnapshotTrimestre
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class FotosBoxAbalarTest {
    private val email = "docente@example.org"
    private val sesion = SesionGardada("", UsuarioSelector(7, "Luz", "Paz", "", ""), "https://example.org/")
    private val acceso = CredenciaisRemotasGardadas("", "", "", "", NextcloudPersoalGardado("", "luz", ""))
    private val materia = AsignacionBox("Ciencias Sociais", "5º", "B", "2026/27", email)
    private val alumno = SnapshotAlumnoCentro("Ana", "Pérez", "q1")
    private val curso = SnapshotCurso("5º", "2026/27", listOf(SnapshotGrupo("B", listOf(alumno))))
    private val centro = CentroFotos(
        listOf(curso), listOf(materia),
        listOf(DocenteBox(email, "Luz", "Paz", nextcloud_persoal = ContaBox("luz"))), "2026"
    )
    private val traballo = SnapshotColumna("Mapa", "traballo", uid = "mapa")
    private val copia = SnapshotAsignacion(
        materia = materia.materia, curso_nome = "5º", grupo_letra = "B", ano_academico = "2026/27",
        trimestres = mapOf("T1" to SnapshotTrimestre(columnas = listOf(traballo))), modificado_en = "2026"
    )

    @Test fun sesionAnteriorESubstitucion() {
        val allea = materia.copy(profesor_email = "outro@example.org", materia = "Inglés")
        val substitucion = allea.copy(substituto_email = email)
        val datos = centro.copy(asignacions = listOf(materia, allea, substitucion))
        assertEquals(listOf(materia, substitucion), datos.propias(sesion, acceso))
        assertNull(datos.propias(sesion, acceso.copy(contaFotos = "outra")))
        assertNull(datos.propias(sesion, acceso.copy(emailDocente = "nonexiste@example.org")))
        assertTrue(datos.copy(usuarios = listOf(centro.usuarios.single().copy(activo = false)))
            .propias(sesion, acceso)!!.isEmpty())
    }

    @Test fun recuperaAccesoAntigoSoCoCatalogoVerificado() = runBlocking {
        val materias = centro.descargarMaterias(listOf(materia), emptyList(), emptyList(), "luz") { copia }
        val novo = centro.verificarAccesoAntigo(sesion, acceso, materias)
        assertEquals(sesion.contaFotos, novo?.contaFotos)
        assertEquals(email, novo?.emailDocente)
        assertNull(centro.verificarAccesoAntigo(sesion, acceso, emptyList()))
        assertNull(centro.verificarAccesoAntigo(sesion, acceso, listOf(materias.single().copy(alumnos = mapOf("outro" to "Ana Pérez")))))
        assertNull(centro.verificarAccesoAntigo(sesion.copy(usuario = sesion.usuario.copy(nome = "Outra")), acceso, materias))
        assertNull(centro.verificarAccesoAntigo(sesion, acceso.copy(contaFotos = "outra"), materias))
        assertNull(centro.copy(usuarios = centro.usuarios + centro.usuarios).verificarAccesoAntigo(sesion, acceso, materias))
    }

    @Test fun primeiraDescargaEEnvioConIdReal() = runBlocking {
        val materiais = centro.descargarMaterias(listOf(materia), emptyList(), emptyList(), "luz") { ruta ->
            assertEquals("/Notazas/2026-27/5ºB/Ciencias_Sociais_luz.json", ruta)
            copia
        }
        val m = materiais.single()
        assertTrue(m.asignacion.id < 0)
        assertEquals("Ana Pérez", m.alumnos["q1"])
        assertEquals("mapa", m.traballos.getValue("T1").single().uid)
        val foto = DestinoFoto("conta", m, "T1", "Mapa", null, "mapa").metadatos("q1")
        val real = m.copy(asignacion = m.asignacion.copy(id = 81))
        val columna = ColumnaOut(123, 81, 1, "traballo", "Mapa")
        assertEquals(123, foto.resolverColumna(real, listOf(columna)))
        assertNull(foto.resolverColumna(real.copy(ano = "2027/28"), listOf(columna)))
        assertFalse(foto.corresponde(real.copy(asignacion = real.asignacion.copy(grupo = "5ºA"))))
        assertFalse(foto.corresponde(real.copy(asignacion = real.asignacion.copy(materia = "Plástica"))))
    }

    @Test fun falloParcialMantenseTraballoEActualizaseQr() = runBlocking {
        val vello = centro.descargarMaterias(listOf(materia), emptyList(), emptyList(), "luz") { copia }
        val novoCurso = curso.copy(grupos = listOf(SnapshotGrupo("B", listOf(alumno.copy(qr_uid = "q2")))))
        val nova = centro.copy(cursos = listOf(novoCurso))
            .descargarMaterias(listOf(materia), vello, emptyList(), "luz") { throw IOException() }.single()
        assertEquals(mapOf("q2" to "Ana Pérez"), nova.alumnos)
        assertEquals(vello.single().traballos, nova.traballos)
    }

    @Test fun ignoraFicheirosDoutraMateria() = runBlocking {
        val m = centro.descargarMaterias(listOf(materia), emptyList(), emptyList(), "luz") {
            copia.copy(grupo_letra = "C")
        }.single()
        assertTrue(m.traballos.isEmpty())
        assertEquals("Ana Pérez", m.alumnos["q1"])
    }

    @Test fun mantenseCompatibilidadeCoasFotosXaGardadas() {
        val foto = Json.decodeFromString<DatosFoto>(
            """{"asignacionId":12,"ano":"2026/27","trimestre":"T1","traballo":"Mapa","columnaId":123,"columnaUid":"mapa","qr":"q1","alumno":"Ana Pérez"}"""
        )
        val m = runBlocking {
            centro.descargarMaterias(listOf(materia), emptyList(), emptyList(), "luz") { copia }.single()
        }
        assertTrue(foto.corresponde(m.copy(asignacion = m.asignacion.copy(id = 12))))
        assertFalse(foto.corresponde(m.copy(asignacion = m.asignacion.copy(id = 13))))
    }
}
