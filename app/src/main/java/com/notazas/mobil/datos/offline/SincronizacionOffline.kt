package com.notazas.mobil.datos.offline

import android.content.Context
import android.util.Log
import com.notazas.mobil.datos.fotos.AlmacenFotos
import com.notazas.mobil.datos.fotos.CentroFotos
import com.notazas.mobil.datos.fotos.propias
import com.notazas.mobil.datos.local.SesionGardada
import com.notazas.mobil.datos.local.CredenciaisRemotasGardadas
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import com.notazas.mobil.datos.fotos.catalogoFotos
import com.notazas.mobil.datos.fotos.contaFotos
import com.notazas.mobil.datos.local.SesionLocal
import com.notazas.mobil.datos.local.CredenciaisRemotas
import com.notazas.mobil.datos.rede.ApiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private const val TAG = "SincronizacionOffline"
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** Resultado do botón "Sincronizar" para amosar na UI. */
data class ResultadoSincronizacionTotal(val mensaxe: String, val todoOk: Boolean)

/**
 * Botón "Sincronizar" de Axustes. Sempre fala con BoxAbalar DIRECTAMENTE
 * (WebDAV), tamén se o móbil está na wifi do colexio e o servidor do cole
 * é alcanzable: non depende del.
 *   1) Fusión por rexistro de TODAS as materias co que haxa en BoxAbalar
 *      (sube os cambios feitos no móbil e trae os dos outros dispositivos).
 *   2) Se se chega a un servidor Notazas, pídelle que tamén fusione BoxAbalar
 *      coa súa base de datos (POST /nextcloud/sync), e logo refréscase a
 *      caché offline co que ten o servidor. Se non se chega, non é un erro.
 */
suspend fun sincronizarTodo(contexto: Context): ResultadoSincronizacionTotal =
    withContext(Dispatchers.Default) { sincronizarTodoInterno(contexto) }

@Volatile private var ultimoRefrescoCacheMs = System.currentTimeMillis()

/**
 * Refresca a caché offline co servidor SEN repetilo en cada apertura dunha pantalla: descargar e
 * cifrar todos os snapshots é caro (rede, JSON grande, cifrado en disco). A app xa o fai ao
 * arrancar (MainActivity), polo que só se volve facer se pasaron `minutos` desde o último refresco.
 */
suspend fun refrescarCacheSeFaiFalta(contexto: Context, minutos: Long = 10) {
    val agora = System.currentTimeMillis()
    if (agora - ultimoRefrescoCacheMs < minutos * 60_000) return
    ultimoRefrescoCacheMs = agora
    withContext(Dispatchers.Default) { prepararParaForaDoColexio(contexto) }
}

private suspend fun sincronizarTodoInterno(contexto: Context): ResultadoSincronizacionTotal {
    val partes = mutableListOf<String>()
    var todoOk = true

    val boxAbalar = try {
        val materias = materiasSenServidor(contexto)
        if (materias.isEmpty()) ResultadoSincronizacion(1, 0,
            listOf("Non se atoparon materias verificadas. Revisa o acceso a BoxAbalar ou conecta co colexio."))
        else sincronizarTodasConBoxAbalar(contexto)
    } catch (e: Exception) {
        Log.w(TAG, "Erro sincronizando con BoxAbalar", e)
        ResultadoSincronizacion(1, 0, listOf(e.message ?: e.javaClass.simpleName))
    }
    partes.add("BoxAbalar: ${boxAbalar.mensaxe}")
    if (!boxAbalar.todoOk) todoOk = false

    val contaInicial = SesionLocal.cargar()?.contaFotos
    val servidor = try {
        ApiClient.servizo.sincronizarServidor()
    } catch (e: Exception) {
        Log.i(TAG, "Sen servidor Notazas accesible (ou sen sesión): só BoxAbalar", e)
        null
    }
    EstadoEnvios.rexistrar(contexto, contaInicial, "Servidor",
        if (servidor?.ok == true) null else "Servidor sen confirmar. Comproba a conexión co colexio.")
    if (servidor != null) {
        partes.add("Servidor: ${servidor.mensaxe}")
        if (!servidor.ok) todoOk = false
        // O servidor xa fusionou: tráese a caché completa (non pisa o que quede pendente).
        prepararParaForaDoColexio(contexto)
    } else {
        partes.add("Servidor: non accesible, só se sincronizou con BoxAbalar.")
    }
    // Avisos de aniversario: as datas saen dos snapshots de BoxAbalar que acaban de sincronizarse
    // (non do servidor), polo que se refrescan sempre, haxa ou non servidor.
    try {
        if (com.notazas.mobil.datos.cumpleanos.AxustesCumpleanos.ler(contexto).activado) {
            com.notazas.mobil.datos.cumpleanos.AlmacenCumpleanos.actualizarDesdeCache(contexto)
        }
    } catch (e: Exception) {
        Log.w(TAG, "Non se puido refrescar a lista de aniversarios", e)
    }
    return ResultadoSincronizacionTotal(partes.joinToString("\n"), todoOk)
}

