package com.notazas.mobil.datos.fotos

import android.content.Context
import com.notazas.mobil.datos.local.CredenciaisRemotas
import com.notazas.mobil.datos.local.CredenciaisRemotasGardadas
import com.notazas.mobil.datos.local.SesionGardada
import com.notazas.mobil.datos.local.SesionLocal
import com.notazas.mobil.datos.offline.CacheAsignacionEntrada
import com.notazas.mobil.datos.offline.CacheOffline
import com.notazas.mobil.datos.offline.FernetCifrado
import com.notazas.mobil.datos.offline.fusionarSnapshots
import com.notazas.mobil.datos.offline.SnapshotAlumnoBase
import com.notazas.mobil.datos.offline.SnapshotAsignacion
import com.notazas.mobil.datos.offline.SnapshotCentro
import com.notazas.mobil.datos.offline.SnapshotCurso
import com.notazas.mobil.datos.offline.SnapshotTrimestre
import com.notazas.mobil.datos.offline.WebDavClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Só se len os campos necesarios para identificar as materias propias.
// O ficheiro completo do centro nunca se escribe no móbil.
@Serializable
internal data class CentroFotos(
    val cursos: List<SnapshotCurso>,
    val asignacions: List<AsignacionBox>,
    val usuarios: List<DocenteBox>,
    val modificado_en: String
)

@Serializable
internal data class DocenteBox(
    val email: String? = null,
    val nome: String,
    val apelidos: String,
    val activo: Boolean = true,
    val nextcloud_persoal: ContaBox? = null
)

@Serializable
internal data class ContaBox(val usuario_nextcloud: String)

@Serializable
internal data class AsignacionBox(
    val materia: String,
    val curso_nome: String,
    val grupo_letra: String,
    val ano_academico: String,
    val profesor_email: String? = null,
    val substituto_email: String? = null
) {
    val grupo get() = curso_nome + grupo_letra

    fun ruta(usuario: String): String {
        val ano = ano_academico.replace('/', '-')
        val nome = materia.replace(' ', '_')
        return "/Notazas/$ano/$grupo/${nome}_$usuario.json"
    }

    fun corresponde(s: SnapshotAsignacion) =
        s.materia == materia && s.curso_nome == curso_nome &&
            s.grupo_letra == grupo_letra && s.ano_academico == ano_academico
}

internal data class CatalogoCamara(val materias: List<MateriaFotos>, val desdeBox: Boolean)

private val jsonFotos = Json { ignoreUnknownKeys = true }

