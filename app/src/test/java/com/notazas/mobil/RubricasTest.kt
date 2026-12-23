package com.notazas.mobil

import com.notazas.mobil.datos.modelos.*
import com.notazas.mobil.datos.offline.*
import com.notazas.mobil.ui.screens.perfilalumno.mediasDiana
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RubricasTest {
    @Test fun formatoCompartido() {
        val r = Json.decodeFromString<Rubrica>("""{"version":1,"nome":"Exposición","items":[{"nome":"Expresión","peso":3},{"nome":"Vocabulario","peso":1}]}""").normalizada()
        assertEquals(8.5, r.nota(listOf(5,2))!!, 0.0001)
        assertEquals(8.0, Rubrica.proposta.nota(listOf(4,5,3,4))!!, 0.0001)
        assertNull(r.nota(listOf(5)))
        assertNull(r.nota(listOf(5,0)))
        assertEquals(r, Json.decodeFromString<Rubrica>(Json.encodeToString(r)))
        assertTrue(runCatching { r.copy(items=r.items+r.items).normalizada() }.isFailure)
        assertTrue(runCatching { r.copy(items=listOf(ItemRubrica("A",0))).normalizada() }.isFailure)
    }

    @Test fun conservaModeloSenConexion() {
        val c = SnapshotColumna("Mapa", "traballo", uid = "abc", rubrica = Rubrica.proposta)
        val copia = Json.decodeFromString<SnapshotColumna>(Json.encodeToString(c)).comoColumnaOut(1)
        assertEquals("abc", copia.uid)
        assertEquals(Rubrica.proposta, copia.rubrica)
        assertNull(Json.decodeFromString<SnapshotColumna>("""{"nome":"Mapa","tipo":"traballo"}""").rubrica)
    }

    @Test fun dianaSenCerosInventados() {
        val aspectos = (1..3).map { AspectoActitudeOut(it, "Aspecto $it") }
        val a = ActitudeSemanalOut(1,1,1,1, detalles = listOf(DetalleActitudeOut(1,3), DetalleActitudeOut(2,2)))
        val b = a.copy(semana=2,detalles=listOf(DetalleActitudeOut(1,4)))
        assertEquals(listOf(3.5,2.0,null), mediasDiana(aspectos,listOf(a,b)))
    }
}