/** Resultado de "Preparar para fóra do colexio", para amosar na UI. */
sealed class ResultadoPreparacion {
    data class Ok(val numAsignacions: Int) : ResultadoPreparacion()
    data class Erro(val mensaxe: String) : ResultadoPreparacion()
}

/**
 * Chámase SÓ estando en liña (coa API normal do colexio ou da casa):
 * pide os snapshots xa feitos polo servidor (/nextcloud/cache/...) e
 * gárdaos en local cifrados, para que ActitudeViewModel/DestrezasViewModel
 * poidan seguir lendo e escribindo cando despois non haxa NINGÚN servidor
 * accesible. É a vía MÁIS COMPLETA (le a base de datos do servidor
 * directamente), pero só funciona cando se chega a ese servidor.
 */
suspend fun prepararParaForaDoColexio(contexto: Context): ResultadoPreparacion {
    return try {
        val sesion = checkNotNull(SesionLocal.cargar())
        // Ao arrincar, a UI pode non ter restaurado aínda a URL e o token.
        val api = ApiClient.paraFotos(sesion)
        val asignacions = api.verCacheAsignacions()
        check(sesion.mesma(SesionLocal.cargar()))
        var fallos = 0
        for (entrada in asignacions) {
            try {
                CacheOffline.importar(contexto, entrada, sesion.contaFotos)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fallos++
            }
        }
        val centro = api.verCacheCentro()
        CacheOffline.gardarCentro(contexto, centro, sesion.contaFotos)
        CacheOffline.gardarAspectos(contexto, api.listarAspectosActitude(), sesion.contaFotos)
        if (sesion.mesma(SesionLocal.cargar())) {
            withContext(Dispatchers.IO) {
                try {
                    AlmacenFotos(contexto.applicationContext, sesion.contaFotos)
                        .gardarCatalogo(catalogoFotos(asignacions, centro.snapshot))
                } catch (e: Exception) {
                    Log.w(TAG, "Non se puido actualizar o catálogo da cámara", e)
                }
            }
        }

        if (fallos == 0) ResultadoPreparacion.Ok(asignacions.size)
        else ResultadoPreparacion.Erro("Quedaron $fallos materias por recuperar.")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ResultadoPreparacion.Erro(
            "Non se puido preparar: ${e.message ?: "erro descoñecido"}. Tes que estar conectado a un servidor Notazas (cole ou casa) e ter configurado o teu BoxAbalar persoal."
        )
    }
}

private val recuperando = Mutex()

/** Primeiro o disco, mesmo en modo avión. Se non hai copias, agardar pola
 * reconstrución de BoxAbalar antes de declarar baleiro o caderno. */
