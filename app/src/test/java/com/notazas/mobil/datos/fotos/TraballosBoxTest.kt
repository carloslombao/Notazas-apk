package com.notazas.mobil.datos.fotos

import com.notazas.mobil.datos.modelos.Rubrica
import com.notazas.mobil.datos.offline.*
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TraballosBoxTest {
    private val a = AsignacionBox("Plástica", "5º", "B", "2026/27", "docente@example.test")
    private val curso = SnapshotCurso("5º", a.ano_academico, listOf(SnapshotGrupo("B",
        listOf(SnapshotAlumnoCentro("Lúa", "Vidal", "q")))))
    private val centro = CentroFotos(listOf(curso), listOf(a), emptyList(), "2026-10-01")
    private val s = centro.baseTraballo(a)
    private val entrada = CacheAsignacionEntrada(1, a.ruta("docente"), s)
    private val materia = catalogoFotos(listOf(entrada), SnapshotCentro(listOf(curso), modificado_en="2026")).single()
    private val t = TraballoPendente.novo(materia, "T1", "Mapa", "2026-10-02", Rubrica.proposta)

    @Test fun traballoUnicoPorUidRespectaBaixas() {
        val copia = s.conTraballosNovos(listOf(t, t.copy(enBox=true)))
        assertEquals(t.columna, copia.trimestres.getValue("T1").columnas.single())
        assertEquals(s.alumnado, copia.alumnado)
        val baixa = s.copy(borrados=listOf(lapidaDeColumna("T1", t.columna)))
        assertEquals(baixa, baixa.conTraballosNovos(listOf(t)))
        assertTrue(runCatching { s.conTraballosNovos(listOf(t.copy(grupo="6ºB"))) }.isFailure)
    }

    @Test fun catalogoInclueTraballosDoOrdenadorConCopiaLocalMaisRecente() = runBlocking {
        val antiga = s.conTraballosNovos(listOf(t)).copy(modificado_en="2026-11-15")
        val outro = t.copy(columna=t.columna.copy(uid="outro"))
        val remota = s.conTraballosNovos(listOf(outro)).copy(modificado_en="2026-11-12")
        val lista = centro.descargarMaterias(listOf(a), emptyList(),
            listOf(entrada.copy(snapshot=antiga)), "docente") { remota }
        assertEquals(setOf(t.uid,"outro"), lista.single().traballos.getValue("T1").map { it.uid }.toSet())
    }

    @Test fun webdavPrimeiroEnvioConCambioSimultaneoEReintento() = runBlocking {
        val clave = "proba local"
        val json = Json { encodeDefaults = true }
        val remoto = s.copy(trimestres=mapOf("T1" to SnapshotTrimestre(
            columnas=listOf(t.columna.copy(uid="pc")),
            notas=listOf(SnapshotNota("Vidal||Lúa","Mapa",columna_uid="pc",valor=8.0))
        )))
        val corpo = AtomicReference<String?>(null)
        val version = CopyOnWriteArrayList<String>()
        val servidor = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        servidor.createContext("/") { req ->
            req.use {
                val datos = req.requestBody.readBytes()
                when (req.requestMethod) {
                    "MKCOL" -> req.sendResponseHeaders(405, -1)
                    "GET" -> {
                        val contido = corpo.get()?.toByteArray()
                        if (contido == null) req.sendResponseHeaders(404, -1)
                        else {
                            req.responseHeaders.add("ETag", "\"v1\"")
                            req.sendResponseHeaders(200, contido.size.toLong())
                            req.responseBody.write(contido)
                        }
                    }
                    "PUT" -> {
                        version.add(req.requestHeaders.getFirst("If-Match") ?: req.requestHeaders.getFirst("If-None-Match") ?: "")
                        if (version.size == 1) {
                            corpo.set(FernetCifrado.cifrar(json.encodeToString(remoto), clave))
                            req.sendResponseHeaders(412, -1)
                        } else {
                            corpo.set(String(datos))
                            req.sendResponseHeaders(204, -1)
                        }
                    }
                    else -> req.sendResponseHeaders(400, -1)
                }
            }
        }
        servidor.start()
        try {
            val cliente = WebDavClient("http://127.0.0.1:${servidor.address.port}", "docente", "proba")
            repeat(2) { fusionarEnBoxAbalar(cliente, entrada, clave, listOf(t), soBaseCentro=true) }
            assertEquals(listOf("*", "\"v1\""), version.toList())
            val datos = json.decodeFromString<SnapshotAsignacion>(FernetCifrado.descifrar(corpo.get()!!, clave))
            val tri = datos.trimestres.getValue("T1")
            assertEquals(2, tri.columnas.size)
            assertEquals(t.columna, tri.columnas.single { it.uid == t.uid })
            assertEquals("pc", tri.notas.single().columna_uid)
            assertEquals(8.0, tri.notas.single().valor)
            corpo.set("ficheiro ilexible")
            assertTrue(runCatching { fusionarEnBoxAbalar(cliente, entrada, clave, listOf(t)) }.isFailure)
            assertEquals(2,version.size)
        } finally { servidor.stop(0) }
    }
}
