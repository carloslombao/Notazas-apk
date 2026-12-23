package com.notazas.mobil

import com.notazas.mobil.datos.fotos.*
import com.notazas.mobil.datos.local.SesionGardada
import com.notazas.mobil.datos.modelos.*
import com.notazas.mobil.datos.rede.RenovacionMobil
import com.notazas.mobil.ui.screens.perfilalumno.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MellorasMobilTest {
    private val usuario = UsuarioSelector(7, "Proba", "Docente", "profesor", "azul")
    private val base = "http://centro.test/"
    private val gardada = SesionGardada("antigo", usuario, base, "d".repeat(48))

    @Test fun traballoOfflineNonPerdeRubricaNinMesturaNomes() {
        val materia = MateriaFotos(Asignacion(-3, "Plástica", "5º", "5ºA", -1, "Proba", true),
            "2026", mapOf("q1" to "Lúa"), emptyMap())
        val novo = TraballoPendente.novo(materia, "T1", " Mural ", "2026-12-01", Rubrica.proposta)
        val recuperado = Json.decodeFromString<TraballoPendente>(Json.encodeToString(novo))
        val outro = TraballoPendente.novo(materia, "T1", "Mural", null, null)
        val local = materia.conPendentes(listOf(recuperado, novo, outro))
        assertEquals(2, local.traballos.getValue("T1").size)
        assertEquals(Rubrica.proposta, recuperado.solicitude(3).rubrica)
        assertEquals("Mural", recuperado.columna.nome)
        assertFalse(recuperado.corresponde(materia.copy(ano="2025")))
        val foto = local.destinoLocal("conta", "T1", -1).metadatos("q1")
        val servidor = materia.copy(asignacion = materia.asignacion.copy(id=8))
        val real = ColumnaOut(72, 8, 3, "traballo","Mural", uid=recuperado.uid)
        assertEquals(72, foto.resolverColumna(servidor, listOf(real, real.copy(id=75, uid=outro.uid))))
        assertNull(foto.resolverColumna(servidor, listOf(real.copy(id=75, uid=outro.uid))))
        assertTrue(runCatching { novo.solicitude(-3) }.isFailure)
    }

    @Test fun ordenDasEtiquetas() {
        val catro = etiquetasDiana(4)
        assertEquals(listOf(3,0), catro[Lado.ARRIBA])
        assertEquals(listOf(2,1), catro[Lado.ABAIXO])
        val seis = etiquetasDiana(6)
        assertEquals(listOf(4), seis[Lado.ESQUERDA])
        assertEquals(listOf(1), seis[Lado.DEREITA])
        for (n in 1..16) assertEquals((0 until n).toList(), etiquetasDiana(n).values.flatten().sorted())
    }

    @Test fun unhaRenovacionParaPeticionsSimultaneas() {
        val envios = AtomicInteger()
        var sesion: SesionGardada? = gardada
        val cliente = OkHttpClient.Builder().addInterceptor { c ->
            envios.incrementAndGet()
            val texto = if (c.request().url.encodedPath.endsWith("/reto"))
                """{"reto":"abc"}""" else Json.encodeToString(TokenResponse(
                    "novo", usuario = usuario, dispositivo = gardada.dispositivo))
            Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(texto.toResponseBody()).build()
        }.build()
        val r = RenovacionMobil(cliente, { sesion }, { s, token ->
            sesion = s.copy(token=token)
            true
        }, { _, _ -> "asinada" })
        val pool = Executors.newFixedThreadPool(3)
        try {
            val respostas = (1..6).map { pool.submit<String?> { r.renovar(base, "antigo", null) } }
            respostas.forEach { assertEquals("novo", it.get()) }
        } finally { pool.shutdownNow() }
        assertEquals("novo", r.renovar(base,"antigo", gardada))
        assertNull(r.renovar("http://outro.test/", "novo", null))
        assertNull(r.renovar(base, "antigo", gardada.copy(dispositivo = "outro")))
        assertEquals(2, envios.get())
        sesion = null
        assertNull(r.renovar(base,"antigo", gardada))
    }

    @Test fun senRedeNonSeBorraASesion() {
        val cliente = OkHttpClient.Builder().addInterceptor { throw IOException("Sen rede") }.build()
        val r = RenovacionMobil(cliente, { gardada }, { _, _ -> error("Non debería gardar") })
        assertTrue(runCatching { r.renovar(base,"antigo",gardada) }.exceptionOrNull() is IOException)
    }
}