suspend fun materiasSenServidor(c: Context): List<CacheAsignacionEntrada> = withContext(Dispatchers.IO) {
    val conta = SesionLocal.cargar()?.contaFotos ?: return@withContext emptyList()
    CacheOffline.recuperarAnteriores(c)
    val locais = CacheOffline.listarAsignacionsCacheadas(c)
    if (locais.isEmpty()) recuperarDeBox(c, conta, soSeBaleiro = true)
    if (SesionLocal.cargar()?.contaFotos != conta) emptyList()
    else locais.ifEmpty { CacheOffline.listarAsignacionsCacheadas(c) }
}

private suspend fun recuperarDeBox(c: Context, conta: String, soSeBaleiro: Boolean = false) = recuperando.withLock {
    if (soSeBaleiro && CacheOffline.listarAsignacionsCacheadas(c).isNotEmpty()) return@withLock
    try {
        val sesion = SesionLocal.cargar() ?: return@withLock
        if (sesion.contaFotos != conta) return@withLock
        val acceso = CredenciaisRemotas.cargar() ?: CredenciaisRemotas.recuperarAccesoAntigo(sesion)
            ?: return@withLock
        CacheOffline.recuperarAnteriores(c)
        val persoal = acceso.nextcloudPersoal ?: return@withLock
        if (acceso.contaFotos != conta) return@withLock
        val cliente = WebDavClient(acceso.urlServidorCentro, acceso.usuarioCentro, acceso.tokenCentro)
        val cifrado = cliente.ler("/Notazas/centro.json") ?: return@withLock
        val centro = json.decodeFromString<CentroFotos>(FernetCifrado.descifrar(cifrado, acceso.notazasFieldKey))
        val web = WebDavClient(persoal.urlServidor, persoal.usuario, persoal.token)
        recuperarMateriasBox(c, sesion, acceso, centro) { ruta ->
            web.ler(ruta)?.let { json.decodeFromString<SnapshotAsignacion>(FernetCifrado.descifrar(it, acceso.notazasFieldKey)) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Log.w(TAG, "Non se puido recuperar o índice de BoxAbalar")
    }
    Unit
}

internal suspend fun recuperarMateriasBox(c: Context, sesion: SesionGardada, acceso: CredenciaisRemotasGardadas,
    centro: CentroFotos, descargar: suspend (String) -> SnapshotAsignacion?) {
    val conta = sesion.contaFotos
    if (acceso.contaFotos != conta || !sesion.mesma(SesionLocal.cargar())) return
    val usuario = acceso.nextcloudPersoal?.usuario ?: return
    val propias = centro.propias(sesion, acceso) ?: return
    if (propias.isEmpty()) return
    val filtrado = SnapshotCentro(cursos = centro.cursos, modificado_en = centro.modificado_en)
    CacheOffline.gardarCentro(c, CacheCentroResposta("/Notazas/centro.json", filtrado), conta)
    val locais = CacheOffline.listarAsignacionsCacheadas(c).map { it.ruta_webdav }.toSet()
    val unicas = propias.groupBy { it.ruta(usuario) }.filter { (ruta, lista) -> lista.size == 1 && ruta !in locais }
    for (lote in unicas.entries.chunked(3)) coroutineScope {
        lote.map { (ruta, lista) ->
            async {
                try {
                    val a = lista.single()
                    val s = descargar(ruta) ?: return@async
                    if (!a.corresponde(s) || s.profesor_email.isNullOrBlank() ||
                        !s.profesor_email.equals(a.profesor_email, true) || !sesion.mesma(SesionLocal.cargar())) return@async
                    CacheOffline.engadirDeBox(c, conta, ruta, s)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Log.w(TAG, "Unha materia non se puido recuperar. Continúase coas demais.")
                }
            }
        }.awaitAll()
    }
}

/**
 * Vía alternativa cando NON hai ningún servidor local accesible (nin
 * cole nin casa): le os snapshots directamente de BoxAbalar e
 * actualiza a caché local se hai unha versión máis nova — por
 * exemplo, porque o PC fixo cambios e os subiu (botón "Sincronizar
 * agora" ou ao pechar sesión) despois da última vez que o móbil
 * estivo en rede local.
 *
 * NUNCA sobrescribe unha asignación que teña cambios locais sen
 * subir aínda (está na lista de "pendentes"): iso perdería ese
 * traballo. Nese caso, esa asignación en concreto quédase coa súa
 * versión local ata que se sincronice.
 */
suspend fun actualizarCacheOfflineDirectoDeBoxAbalar(contexto: Context): Boolean {
    val sesion = SesionLocal.cargar() ?: return false
    val credenciais = CredenciaisRemotas.cargar() ?: CredenciaisRemotas.recuperarAccesoAntigo(sesion) ?: return false
    val conta = credenciais.contaFotos ?: return false
    val persoal = credenciais.nextcloudPersoal
    CacheOffline.recuperarAnteriores(contexto)
    val anteriores = CacheOffline.listarAsignacionsCacheadas(contexto)
    recuperarDeBox(contexto, conta)
    var algunhaActualizada = anteriores.isEmpty() && CacheOffline.listarAsignacionsCacheadas(contexto).isNotEmpty()

    if (persoal != null) {
        val pendentes = CacheOffline.listarPendentesIds(contexto)
        val cliente = WebDavClient(persoal.urlServidor, persoal.usuario, persoal.token)
        for (entrada in anteriores) {
            if (entrada.contaLocal != conta || entrada.asignacion_id in pendentes) continue // non pisar cambios locais sen subir
            try {
                val remoto = cliente.ler(entrada.ruta_webdav) ?: continue
                val snapshotRemoto = json.decodeFromString(
                    SnapshotAsignacion.serializer(),
                    FernetCifrado.descifrar(remoto, credenciais.notazasFieldKey)
                )
                if (snapshotRemoto.modificado_en > entrada.snapshot.modificado_en &&
                    snapshotRemoto.profesor_email.equals(entrada.snapshot.profesor_email, true)) {
                    check(entrada.snapshot.mesmaMateria(snapshotRemoto))
                    CacheOffline.confirmar(contexto, entrada, snapshotRemoto)
                    algunhaActualizada = true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Non se puido refrescar '${entrada.ruta_webdav}' directo de BoxAbalar", e)
            }
        }
    }

    val centroActual = CacheOffline.lerCentro(contexto)
    if (persoal == null && centroActual != null) {
        try {
            val clienteCentro = WebDavClient(credenciais.urlServidorCentro, credenciais.usuarioCentro, credenciais.tokenCentro)
            val remoto = clienteCentro.ler(centroActual.ruta_webdav)
            if (remoto != null) {
                val snapshotRemoto = json.decodeFromString(
                    SnapshotCentro.serializer(),
                    FernetCifrado.descifrar(remoto, credenciais.notazasFieldKey)
                )
                if (snapshotRemoto.modificado_en > centroActual.snapshot.modificado_en) {
                    CacheOffline.gardarCentro(contexto, centroActual.copy(snapshot = snapshotRemoto), conta)
                    algunhaActualizada = true
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Non se puido refrescar centro.json directo de BoxAbalar", e)
        }
    }
    return algunhaActualizada
}

/** Punto de entrada único: proba primeiro a v\u00eda completa (servidor
 * local, se se chega a el) e, se non, a directa contra BoxAbalar. */
suspend fun actualizarCacheOffline(contexto: Context) {
    val resultado = prepararParaForaDoColexio(contexto)
    if (resultado is ResultadoPreparacion.Erro) {
        try {
            actualizarCacheOfflineDirectoDeBoxAbalar(contexto)
        } catch (e: Exception) {
            Log.w(TAG, "Non se puido actualizar a cach\u00e9 offline directo de BoxAbalar", e)
        }
    }
}
