package com.notazas.mobil.datos.offline

import android.content.Context
import android.system.Os
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import com.notazas.mobil.datos.fotos.contaFotos
import com.notazas.mobil.datos.fotos.AlmacenFotos
import com.notazas.mobil.datos.fotos.AsignacionBox
import com.notazas.mobil.datos.fotos.MateriaFotos
import com.notazas.mobil.datos.local.CredenciaisRemotas
import com.notazas.mobil.datos.local.CredenciaisRemotasGardadas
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

        private fun arquivar(f: File) {
            // EncryptedFile autentica o nome, tamén na copia de seguridade.
            val destino = File(raiz, "anteriores").apply { mkdirs() }
            val copia = File(destino, f.name)
            if (!copia.exists()) f.renameTo(copia)
        }

        /** A versión 1.0.15 gardaba as materias nun cartafol común. Non abonda co id.
         * Comprobamos a ruta persoal e o docente ou o catálogo cifrado da sesión. */
        fun recuperarAnteriores(acceso: CredenciaisRemotasGardadas?) {
            val cartafol = File(app.filesDir, "cache_offline")
            val anteriores = cartafol.listFiles().orEmpty().filter {
                it.name.startsWith("asignacion_") && it.name.endsWith(".json")
            }
            if (anteriores.isEmpty()) return
            val catalogo by lazy { runCatching { AlmacenFotos(app, id).lerCatalogo() }.getOrDefault(emptyList()) }
            val centro by lazy { ler<CacheCentroResposta>(File(cartafol, "centro.json")) }
            val pendentes = app.getSharedPreferences("cache_offline_pendentes", Context.MODE_PRIVATE)
                .getStringSet("asignacions_pendentes", emptySet()).orEmpty()
            for (f in anteriores) {
                val e = ler<CacheAsignacionEntrada>(f) ?: continue
                val n = e.asignacion_id
                if (f.name != arquivo(n).name || n <= 0 || e.contaLocal != null) continue
                val s = e.snapshot
                val ruta = acceso?.nextcloudPersoal?.usuario?.let {
                    AsignacionBox(s.materia, s.curso_nome, s.grupo_letra, s.ano_academico).ruta(it)
                }
                val titular = !acceso?.emailDocente.isNullOrBlank() &&
                    acceso?.emailDocente.equals(s.profesor_email, true) && ruta == e.ruta_webdav
                if (!titular && (ruta != null && ruta != e.ruta_webdav ||
                        !e.coincideCoCatalogo(catalogo, centro?.snapshot))) continue
                val pendente = n.toString() in pendentes || e.pendenteLocal
                val actual = entrada(n)
                if (arquivo(n).exists() && actual == null) continue
                if (actual != null && (actual.ruta_webdav != e.ruta_webdav ||
                        !actual.snapshot.mesmaMateria(s))) continue
                runCatching {
                    if (actual == null || pendente) {
                        val datos = if (actual == null) s else fusionarSnapshots(s, actual.snapshot)
                        gardar(e.copy(snapshot = datos, contaLocal = id, pendenteLocal = pendente))
                    }
                    if (!File(raiz, "aspectos.json").exists() && e.coincideCoCatalogo(catalogo, centro?.snapshot)) {
                        ler<List<AspectoActitudeOut>>(File(cartafol, "aspectos_actitude.json"))?.let {
                            escribir(File(raiz, "aspectos.json"), it)
                        }
                    }
                    arquivar(f)
                }
            }
        }

        private fun CacheAsignacionEntrada.coincideCoCatalogo(
            catalogo: List<MateriaFotos>, centro: SnapshotCentro?
        ): Boolean {
            val a = catalogo.singleOrNull { it.asignacion.id == asignacion_id && it.asignacion.esMina &&
                it.ano == snapshot.ano_academico && it.asignacion.materia == snapshot.materia &&
                it.asignacion.grupo == snapshot.curso_nome + snapshot.grupo_letra } ?: return false
            val grupo = centro?.cursos?.singleOrNull { it.nome == snapshot.curso_nome && it.ano_academico == a.ano }
                ?.grupos?.singleOrNull { it.letra == snapshot.grupo_letra } ?: return false
            val fila = grupo.alumnado.filter { it.activo }.associateBy { it.apelidos to it.nome }
            return snapshot.alumnado.isNotEmpty() && snapshot.alumnado.all { alumno ->
                val uid = fila[alumno.apelidos to alumno.nome]?.qr_uid
                !uid.isNullOrBlank() && a.alumnos[uid] == "${alumno.nome} ${alumno.apelidos}".trim()
            }
        }

        // O servidor tamén pode acreditar a titularidade tras a primeira conexión.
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
            arquivar(vella)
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

    suspend fun recuperarAnteriores(c: Context) {
        if (!withContext(Dispatchers.IO) { File(c.filesDir, "cache_offline").isDirectory }) return
        val credenciais = try { CredenciaisRemotas.cargar() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
        acceso(c) { recuperarAnteriores(credenciais?.takeIf { it.contaFotos == id }) }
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

    /** BoxAbalar non ten os ids SQL. Un id negativo só identifica esta materia no móbil. */
    internal suspend fun engadirDeBox(c: Context, conta: String, ruta: String, s: SnapshotAsignacion) =
        acceso(c) {
            check(id == conta)
            if (ids().any { entrada(it)?.ruta_webdav == ruta }) return@acceso false
            var n = ruta.hashCode() or Int.MIN_VALUE
            while (arquivo(n).exists()) n = if (n == -1) Int.MIN_VALUE else n + 1
            gardar(CacheAsignacionEntrada(n, ruta, s, contaLocal = id))
            true
        } == true

    suspend fun importar(c: Context, e: CacheAsignacionEntrada, conta: String) = acceso(c) {
        check(id == conta)
        val f = arquivo(e.asignacion_id)
        if (f.exists() && entrada(e.asignacion_id)?.pendenteLocal != false) return@acceso
        val deBox = ids().filter { it < 0 }.mapNotNull { entrada(it) }.singleOrNull {
            it.ruta_webdav == e.ruta_webdav && it.snapshot.mesmaMateria(e.snapshot)
        }
        // Unha copia temporal con cambios queda como única copia ata que se confirme o envío.
        if (deBox?.pendenteLocal == true) return@acceso
        if (f.exists() || migrar(e) == null) gardar(e.copy(contaLocal = id, pendenteLocal = false))
        if (deBox != null) arquivo(deBox.asignacion_id).delete()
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
