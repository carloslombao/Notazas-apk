package com.notazas.mobil.datos.fotos

import android.content.Context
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
            try {
                enviar()
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                if (e.code() == 401) Result.success() else reintentar()
            } catch (_: Exception) {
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
        if (fotos.isEmpty()) return Result.success()

        val api = ApiClient.paraFotos(sesion)
        val materias = actualizarCatalogo(api, almacen)
        val trimestres = api.listarTrimestres()
        val cadernos = mutableMapOf<Pair<Int, Int>, GradebookTrimestreOut>()
        var revisar = false
        for (ficheiro in fotos) {
            currentCoroutineContext().ensureActive()
            if (SesionLocal.cargar() != sesion) return Result.success()
            try {
                val (datos, jpeg) = try {
                    almacen.ler(ficheiro)
                } catch (_: java.io.IOException) {
                    revisar = true
                    continue
                }
                val materia = materias.single(datos::corresponde)
                val idReal = materia.asignacion.id
                check(idReal > 0)
                val trimestre = trimestres.single { it.nome == datos.trimestre }
                val caderno = cadernos.getOrPut(idReal to trimestre.id) {
                    api.verGradebookTrimestre(idReal, trimestre.id)
                }
                val columna = checkNotNull(datos.resolverColumna(materia, caderno.columnas))
                val alumno = checkNotNull(datos.resolverAlumno(caderno.filas))
                if (SesionLocal.cargar() != sesion) return Result.success()
                enviarUnha(api, almacen, ficheiro, datos, jpeg, columna, alumno)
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
        check(ficheiro.delete())
    }
}
