package com.notazas.mobil.datos.offline

import android.content.Context
import android.system.Os
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import com.notazas.mobil.datos.fotos.contaFotos
import com.notazas.mobil.datos.local.SesionLocal
import com.notazas.mobil.datos.modelos.AspectoActitudeOut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** A versión e a marca pendente viaxan no mesmo ficheiro cifrado. */
object CacheOffline {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var chave: MasterKey? = null

    private class Conta(val app: Context, val id: String) {
        val raiz = File(app.noBackupFilesDir, "caderno/$id").apply { mkdirs() }
        fun arquivo(n: Int) = File(raiz, "asignacion_$n.json")
        fun ids() = raiz.listFiles().orEmpty().mapNotNull {
            it.name.removePrefix("asignacion_").removeSuffix(".json").toIntOrNull()
        }
        fun cifrado(f: File): EncryptedFile {
            val key = chave ?: MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build().also { chave = it }
            return EncryptedFile.Builder(app, f, key, EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB).build()
        }
        inline fun <reified T> ler(f: File): T? {
            if (!f.isFile) return null
            return runCatching {
                json.decodeFromString<T>(cifrado(f).openFileInput().bufferedReader().use { it.readText() })
            }.getOrNull()
        }
        fun entrada(n: Int) = ler<CacheAsignacionEntrada>(arquivo(n))?.takeIf {
            it.contaLocal == id && it.asignacion_id == n
        }
        inline fun <reified T> escribir(f: File, valor: T) {
            val temp = File(raiz, ".${UUID.randomUUID()}")
            check(temp.mkdir())
            try {
                // EncryptedFile autentica o nome, polo que só cambia o directorio.
                val novo = File(temp, f.name)
                val bytes = json.encodeToString(valor).toByteArray()
                cifrado(novo).openFileOutput().use { it.write(bytes) }
                check(cifrado(novo).openFileInput().use { it.readBytes() }.contentEquals(bytes))
                Os.rename(novo.path, f.path)
            } finally {
                temp.deleteRecursively()
            }
        }
        fun gardar(e: CacheAsignacionEntrada) {
            check(e.contaLocal == id)
            e.snapshot.validarIdentidades()
            escribir(arquivo(e.asignacion_id), e)
        }

        // Só migrar unha materia que o propio servidor atribúe a esta conta.
        fun migrar(actual: CacheAsignacionEntrada): CacheAsignacionEntrada? {
            val n = actual.asignacion_id
            val vella = File(app.filesDir, "cache_offline/asignacion_$n.json")
            val prefs = app.getSharedPreferences("cache_offline_pendentes", Context.MODE_PRIVATE)
            if (n.toString() !in prefs.getStringSet("asignacions_pendentes", emptySet()).orEmpty()) return null
            if (!vella.exists()) return null
            val antiga = checkNotNull(ler<CacheAsignacionEntrada>(vella)) { "Copia anterior ilexible. Consérvase para revisión." }
            val a = antiga.snapshot
            val b = actual.snapshot
            if (antiga.ruta_webdav != actual.ruta_webdav || a.profesor_email.isNullOrBlank() ||
                a.profesor_email != b.profesor_email || !a.mesmaMateria(b)) return null
            val nova = actual.copy(snapshot = fusionarSnapshots(a, b), contaLocal = id, pendenteLocal = true)
            gardar(nova)
            check(vella.renameTo(File(raiz, "anterior_$n.json")))
            return nova
        }
    }

    private suspend fun <T> acceso(c: Context, bloque: Conta.() -> T): T? =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val conta = SesionLocal.cargar()?.contaFotos ?: return@withLock null
                Conta(c.applicationContext, conta).bloque()
            }
        }

    suspend fun lerAsignacion(c: Context, n: Int) = acceso(c) { entrada(n) }
    suspend fun listarAsignacionsCacheadas(c: Context) = acceso(c) {
        ids().mapNotNull { entrada(it) }.filter { runCatching { it.snapshot.validarIdentidades() }.isSuccess }
    }.orEmpty()
    suspend fun listarPendentesIds(c: Context) = acceso(c) {
        ids().filter { entrada(it)?.pendenteLocal != false }.toSet()
    }.orEmpty()

    suspend fun actualizar(c: Context, fonte: CacheAsignacionEntrada,
        cambio: (CacheAsignacionEntrada) -> CacheAsignacionEntrada): CacheAsignacionEntrada =
        checkNotNull(acceso(c) {
            check(id == fonte.contaLocal)
            val actual = checkNotNull(entrada(fonte.asignacion_id))
            check(fonte.snapshot.mesmaMateria(actual.snapshot))
            val nova = cambio(actual).copy(pendenteLocal = true)
            check(nova.asignacion_id == fonte.asignacion_id)
            gardar(nova)
            nova
        })

    suspend fun importar(c: Context, e: CacheAsignacionEntrada, conta: String) = acceso(c) {
        check(id == conta)
        val f = arquivo(e.asignacion_id)
        if (f.exists() && entrada(e.asignacion_id)?.pendenteLocal != false) return@acceso
        if (!f.exists() && migrar(e) != null) return@acceso
        gardar(e.copy(contaLocal = id, pendenteLocal = false))
    }

    suspend fun confirmar(c: Context, lida: CacheAsignacionEntrada, resultado: SnapshotAsignacion) =
        acceso(c) {
            if (id != lida.contaLocal || entrada(lida.asignacion_id) != lida) return@acceso false
            gardar(lida.copy(snapshot = resultado, pendenteLocal = false))
            true
        } == true

    suspend fun gardarCentro(c: Context, valor: CacheCentroResposta, conta: String) = acceso(c) {
        check(id == conta)
        escribir(File(raiz, "centro.json"), valor)
    }
    suspend fun lerCentro(c: Context) = acceso(c) { ler<CacheCentroResposta>(File(raiz, "centro.json")) }
    suspend fun ultimaPreparacion(c: Context) = lerCentro(c)?.snapshot?.modificado_en
    suspend fun gardarAspectos(c: Context, valor: List<AspectoActitudeOut>, conta: String) = acceso(c) {
        check(id == conta)
        escribir(File(raiz, "aspectos.json"), valor)
    }
    suspend fun lerAspectos(c: Context) = acceso(c) { ler<List<AspectoActitudeOut>>(File(raiz, "aspectos.json")) }
}
