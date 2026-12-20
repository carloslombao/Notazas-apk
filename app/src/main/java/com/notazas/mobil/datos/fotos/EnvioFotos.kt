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
import com.notazas.mobil.datos.modelos.AsignacionManualIn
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

internal suspend fun actualizarCatalogo(api: NotazasApiService, almacen: AlmacenFotos): List<MateriaFotos> =
    withContext(Dispatchers.IO) {
        val materias = catalogoFotos(api.verCacheAsignacions(), api.verCacheCentro().snapshot)
        almacen.gardarCatalogo(materias)
        materias
    }

class EnvioFotos(contexto: Context, parametros: WorkerParameters) : CoroutineWorker(contexto, parametros) {
    companion object {
        private val exclusividade = Mutex()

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
        val fotos = almacen.pendentes()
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
                val materia = materias.single { it.asignacion.id == datos.asignacionId }
                val trimestre = trimestres.single { it.nome == datos.trimestre }
                val caderno = cadernos.getOrPut(datos.asignacionId to trimestre.id) {
                    api.verGradebookTrimestre(datos.asignacionId, trimestre.id)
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
        val nome = "${ficheiro.nameWithoutExtension}.jpg"
        // Se a resposta se perdeu, comprobar primeiro se o servidor
        // xa recibiu este UUID, incluso no segundo paso da asignación.
        if (datos.envioIniciado) {
            val existentes = api.listarFicheirosAlumno(alumno).filter { it.columna_id == columna }
            if (existentes.any { it.nome_orixinal == nome }) {
                check(ficheiro.delete())
                return
            }
            if (datos.pendenteId == null && existentes.any { it.nome_orixinal == null }) {
                // Servidor antigo sen nome orixinal: non repetir un POST incerto.
                error("Cómpre confirmar a recepción da foto")
            }
        }
        var pendente = datos.pendenteId
        if (pendente == null) {
            val parte = MultipartBody.Part.createFormData(
                "ficheiros", nome, jpeg.toRequestBody("image/jpeg".toMediaType())
            )
            almacen.gardar(datos.copy(envioIniciado = true), jpeg, ficheiro)
            val resposta = try {
                api.cargarTraballos(
                    listOf(parte), columna.toString().toRequestBody("text/plain".toMediaType())
                ).resultados.single()
            } catch (e: java.net.ConnectException) {
                almacen.gardar(datos.copy(envioIniciado = false), jpeg, ficheiro)
                throw e
            } catch (e: HttpException) {
                if (e.code() in 400..499) almacen.gardar(datos.copy(envioIniciado = false), jpeg, ficheiro)
                throw e
            }
            if (resposta.alumno_id != null) {
                check(resposta.alumno_id == alumno && resposta.ficheiro_id != null)
                check(ficheiro.delete())
                return
            }
            pendente = checkNotNull(resposta.pendente_id)
            // Se falla o segundo paso, repítese só a asignación, nunca a carga.
            almacen.gardar(datos.copy(pendenteId = pendente, envioIniciado = true), jpeg, ficheiro)
        }
        val resultado = api.asignarManual(AsignacionManualIn(pendente, alumno, columna))
        check(resultado.alumno_id == alumno && resultado.ficheiro_id != null)
        check(ficheiro.delete())
    }
}