private suspend fun <T> tentarLectura(ler: suspend () -> T): T? = try {
    ler()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

internal fun CentroFotos.propias(sesion: SesionGardada, acceso: CredenciaisRemotasGardadas): List<AsignacionBox>? {
    if (acceso.contaFotos != null && acceso.contaFotos != sesion.contaFotos) return null
    val docente = usuarios.singleOrNull { u ->
        if (!acceso.emailDocente.isNullOrBlank()) {
            u.email.equals(acceso.emailDocente, ignoreCase = true)
        } else {
            // Sesións anteriores á vinculación da conta no QR de acceso.
            val persoal = acceso.nextcloudPersoal
            u.nome == sesion.usuario.nome && u.apelidos == sesion.usuario.apelidos &&
                (persoal == null || u.nextcloud_persoal?.usuario_nextcloud == persoal.usuario)
        }
    } ?: return null
    if (!docente.activo) return emptyList()
    val email = docente.email?.takeIf { it.isNotBlank() } ?: return null
    return asignacions.filter {
        email.equals(it.profesor_email, true) || email.equals(it.substituto_email, true)
    }
}

internal fun CentroFotos.verificarAccesoAntigo(
    sesion: SesionGardada, acceso: CredenciaisRemotasGardadas, catalogo: List<MateriaFotos>
): CredenciaisRemotasGardadas? {
    if (acceso.contaFotos != null || sesion.usuario.id <= 0) return null
    val usuario = acceso.nextcloudPersoal?.usuario?.takeIf { it.isNotBlank() } ?: return null
    val docente = usuarios.singleOrNull { it.nextcloud_persoal?.usuario_nextcloud == usuario } ?: return null
    if (!docente.activo || docente.nome != sesion.usuario.nome || docente.apelidos != sesion.usuario.apelidos ||
        docente.email.isNullOrBlank()) return null
    val propias = propias(sesion, acceso) ?: return null
    val coincide = propias.any { a ->
        val local = catalogo.singleOrNull { it.ano == a.ano_academico && it.asignacion.esMina &&
            it.asignacion.materia == a.materia && it.asignacion.grupo == a.grupo } ?: return@any false
        val grupo = cursos.singleOrNull { it.nome == a.curso_nome && it.ano_academico == a.ano_academico }
            ?.grupos?.singleOrNull { it.letra == a.grupo_letra }
        grupo?.alumnado.orEmpty().any { it.activo && it.qr_uid.isNotBlank() &&
            local.alumnos[it.qr_uid] == "${it.nome} ${it.apelidos}".trim() }
    }
    return if (coincide) acceso.copy(contaFotos = sesion.contaFotos, emailDocente = docente.email) else null
}

/** A falta dun ficheiro persoal non debe impedir refrescar os QR do grupo.
 * Os ids negativos só identifican materias na pantalla local. */
internal suspend fun CentroFotos.descargarMaterias(
    propias: List<AsignacionBox>,
    anteriores: List<MateriaFotos>,
    locais: List<CacheAsignacionEntrada>,
    usuario: String?,
    descargar: suspend (String) -> SnapshotAsignacion?
): List<MateriaFotos> = coroutineScope {
    val limite = Semaphore(3)
    val centro = SnapshotCentro(cursos = cursos, modificado_en = modificado_en)
    propias.mapIndexed { indice, a ->
        async {
            val anterior = anteriores.singleOrNull {
                it.ano == a.ano_academico && it.asignacion.materia == a.materia && it.asignacion.grupo == a.grupo
            }
            val ruta = usuario?.let(a::ruta)
            val local = locais.singleOrNull { it.ruta_webdav == ruta && a.corresponde(it.snapshot) }
            val remota = if (ruta == null) null else limite.withPermit {
                tentarLectura { descargar(ruta) }?.takeIf(a::corresponde)
            }
            val actual = if (local != null && remota != null) {
                tentarLectura { fusionarSnapshots(local.snapshot, remota,
                    maxOf(local.snapshot.modificado_en, remota.modificado_en)) } ?: local.snapshot
            } else local?.snapshot ?: remota
            val grupo = cursos.singleOrNull { it.nome == a.curso_nome && it.ano_academico == a.ano_academico }
                ?.grupos?.singleOrNull { it.letra == a.grupo_letra } ?: return@async null
            val listado = grupo.alumnado.filter { it.activo }.map { SnapshotAlumnoBase(it.nome, it.apelidos, qr_uid = it.qr_uid) }
            val materia = SnapshotAsignacion(
                materia = a.materia, curso_nome = a.curso_nome, grupo_letra = a.grupo_letra,
                ano_academico = a.ano_academico, alumnado = listado,
                trimestres = actual?.trimestres.orEmpty(), modificado_en = actual?.modificado_en.orEmpty()
            )
            val id = anterior?.asignacion?.id?.takeIf { it > 0 } ?: -1 - indice
            val entrada = CacheAsignacionEntrada(id, ruta.orEmpty(), materia)
            val nova = catalogoFotos(listOf(entrada), centro).single()
            if (anterior == null) nova
            else if (actual == null) nova.copy(traballos = anterior.traballos,
                idsPorTrimestre = anterior.idsPorTrimestre, modificadoEn = anterior.modificadoEn)
            else if (anterior.modificadoEn > actual.modificado_en) {
                // A data global máis nova pode corresponder a unha soa nota.
                // Incorporar tamén traballos que só existan no outro equipo.
                val previos = materia.copy(trimestres = anterior.traballos.mapValues {
                    SnapshotTrimestre(columnas = it.value)
                }, modificado_en = anterior.modificadoEn)
                val soColumnas = actual.copy(alumnado = listado, trimestres = actual.trimestres.mapValues {
                    SnapshotTrimestre(columnas = it.value.columnas)
                }, xade_final = emptyList())
                val union = fusionarSnapshots(previos, soColumnas, anterior.modificadoEn)
                nova.copy(traballos = union.trimestres.mapValues { (_, tr) -> tr.columnas.filter { it.tipo == "traballo" } },
                    modificadoEn = anterior.modificadoEn)
            } else nova
        }
    }.awaitAll().filterNotNull()
}

internal suspend fun catalogoSenServidor(contexto: Context, conta: String): CatalogoCamara =
    withContext(Dispatchers.IO) {
        val sesion = SesionLocal.cargar()
        if (sesion == null || sesion.contaFotos != conta) return@withContext CatalogoCamara(emptyList(), false)
        val almacen = AlmacenFotos(contexto.applicationContext, conta)
        val gardado = tentarLectura { almacen.lerCatalogo() }.orEmpty()
        CacheOffline.recuperarAnteriores(contexto)
        val cache = CacheOffline.listarAsignacionsCacheadas(contexto).filter { it.contaLocal == conta }
        val doCaderno = CacheOffline.lerCentro(contexto)?.let { catalogoFotos(cache, it.snapshot) }.orEmpty()
        if (!sesion.mesma(SesionLocal.cargar())) return@withContext CatalogoCamara(emptyList(), false)
        val local = CatalogoCamara(gardado + doCaderno.filter { nova ->
            nova.alumnos.isNotEmpty() && gardado.none { it.ano == nova.ano &&
                it.asignacion.materia == nova.asignacion.materia && it.asignacion.grupo == nova.asignacion.grupo }
        }, false)
        val acceso = tentarLectura { CredenciaisRemotas.cargar() ?: CredenciaisRemotas.recuperarAccesoAntigo(sesion) }
            ?: return@withContext local
        if (acceso.contaFotos != null && acceso.contaFotos != conta) return@withContext local

        val centro = tentarLectura {
            val cliente = WebDavClient(acceso.urlServidorCentro, acceso.usuarioCentro, acceso.tokenCentro)
            val cifrado = cliente.ler("/Notazas/centro.json") ?: return@tentarLectura null
            jsonFotos.decodeFromString<CentroFotos>(FernetCifrado.descifrar(cifrado, acceso.notazasFieldKey))
        } ?: return@withContext local
        val propias = centro.propias(sesion, acceso) ?: return@withContext local
        val persoal = acceso.nextcloudPersoal
        val cliente = persoal?.let { WebDavClient(it.urlServidor, it.usuario, it.token) }
        val materias = centro.descargarMaterias(propias, gardado, cache, persoal?.usuario) { ruta ->
            cliente?.ler(ruta)?.let { cifrado ->
                jsonFotos.decodeFromString<SnapshotAsignacion>(FernetCifrado.descifrar(cifrado, acceso.notazasFieldKey))
            }
        }
        if (!sesion.mesma(SesionLocal.cargar())) return@withContext CatalogoCamara(emptyList(), false)
        tentarLectura { almacen.gardarCatalogo(materias) }
        CatalogoCamara(materias, true)
    }
