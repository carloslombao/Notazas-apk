package com.notazas.mobil.datos.offline

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.notazas.mobil.datos.fotos.contaFotos
import com.notazas.mobil.datos.local.SesionLocal
import com.notazas.mobil.datos.modelos.UsuarioSelector
import kotlinx.coroutines.runBlocking
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import com.notazas.mobil.datos.fotos.*
import com.notazas.mobil.datos.local.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CacheContaTest {
    @Test fun actualizarDendeQuinceSenRede() = runBlocking {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val servidor = "https://${UUID.randomUUID()}.invalid/"
        SesionLocal.iniciar(c)
        CredenciaisRemotas.iniciar(c)
        suspend fun entrar(id: Int) = SesionLocal.gardar("test", UsuarioSelector(id, "Test", "Conta", "profesor", ""), servidor)
        entrar(1)
        val conta = checkNotNull(SesionLocal.cargar()).contaFotos
        val usuario = "proba"
        val email = "proba@example.invalid"
        val credenciais = CredenciaisRemotasGardadas(servidor, usuario, "test", "test",
            NextcloudPersoalGardado(servidor, usuario, "test"), conta, email)
        CredenciaisRemotas.gardar(credenciais)
        val trim = "2º Trimestre"
        val carpeta = File(c.filesDir, "cache_offline").apply { mkdirs() }
        val key = MasterKey.Builder(c).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        val prefs = c.getSharedPreferences("cache_offline_pendentes", 0)
        val ids = listOf(4701, 4702, 4703)
        try {
            for (n in ids) {
                val s = SnapshotAsignacion(materia = "Test$n", curso_nome = "5", ano_academico = "2026",
                    grupo_letra = "A", profesor_email = if (n == 4703) "outra@example.invalid" else email,
                    alumnado = listOf(SnapshotAlumnoBase("Ana", "Vidal")),
                    trimestres = mapOf(trim to SnapshotTrimestre(
                        columnas = listOf(SnapshotColumna("Tema", "destrezas"), SnapshotColumna("Mapa", "traballo")),
                        notas = listOf(SnapshotNota("Vidal||Ana", "Mapa", valor = 8.0)))),
                    modificado_en = "2026-10-10")
                val e = CacheAsignacionEntrada(n, "/Notazas/2026/5A/Test${n}_proba.json", s)
                val f = File(carpeta, "asignacion_$n.json")
                EncryptedFile.Builder(c, f, key, EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB)
                    .build().openFileOutput().use { it.write(Json.encodeToString(e).toByteArray()) }
            }
            prefs.edit().putStringSet("asignacions_pendentes", setOf("4702")).commit()
            entrar(2)
            CacheOffline.recuperarAnteriores(c)
            assertTrue(CacheOffline.listarAsignacionsCacheadas(c).isEmpty())
            entrar(1)
            val materias = materiasSenServidor(c)
            assertEquals(setOf(4701,4702), materias.map { it.asignacion_id }.toSet())
            assertEquals(setOf(4702), CacheOffline.listarPendentesIds(c))
            assertTrue(File(carpeta, "asignacion_4703.json").exists())
            val e = materias.single { it.asignacion_id == 4702 }
            assertEquals("Vidal, Ana", construirAlumnosOffline(e).single().nome_completo)
            assertEquals("Tema", e.columnasDestrezas(trim).single().nome)
            assertTrue(8.0 in construirCadernoOffline(e, trim).filas.single().notas.values)
            assertEquals(e, materiasSenServidor(c).single { it.asignacion_id == 4702 })
        } finally {
            ids.forEach { File(carpeta, "asignacion_$it.json").delete() }
            prefs.edit().remove("asignacions_pendentes").commit()
            entrar(1)
            CredenciaisRemotas.limpar()
            SesionLocal.limpar()
            File(c.noBackupFilesDir, "caderno/$conta").deleteRecursively()
        }
        Unit
    }

    @Test fun reconstruirDeBoxSenIdsDoServidor() = runBlocking {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val servidor = "https://${UUID.randomUUID()}.invalid/"
        SesionLocal.iniciar(c)
        SesionLocal.gardar("test", UsuarioSelector(1, "Test", "Conta", "profesor", ""), servidor)
        val sesion = checkNotNull(SesionLocal.cargar())
        val conta = sesion.contaFotos
        val email = "test@example.invalid"
        val acceso = CredenciaisRemotasGardadas(servidor, "centro", "test", "test",
            NextcloudPersoalGardado(servidor, "proba", "test"), conta, email)
        val a = AsignacionBox("Inglés", "5", "A", "2026", email)
        val centro = CentroFotos(emptyList(), listOf(a, a.copy(materia = "Arte"),
            a.copy(materia = "Outra", profesor_email = "outra@example.invalid")),
            listOf(DocenteBox(email, "Test", "Conta")), "2026-10-10")
        val s = SnapshotAsignacion(materia = a.materia, curso_nome = "5", ano_academico = "2026",
            grupo_letra = "A", profesor_email = email, modificado_en = "2026-10-10")
        try {
            recuperarMateriasBox(c, sesion, acceso, centro) { ruta ->
                assertFalse(ruta.contains("Outra"))
                if (ruta.contains("Arte")) error("copia non dispoñible")
                s
            }
            val e = materiasSenServidor(c).single()
            assertTrue(e.asignacion_id < 0)
            val editada = CacheOffline.actualizar(c, e) { it.copy(snapshot = s.copy(versao = 2)) }
            val sql = CacheAsignacionEntrada(257, a.ruta("proba"), s)
            CacheOffline.importar(c, sql, conta)
            assertEquals(editada, materiasSenServidor(c).single())
            assertTrue(CacheOffline.confirmar(c, editada, editada.snapshot))
            CacheOffline.importar(c, sql.copy(snapshot = editada.snapshot), conta)
            assertEquals(257, materiasSenServidor(c).single().asignacion_id)
        } finally {
            SesionLocal.limpar()
            File(c.noBackupFilesDir, "caderno/$conta").deleteRecursively()
        }
        Unit
    }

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
