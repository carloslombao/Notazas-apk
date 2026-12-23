package com.notazas.mobil.datos.fotos

import android.content.Context
import com.notazas.mobil.datos.offline.EstadoEnvios
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.notazas.mobil.datos.local.SesionLocal
import com.notazas.mobil.datos.modelos.ColumnaOut
import com.notazas.mobil.datos.modelos.GradebookTrimestreOut
import com.notazas.mobil.datos.rede.ApiClient
import com.notazas.mobil.datos.rede.NotazasApiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import java.io.File
import java.util.concurrent.TimeUnit

internal suspend fun actualizarCatalogo(
    api: NotazasApiService,
    almacen: AlmacenFotos,
    seleccion: Int? = null,
    trimestre: String? = null,
    columnas: List<ColumnaOut> = emptyList()
): List<MateriaFotos> = withContext(Dispatchers.IO) {
    val centro = api.verCacheCentro().snapshot
    val materias = try {
        catalogoFotos(api.verCacheAsignacions(), centro)
    } catch (e: HttpException) {
        if (e.code() != 400) throw e
        catalogoSenBox(api.listarAsignacions(), centro, almacen.lerCatalogo()).map {
            if (trimestre != null && it.asignacion.id == seleccion) it.conTraballos(trimestre, columnas) else it
        }
    }
    almacen.gardarCatalogo(materias)
    materias
}

