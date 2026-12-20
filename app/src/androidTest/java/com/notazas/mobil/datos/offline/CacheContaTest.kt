package com.notazas.mobil.datos.offline

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.notazas.mobil.datos.fotos.contaFotos
import com.notazas.mobil.datos.local.SesionLocal
import com.notazas.mobil.datos.modelos.UsuarioSelector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CacheContaTest {
    @Test fun edicionsEContas() = runBlocking {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val servidor = "https://${UUID.randomUUID()}.invalid/"
        SesionLocal.iniciar(c)
        suspend fun entrar(id: Int) = SesionLocal.gardar("test", UsuarioSelector(id, "Test", "Conta", "profesor", ""), servidor)
        entrar(1)
        val conta = checkNotNull(SesionLocal.cargar()).contaFotos
        val datos = CacheAsignacionEntrada(42, "materia", SnapshotAsignacion(materia = "Test", curso_nome = "5",
            ano_academico = "2026", grupo_letra = "A", modificado_en = "2026-09-01"))
        try {
            CacheOffline.importar(c, datos, conta)
            val inicio = checkNotNull(CacheOffline.lerAsignacion(c, 42))
            val primeira = CacheOffline.actualizar(c, inicio) { it.copy(snapshot = it.snapshot.copy(versao = 2)) }
            val segunda = CacheOffline.actualizar(c, inicio) { it.copy(snapshot = it.snapshot.copy(modificado_en = "2026-10-10")) }
            assertEquals(2, segunda.snapshot.versao)
            assertFalse(CacheOffline.confirmar(c, primeira, primeira.snapshot))
            CacheOffline.importar(c, datos, conta)
            entrar(2)
            assertNull(CacheOffline.lerAsignacion(c, 42))
            assertTrue(CacheOffline.listarPendentesIds(c).isEmpty())
            entrar(1)
            assertEquals(segunda, CacheOffline.lerAsignacion(c, 42))
            assertTrue(42 in CacheOffline.listarPendentesIds(c))
            assertTrue(CacheOffline.confirmar(c, segunda, segunda.snapshot))
            assertTrue(CacheOffline.listarPendentesIds(c).isEmpty())
            val f = File(c.noBackupFilesDir, "caderno/$conta/asignacion_42.json")
            f.writeText("interrompido")
            CacheOffline.importar(c, datos, conta)
            assertEquals("interrompido", f.readText())
            assertTrue(42 in CacheOffline.listarPendentesIds(c))
        } finally {
            SesionLocal.limpar()
            File(c.noBackupFilesDir, "caderno/$conta").deleteRecursively()
        }
        Unit
    }
}
