package com.notazas.mobil.datos.offline

import com.notazas.mobil.datos.fotos.DatosFoto
import com.notazas.mobil.datos.modelos.FilaAlumnoGradebook
import org.junit.Assert.*
import org.junit.Test

class IdentidadeTest {
    private val a = SnapshotAlumnoBase("Ana", "Vidal", qr_uid = "idA")
    private val b = a.copy(qr_uid = "idB")
    private val s = SnapshotAsignacion(materia = "Inglés", curso_nome = "5º", ano_academico = "2026",
        grupo_letra = "A", alumnado = listOf(a,b), modificado_en = "2026-10-10")

    @Test fun homonimos() {
        s.validarIdentidades()
        assertNotEquals(a.idLocal, b.idLocal)
        assertEquals("qr:idB", s.claveEdicion(b.idLocal, "Ana", "Vidal"))
        assertTrue(runCatching { s.claveEdicion(null, "Ana", "Vidal") }.isFailure)
        assertTrue(runCatching { s.copy(xade_final = listOf(SnapshotXade(a.nomeClave, 7.0))).validarIdentidades() }.isFailure)
    }

    @Test fun fotoPorQrOuNomeUnico() {
        val foto = DatosFoto(1,"2026","T1","Mapa",3,null,"idA","Ana Vidal")
        val filas = listOf(FilaAlumnoGradebook(2,"Ana Vidal"), FilaAlumnoGradebook(3,"Ana Vidal"))
        assertNull(foto.resolverAlumno(filas))
        assertEquals(2, foto.resolverAlumno(filas.take(1)))
        assertNull(foto.resolverAlumno(listOf(filas[0].copy(qr_uid = "idB"))))
        assertEquals(3, foto.resolverAlumno(listOf(filas[0].copy(qr_uid = "idB"), filas[1].copy(qr_uid = "idA"))))
    }

    @Test fun cambioDeNomeMantenseNoMesmoQr() {
        val antes = s.copy(alumnado = listOf(a), xade_final = listOf(SnapshotXade(a.nomeClave, 0.0)))
        val despois = s.copy(alumnado = listOf(a.copy(nome = "Ana María")))
        val (local, _) = antes.conciliar(despois)
        assertEquals("Vidal||Ana María", local.xade_final.single().alumno)
        assertEquals(0.0, local.xade_final.single().valor)
    }
}