class EnvioFotos(contexto: Context, parametros: WorkerParameters) : CoroutineWorker(contexto, parametros) {
    companion object {
        private val exclusividade = Mutex()

        internal fun gardarCaptura(almacen: AlmacenFotos, datos: DatosFoto, jpeg: ByteArray, repetir: File?): File {
            if (repetir != null && exclusividade.tryLock()) {
                try {
                    if (repetir in almacen.pendentes() && !almacen.precisaRevision(repetir) &&
                        almacen.lerDatos(repetir) == datos) return almacen.gardar(datos, jpeg, repetir)
                } finally {
                    exclusividade.unlock()
                }
            }
            return almacen.gardar(datos, jpeg)
        }

        // Non retirar unha foto durante un POST nin se se perdeu a confirmación.
        internal suspend fun retirarPendente(contexto: Context, conta: String, ficheiro: File) =
            withContext(Dispatchers.IO) {
                exclusividade.withLock {
                    check(SesionLocal.cargar()?.contaFotos == conta)
                    val almacen = AlmacenFotos(contexto, conta)
                    check(ficheiro in almacen.pendentes() && !almacen.precisaRevision(ficheiro))
                    check(almacen.ler(ficheiro).first.ficheirosPrevios == null)
                    check(ficheiro.delete())
                }
            }

        // Un aviso novo pode adiantar un reintento que estaba esperando.
        // Nunca se cancela un POST que xa está en curso.
        fun programar(contexto: Context, reintento: Boolean = false) {
            val tarefa = OneTimeWorkRequestBuilder<EnvioFotos>()
                .setInputData(workDataOf("reintento" to reintento))
                .setInitialDelay(if (reintento) 30L else 0L, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .build()
            val xestor = WorkManager.getInstance(contexto)
            if (reintento) {
                xestor.enqueueUniqueWork("reintentar-fotos", ExistingWorkPolicy.KEEP, tarefa)
            } else {
                xestor.enqueue(tarefa)
            }
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        exclusividade.withLock {
            SesionLocal.iniciar(applicationContext)
            com.notazas.mobil.datos.local.CredenciaisRemotas.iniciar(applicationContext)
            val conta = SesionLocal.cargar()?.contaFotos
            suspend fun aviso(texto: String) = EstadoEnvios.rexistrar(applicationContext, conta, "Fotos", texto)
            try {
                enviar()
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                aviso(if (e.code() == 401) "Volve iniciar sesión para enviar fotos." else "O servidor non confirmou o envío das fotos.")
                if (e.code() == 401 && conta != null && AlmacenFotos(applicationContext, conta).traballos().isEmpty()) Result.success() else reintentar()
            } catch (_: Exception) {
                aviso("Datos gardados no móbil. Reintentarase o envío.")
                reintentar()
            }
        }
    }

    private fun reintentar(): Result {
        if (inputData.getBoolean("reintento", false)) return Result.retry()
        programar(applicationContext, reintento = true)
        return Result.success()
    }

    private suspend fun enviar(): Result {
        SesionLocal.iniciar(applicationContext)
        val sesion = SesionLocal.cargar() ?: return Result.success()
        val almacen = AlmacenFotos(applicationContext, sesion.contaFotos)
        val fotos = almacen.pendentes().filterNot { almacen.precisaRevision(it) }
        val notas = almacen.avaliacions().filterNot(almacen::precisaRevision)
        val traballos = almacen.traballos()
        if (fotos.isEmpty() && notas.isEmpty() && traballos.isEmpty()) return Result.success()

        if (traballos.isNotEmpty()) {
            try {
                enviarTraballosBox(applicationContext, sesion, almacen, traballos)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                EstadoEnvios.rexistrar(applicationContext, sesion.contaFotos, "Traballos",
                    "Non se confirmou o envío a BoxAbalar. Tentarase tamén polo servidor.")
            }
        }
        val api = ApiClient.paraFotos(sesion)
        var materias = actualizarCatalogo(api, almacen)
        val trimestres = api.listarTrimestres()
        val cadernos = mutableMapOf<Pair<Int, Int>, GradebookTrimestreOut>()
        var revisar = false
        // Primeiro crear os traballos, mesmo os que aínda non teñen fotos.
        val porCrear = mutableSetOf<String>()
        for (f in traballos) {
            if (!sesion.mesma(SesionLocal.cargar())) return Result.success()
            try {
                val novo = almacen.lerTraballo(f)
                porCrear.add(novo.uid)
                val m = materias.single(novo::corresponde)
                val id = m.asignacion.id
                check(id > 0)
                val t = trimestres.single { it.nome == novo.trimestre }
                val creada = api.crearTraballoPendente(id, novo.uid, novo.solicitude(t.id))
                check(creada.uid == novo.uid && creada.asignacion_id == id && creada.trimestre_id == t.id)
                val caderno = api.verGradebookTrimestre(id, t.id)
                check(caderno.columnas.any { it.uid == novo.uid })
                cadernos[id to t.id] = caderno
                materias = materias.map { if (it == m) m.conTraballos(t.nome, caderno.columnas) else it }
                almacen.gardarCatalogo(materias)
                check(f.delete())
                porCrear.remove(novo.uid)
            } catch (e: CancellationException) { throw e }
            catch (e: HttpException) {
                if (e.code() == 401 || e.code() >= 500) throw e
                revisar = true
            } catch (_: Exception) { revisar = true }
        }
        for (ficheiro in fotos + notas) {
            currentCoroutineContext().ensureActive()
            if (!sesion.mesma(SesionLocal.cargar())) return Result.success()
            try {
                val avaliacion = if (ficheiro.extension == "avaliacion") almacen.lerNota(ficheiro) else null
                val (datos, jpeg) = try {
                    if (avaliacion == null) almacen.ler(ficheiro) else avaliacion.datos to byteArrayOf()
                } catch (_: java.io.IOException) {
                    revisar = true
                    continue
                }
                if (datos.columnaUid in porCrear) continue
                val materia = materias.single(datos::corresponde)
                val idReal = materia.asignacion.id
                check(idReal > 0)
                val trimestre = trimestres.single { it.nome == datos.trimestre }
                val caderno = cadernos.getOrPut(idReal to trimestre.id) {
                    api.verGradebookTrimestre(idReal, trimestre.id)
                }
                val columna = checkNotNull(datos.resolverColumna(materia, caderno.columnas))
                val alumno = checkNotNull(datos.resolverAlumno(caderno.filas))
                if (!sesion.mesma(SesionLocal.cargar())) return Result.success()
                if (avaliacion == null) {
                    enviarUnha(api, almacen, ficheiro, datos, jpeg, columna, alumno)
                } else {
                    val modelo = avaliacion.rubrica
                    check(caderno.columnas.single { it.id == columna }.rubrica == modelo)
                    val valor = checkNotNull(modelo.nota(avaliacion.estrelas))
                    val resposta = try {
                        api.gardarNota(com.notazas.mobil.datos.modelos.NotaUpdateIn(
                            columna, alumno, valor, estrelas = avaliacion.estrelas,
                            avaliada_en = avaliacion.instante
                        ))
                    } catch (e: HttpException) {
                        if (e.code() != 409) throw e
                        almacen.marcarConflito(ficheiro, avaliacion)
                        continue
                    }
                    check(resposta.estrelas == avaliacion.estrelas)
                    almacen.confirmarNota(ficheiro, avaliacion)
                }
                if (!ficheiro.exists()) EstadoEnvios.rexistrar(applicationContext, sesion.contaFotos, "Fotos")
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                if (e.code() == 401 || e.code() >= 500) throw e
                revisar = true
            } catch (e: java.io.IOException) {
                throw e
            } catch (_: Exception) {
                // Un traballo borrado ou unha matrícula ambigua non bloquean o resto.
                revisar = true
            }
        }
        if (revisar || (almacen.pendentes() + almacen.avaliacions()).any { almacen.precisaRevision(it) })
            EstadoEnvios.rexistrar(applicationContext, sesion.contaFotos, "Fotos", "Revisa os traballos pendentes de envío.")
        return if (revisar) reintentar() else Result.success()
    }

    private suspend fun enviarUnha(
        api: NotazasApiService, almacen: AlmacenFotos, ficheiro: File, datos: DatosFoto,
        jpeg: ByteArray, columna: Int, alumno: Int
    ) {
        val ids = api.listarFicheirosAlumno(alumno)
            .filter { it.columna_id == columna && it.tipo == "traballo" }
            .map { it.id }.toSet()
        // O servidor renomea a imaxe e non devolve o UUID do cliente ao listar.
        // Se a resposta se perdeu e apareceu unha foto, pedir comprobación
        // antes de duplicala ou de borrar a única copia do teléfono.
        if (datos.ficheirosPrevios != null && (ids - datos.ficheirosPrevios).isNotEmpty()) {
            val recibo = try {
                api.reciboFoto(columna, ficheiro.nameWithoutExtension)
            } catch (e: HttpException) {
                if (e.code() != 404) throw e
                null
            }
            if (recibo?.alumno_id == alumno && recibo.ficheiro_id in ids) {
                almacen.anotar(datos)
                check(ficheiro.delete())
            } else almacen.marcarParaRevisar(ficheiro)
            return
        }
        if (datos.ficheirosPrevios == null) {
            almacen.gardar(datos.copy(ficheirosPrevios = ids), jpeg, ficheiro)
        }
        val parte = MultipartBody.Part.createFormData(
            "imaxe", "${ficheiro.nameWithoutExtension}.jpg", jpeg.toRequestBody("image/jpeg".toMediaType())
        )
        val texto = "text/plain".toMediaType()
        val resposta = api.importarFoto(parte, datos.qr.toRequestBody(texto), columna.toString().toRequestBody(texto),
            ficheiro.nameWithoutExtension.toRequestBody(texto))
        check(resposta.alumno_id == alumno && resposta.ficheiro_id != null)
        almacen.anotar(datos)
        check(ficheiro.delete())
    }
}
