package com.notazas.mobil.ui.screens.probas

import android.app.Application
import com.notazas.mobil.datos.modelos.Rubrica
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.notazas.mobil.datos.fotos.*
import com.notazas.mobil.datos.local.SeleccionActual
import com.notazas.mobil.datos.local.SesionLocal
import com.notazas.mobil.datos.modelos.Asignacion
import com.notazas.mobil.datos.modelos.AsignacionManualIn
import com.notazas.mobil.datos.modelos.ColumnaCreate
import com.notazas.mobil.datos.modelos.ColumnaOut
import com.notazas.mobil.datos.modelos.FilaAlumnoGradebook
import com.notazas.mobil.datos.modelos.Trimestre
import com.notazas.mobil.datos.offline.TRIMESTRES_OFFLINE
import com.notazas.mobil.datos.offline.comoColumnaOut
import com.notazas.mobil.datos.rede.ApiClient
import com.notazas.mobil.datos.util.conImaxeReducida
import com.notazas.mobil.datos.util.ordenadosPorNome
import com.notazas.mobil.datos.util.reducirImaxe
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException

internal data class RevisionFoto(val ficheiro: File, val datos: DatosFoto, val jpeg: ByteArray)

enum class PasoTraballos { TRABALLO, FOTOS, SUBINDO, RESULTADO }

/** Unha foto xa procesada. Sen `alumnoId` = pendente de
 * asignar a man (o QR non se leu). */
data class ResultadoFoto(
    val clave: String,
    val qrAtopado: Boolean,
    val alumnoId: Int?,
    val nomeAlumno: String?,
    val ficheiroId: Int?,
    val pendenteId: String?,
    val uriLocal: Uri? = null,
    val dataSubida: String? = null,
    val copiaPendente: File? = null
)

data class SubirTraballosUiState(
    val cargando: Boolean = true,
    val senServidor: Boolean = false,
    val desdeBox: Boolean = false,
    val erro: String? = null,
    val asignacions: List<Asignacion> = emptyList(),
    val asignacionSeleccionada: Asignacion? = null,
    val trimestres: List<Trimestre> = emptyList(),
    val trimestreSeleccionado: Trimestre? = null,
    val cargandoColumnas: Boolean = false,
    val columnas: List<ColumnaOut> = emptyList(),
    val columnaSeleccionadaId: Int? = null,
    val alumnos: List<FilaAlumnoGradebook> = emptyList(),
    val paso: PasoTraballos = PasoTraballos.TRABALLO,
    val fotos: List<Uri> = emptyList(),
    val subidas: Int = 0,
    val totalSubida: Int = 0,
    val erroSubida: String? = null,
    val resultados: List<ResultadoFoto> = emptyList(),
    val mostrarNovo: Boolean = false,
    val gardandoNovo: Boolean = false,
    val erroNovo: String? = null,
    val fotoAAsignar: ResultadoFoto? = null,
    val asignando: Boolean = false,
    val erroAsignar: String? = null
) {
    val columnaSeleccionada: ColumnaOut?
        get() = columnas.firstOrNull { it.id == columnaSeleccionadaId }
}

class SubirTraballosViewModel(app: Application) : AndroidViewModel(app) {
    private var catalogo: List<MateriaFotos> = emptyList()
    private var galeriaLocal: GaleriaLocal? = null
    private var conta = ""
    private var carga: Job? = null
    internal var camara by mutableStateOf<DestinoFoto?>(null)
        private set
    var gardandoFoto by mutableStateOf(false)
        private set
    var avisoFoto by mutableStateOf<String?>(null)
        private set
    var pendentes by mutableStateOf(0)
        private set
    internal var revision by mutableStateOf<RevisionFoto?>(null)
        private set
    var paraRevisar by mutableStateOf(0)
        private set
    var resolvendo by mutableStateOf(false)
        private set
    var preparando by mutableStateOf(false)
        private set


    var estado by mutableStateOf(SubirTraballosUiState())
        private set

    init {
        cargarInicial()
    }

    // ---------- Paso 1: materia, trimestre e traballo ----------

    private fun cargarInicial() {
        viewModelScope.launch {
            try {
                conta = SesionLocal.cargar()?.contaFotos.orEmpty()
                // Como na web, só se pode subir fotos ás materias propias.
                val propias = ApiClient.servizo.listarAsignacions().filter { it.esMina }
                val trimestres = ApiClient.servizo.listarTrimestres()
                    .filter { it.orde <= 3 }
                    .sortedBy { it.orde }
                estado = estado.copy(
                    cargando = false,
                    asignacions = propias,
                    asignacionSeleccionada = propias.firstOrNull(),
                    trimestres = trimestres,
                    trimestreSeleccionado = trimestres.firstOrNull { it.activo } ?: trimestres.firstOrNull()
                )
                recargarColumnas()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SubirTraballos", "Erro na carga inicial", e)
                cargarOffline()
            }
        }
    }

    private suspend fun cargarOffline() {
        estado = estado.copy(cargando = true, cargandoColumnas = false)
        val resultado = catalogoSenServidor(getApplication(), conta)
        val pendentesLocais = withContext(Dispatchers.IO) {
            val almacen = AlmacenFotos(getApplication(), conta)
            almacen.traballos().mapNotNull { runCatching { almacen.lerTraballo(it) }.getOrNull() }
        }
        catalogo = resultado.materias.map { it.conPendentes(pendentesLocais) }
        val materias = catalogo.map { it.asignacion }
        val previa = estado.asignacionSeleccionada
        val seleccion = materias.singleOrNull { previa != null && it.grupo == previa.grupo && it.materia == previa.materia }
            ?: materias.firstOrNull()
        val orde = estado.trimestreSeleccionado?.orde ?: SeleccionActual.trimestreOrde(getApplication())
        val trimestre = TRIMESTRES_OFFLINE.find { it.orde == orde } ?: TRIMESTRES_OFFLINE.first()
        estado = estado.copy(
            cargando = false, senServidor = true, desdeBox = resultado.desdeBox,
            asignacions = materias, asignacionSeleccionada = seleccion,
            trimestres = TRIMESTRES_OFFLINE, trimestreSeleccionado = trimestre,
            columnas = emptyList(), alumnos = emptyList(), columnaSeleccionadaId = null, erro = null
        )
        if (seleccion == null) {
            val aviso = if (resultado.desdeBox) "Non hai materias propias dispoñibles en BoxAbalar."
                else "Sen copia local. Conéctate ao servidor ou accede a BoxAbalar co QR de acceso de Notazas."
            estado = estado.copy(erro = aviso)
            return
        }
        columnasOffline(seleccion, trimestre)
    }

    private fun columnasOffline(materia: Asignacion, trimestre: Trimestre) {
        val traballos = catalogo.single { it.asignacion.id == materia.id }.traballos[trimestre.nome].orEmpty()
        val columnas = traballos.mapIndexed { i, t -> t.comoColumnaOut(materia.id).copy(id = -1 - i) }
        estado = estado.copy(cargandoColumnas = false, columnas = columnas, alumnos = emptyList(),
            columnaSeleccionadaId = columnas.singleOrNull()?.id, erro = null)
    }

    fun actualizar() {
        if (estado.cargando || preparando || estado.gardandoNovo) return
        carga?.cancel()
        estado = estado.copy(cargando = true, erro = null, senServidor = false, columnaSeleccionadaId = null)
        cargarInicial()
    }

    fun seleccionarAsignacion(asignacion: Asignacion) {
        estado = estado.copy(asignacionSeleccionada = asignacion, columnaSeleccionadaId = null)
        recargarColumnas()
    }

    fun seleccionarTrimestre(trimestre: Trimestre) {
        estado = estado.copy(trimestreSeleccionado = trimestre, columnaSeleccionadaId = null)
        recargarColumnas()
    }

    fun seleccionarColumna(id: Int) {
        estado = estado.copy(columnaSeleccionadaId = id)
    }

    /** Carga as columnas de tipo traballo do trimestre (e o alumnado da
     * materia, que se usa despois para asignar a man as fotos sen QR). */
    private fun recargarColumnas(columnaASeleccionar: Int? = null) {
        val asignacion = estado.asignacionSeleccionada
        val trimestre = estado.trimestreSeleccionado
        if (asignacion == null || trimestre == null) {
            estado = estado.copy(columnas = emptyList(), alumnos = emptyList(), columnaSeleccionadaId = null)
            return
        }
        carga?.cancel()
        if (estado.senServidor) {
            columnasOffline(asignacion, trimestre)
            return
        }
        estado = estado.copy(cargandoColumnas = true, erro = null, columnas = emptyList(), columnaSeleccionadaId = null)
        carga = viewModelScope.launch {
            try {
                val resposta = ApiClient.servizo.verGradebookTrimestre(asignacion.id, trimestre.id)
                // Se mentres tanto cambiou a selección, esta resposta xa non vale.
                if (estado.asignacionSeleccionada?.id != asignacion.id ||
                    estado.trimestreSeleccionado?.id != trimestre.id
                ) return@launch

                val traballos = resposta.columnas.filter { it.tipo == "traballo" }
                // Só se selecciona automaticamente o novo traballo ou o único que hai.
                val elixida = columnaASeleccionar?.takeIf { id -> traballos.any { it.id == id } }
                    ?: traballos.singleOrNull()?.id
                estado = estado.copy(
                    cargandoColumnas = false,
                    columnas = traballos,
                    columnaSeleccionadaId = elixida,
                    alumnos = resposta.filas.ordenadosPorNome { it.nome_completo }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SubirTraballos", "Erro cargando traballos", e)
                cargarOffline()
            }
        }
    }

    // ---------- Novo traballo ----------

    internal fun modelosLocais(): List<Rubrica> = (catalogo.flatMap { it.traballos.values.flatten() }
        .mapNotNull { it.rubrica } + estado.columnas.mapNotNull { it.rubrica }).distinct()

    fun abrirNovo() {
        estado = estado.copy(mostrarNovo = true, erroNovo = null)
    }

    fun pecharNovo() {
        if (!estado.gardandoNovo) estado = estado.copy(mostrarNovo = false, erroNovo = null)
    }

    /** `data` en formato AAAA-MM-DD ou null (opcional, como na web). */
    fun crearTraballo(nome: String, data: String?, rubrica: Rubrica?) {
        val asignacion = estado.asignacionSeleccionada ?: return
        val trimestre = estado.trimestreSeleccionado ?: return
        if (nome.isBlank()) {
            estado = estado.copy(erroNovo = "Escribe un nome para o traballo.")
            return
        }
        if (estado.gardandoNovo) return
        estado = estado.copy(gardandoNovo = true, erroNovo = null)
        viewModelScope.launch {
            try {
                if (estado.senServidor) {
                    val m = catalogo.single { it.asignacion.id == asignacion.id }
                    val novo = TraballoPendente.novo(m, trimestre.nome, nome, data, rubrica)
                    val app = getApplication<Application>()
                    withContext(NonCancellable + Dispatchers.IO) {
                        check(SesionLocal.cargar()?.contaFotos == conta)
                        AlmacenFotos(app, conta).gardarTraballo(novo)
                        runCatching { EnvioFotos.programar(app) }
                    }
                    catalogo = catalogo.map { if (it == m) it.conPendentes(listOf(novo)) else it }
                    columnasOffline(asignacion, trimestre)
                    estado = estado.copy(mostrarNovo = false, gardandoNovo = false, erroNovo = null,
                        columnaSeleccionadaId = estado.columnas.single { it.uid == novo.uid }.id)
                    return@launch
                }
                val nova = ApiClient.servizo.crearColumna(
                    asignacion.id,
                    ColumnaCreate(trimestre_id = trimestre.id, tipo = "traballo", nome = nome.trim(), data = data, rubrica = rubrica)
                )
                estado = estado.copy(mostrarNovo = false, gardandoNovo = false)
                recargarColumnas(columnaASeleccionar = nova.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SubirTraballos", "Erro creando traballo", e)
                val mensaxe = if (e is HttpException && e.code() == 403) {
                    "Non tes permiso para crear traballos nesta materia."
                } else {
                    if (estado.senServidor) "Non se puido gardar no móbil. Revisa a sesión e o espazo dispoñible."
                    else "Non se puido confirmar a creación. Actualiza a lista antes de volver tentalo."
                }
                estado = estado.copy(gardandoNovo = false, erroNovo = mensaxe)
            }
        }
    }

    // A selección queda fixada durante todo o varrido.
    internal var ultima by mutableStateOf<RevisionFoto?>(null)
        private set
    internal var feitos by mutableStateOf(emptySet<String>())
        private set
    internal var local by mutableStateOf(true)
        private set

    // Finalizar o reconto inicial antes de activar o lector. Non hai respostas
    // de cobertura tardías que poidan modificar o contador durante o varrido.
    private suspend fun prepararReconto(destino: DestinoFoto) {
        val remotas = destino.columnaId?.takeIf { !estado.senServidor && it > 0 }?.let {
            kotlinx.coroutines.withTimeoutOrNull(4500) {
                try { ApiClient.servizo.cobertura(it).toSet() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
        }
        val gardadas = withContext(Dispatchers.IO) {
            AlmacenFotos(getApplication(), destino.conta).cobertura(destino, remotas)
        }
        check(SesionLocal.cargar()?.contaFotos == destino.conta)
        feitos = gardadas
        local = remotas == null
    }

    fun abrirCamara() {
        val materia = estado.asignacionSeleccionada ?: return
        val trimestre = estado.trimestreSeleccionado ?: return
        val traballo = estado.columnaSeleccionada ?: return
        if (preparando) return
        preparando = true
        avisoFoto = null
        viewModelScope.launch {
            try {
                val sesion = checkNotNull(SesionLocal.cargar())
                check(sesion.contaFotos == conta && sesion.servidor == ApiClient.servidorActual())
                val almacen = AlmacenFotos(getApplication(), conta)
                val datos = if (estado.senServidor) {
                    catalogo.single { it.asignacion.id == materia.id }
                } else {
                    val dispoñibles = try {
                        actualizarCatalogo(ApiClient.paraFotos(sesion), almacen, materia.id, trimestre.nome, estado.columnas)
                    } catch (_: java.io.IOException) {
                        catalogoSenServidor(getApplication(), conta).materias
                    }
                    dispoñibles.single {
                        it.asignacion.grupo == materia.grupo && it.asignacion.materia == materia.materia &&
                            (it.asignacion.id < 0 || it.asignacion.id == materia.id)
                    }
                }
                check(datos.alumnos.isNotEmpty())
                check(estado.columnaSeleccionada == traballo && estado.asignacionSeleccionada == materia &&
                    estado.trimestreSeleccionado == trimestre && sesion.mesma(SesionLocal.cargar()))
                feitos = emptySet()
                local = true
                ultima = null
                avisoFoto = null
                val destino = if (estado.senServidor) {
                    datos.destinoLocal(conta, trimestre.nome, traballo.id)
                } else {
                    val uid = traballo.uid ?: datos.traballos[trimestre.nome]?.singleOrNull { it.nome == traballo.nome }?.uid
                    DestinoFoto(conta, datos, trimestre.nome, traballo.nome, traballo.id, uid)
                }
                val iniciais = estado.alumnos.mapNotNull { fila ->
                    val qr = fila.qr_uid ?: return@mapNotNull null
                    fila.estrelas[traballo.id.toString()]?.let { qr to it }
                }.toMap()
                valoracions = iniciais + withContext(Dispatchers.IO) {
                    almacen.avaliacions().mapNotNull { f ->
                        val nota = runCatching { almacen.lerNota(f) }.getOrNull()
                        if (nota != null && nota.datos.doTraballo(destino) &&
                            nota.rubrica == traballo.rubrica && nota.rubrica.nota(nota.estrelas) != null
                        ) nota.datos.qr to nota.estrelas else null
                    }.toMap()
                }
                adicionais = emptySet()
                prepararReconto(destino)
                check(estado.columnaSeleccionada == traballo && sesion.mesma(SesionLocal.cargar()))
                camara = destino
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                estado = estado.copy(erro = "Non se puideron obter os QR deste grupo. Actualiza con conexión a BoxAbalar ou ao servidor.")
            } finally {
                preparando = false
            }
        }
    }

    fun pecharCamara() {
        if (!gardandoFoto) { camara = null; ultima = null }
    }

    fun erroCamara() {
        avisoFoto = "Fallou a captura. Téntao de novo."
    }

    fun gardarFoto(imaxe: ImageProxy, uid: String, repetir: Boolean) {
        val destino = camara
        if (destino == null || gardandoFoto || (repetir && ultima?.datos?.qr != uid)) {
            imaxe.close()
            return
        }
        gardandoFoto = true
        avisoFoto = null
        viewModelScope.launch {
            try {
                val anterior = ultima?.ficheiro?.takeIf { repetir }
                val foto = withContext(NonCancellable + Dispatchers.IO) {
                    val jpeg = prepararFoto(imaxe, destino, uid)
                        ?: return@withContext null
                    val app = getApplication<Application>()
                    check(SesionLocal.cargar()?.contaFotos == destino.conta)
                    val datos = destino.metadatos(uid)
                    val f = EnvioFotos.gardarCaptura(AlmacenFotos(app, destino.conta), datos, jpeg, anterior)
                    runCatching { EnvioFotos.programar(app) }
                    RevisionFoto(f, datos, jpeg)
                }
                if (foto == null) avisoFoto = "QR distinto ou ilexible. Repite a foto."
                else {
                    feitos = feitos.conFotoGardada(destino, foto.datos)
                    adicionais = emptySet()
                    ultima = foto
                    avisoFoto = when {
                        anterior == null -> "Gardada · ${foto.datos.alumno}"
                        anterior == foto.ficheiro -> "Foto substituída"
                        else -> "Gardadas as dúas. Revisa a anterior no caderno."
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                avisoFoto = "Non se gardou. Comproba o espazo e repite a foto."
            } finally {
                gardandoFoto = false
            }
        }
    }

    internal var adicionais by mutableStateOf(emptySet<String>())
        private set
    internal var valoracions by mutableStateOf<Map<String, List<Int>>>(emptyMap())
        private set

    // A revisión queda ancorada á foto gardada, nunca ao QR do seguinte fotograma.
    internal fun aplicarFoto(foto: RevisionFoto, alumnado: Set<String>, estrelas: List<Int>?, feito: () -> Unit) {
        val destino = camara ?: return
        if (gardandoFoto || foto !== ultima || !foto.datos.doTraballo(destino)) return
        val modelo = estado.columnaSeleccionada?.rubrica
        if (estrelas != null && modelo?.nota(estrelas) == null) return
        val novos = alumnado - adicionais - foto.datos.qr
        if (novos.any { it !in destino.alumnos }) return
        gardandoFoto = true
        avisoFoto = null
        viewModelScope.launch {
            val app = getApplication<Application>()
            val almacen = AlmacenFotos(app, destino.conta)
            try {
                for (qr in novos) {
                    val datos = destino.metadatos(qr)
                    withContext(NonCancellable + Dispatchers.IO) {
                        check(SesionLocal.cargar()?.contaFotos == destino.conta)
                        EnvioFotos.gardarCaptura(almacen, datos, foto.jpeg, null)
                    }
                    adicionais = adicionais + qr
                    feitos = feitos.conFotoGardada(destino, datos)
                }
                if (estrelas != null && modelo != null) {
                    val nota = AvaliacionFoto(foto.datos, modelo, estrelas,
                        com.notazas.mobil.datos.offline.horaIsoUtcEstiloPython())
                    withContext(NonCancellable + Dispatchers.IO) {
                        check(SesionLocal.cargar()?.contaFotos == destino.conta)
                        almacen.gardarNota(nota)
                    }
                    valoracions = valoracions + (foto.datos.qr to estrelas)
                    // Conservar as estrelas ao pechar e volver abrir a cámara tras o envío.
                    val clave = destino.columnaId?.toString()
                    if (clave != null && !estado.senServidor) {
                        estado = estado.copy(alumnos = estado.alumnos.map { fila ->
                            if (fila.qr_uid == foto.datos.qr) fila.copy(estrelas = fila.estrelas + (clave to estrelas))
                            else fila
                        })
                    }
                }
                avisoFoto = if (estrelas != null) "Rúbrica gardada · ${foto.datos.alumno}" else "Foto compartida"
                feito()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { avisoFoto = "Non se completou o gardado. Revisa as seleccións e reintenta." }
            finally {
                gardandoFoto = false
                runCatching { EnvioFotos.programar(app) }
            }
        }
    }

    internal var conflito by mutableStateOf<AvaliacionFoto?>(null)
        private set
    var haiConflitos by mutableStateOf(false)
        private set

    fun revisarNota() {
        if (resolvendo) return
        val almacen = AlmacenFotos(getApplication(), conta)
        viewModelScope.launch {
            try {
                conflito = withContext(Dispatchers.IO) {
                    almacen.avaliacions().firstOrNull(almacen::precisaRevision)?.let(almacen::lerNota)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { estado = estado.copy(erro = "Non se puido ler a valoración.") }
        }
    }

    fun resolverNota(usarLocal: Boolean?) {
        val nota = conflito ?: return
        if (resolvendo) return
        conflito = null
        if (usarLocal == null) return
        resolvendo = true
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                withContext(Dispatchers.IO) {
                    check(SesionLocal.cargar()?.contaFotos == conta)
                    AlmacenFotos(app, conta).resolverConflito(nota, usarLocal)
                    if (usarLocal) EnvioFotos.programar(app)
                }
                if (!usarLocal && !estado.senServidor) recargarColumnas(estado.columnaSeleccionadaId)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { estado = estado.copy(erro = "Volve revisar a valoración pendente.") }
            finally { resolvendo = false }
        }
    }

    fun revisarFoto() {
        if (resolvendo) return
        val almacen = AlmacenFotos(getApplication(), conta)
        viewModelScope.launch {
            try {
                revision = withContext(Dispatchers.IO) {
                    val foto = almacen.pendentes().firstOrNull(almacen::precisaRevision) ?: return@withContext null
                    val (datos, jpeg) = almacen.ler(foto)
                    RevisionFoto(foto, datos, jpeg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                estado = estado.copy(erro = "Non se puido ler a foto pendente.")
            }
        }
    }

    fun resolverRevision(xaRecibida: Boolean?) {
        val foto = revision ?: return
        if (resolvendo) return
        revision = null
        if (xaRecibida == null) return
        resolvendo = true
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                withContext(Dispatchers.IO) {
                    check(SesionLocal.cargar()?.contaFotos == conta)
                    AlmacenFotos(app, conta).resolver(foto.ficheiro, xaRecibida)
                    if (!xaRecibida) EnvioFotos.programar(app)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                estado = estado.copy(erro = "Non se puido completar a revisión.")
            } finally {
                resolvendo = false
            }
        }
    }

    suspend fun observarPendentes() {
        while (true) {
            if (conta.isNotEmpty()) {
                val almacen = AlmacenFotos(getApplication(), conta)
                val (total, revisar, conflitos) = withContext(Dispatchers.IO) {
                    val ficheiros = almacen.pendentes()
                    val notas = almacen.avaliacions()
                    Triple(ficheiros.size + notas.size + almacen.traballos().size, ficheiros.count(almacen::precisaRevision),
                        notas.any(almacen::precisaRevision))
                }
                pendentes = total
                paraRevisar = revisar
                haiConflitos = conflitos
            }
            delay(1000)
        }
    }

    // ---------- Paso 2: fotos ----------

    fun irAFotos(): Boolean {
        if (preparando || estado.paso != PasoTraballos.TRABALLO) return false
        val traballo = estado.columnaSeleccionada ?: return false
        if (estado.senServidor) {
            val materia = catalogo.singleOrNull { it.asignacion.id == estado.asignacionSeleccionada?.id }
            val trimestre = estado.trimestreSeleccionado ?: return false
            if (materia == null || materia.alumnos.isEmpty()) {
                estado = estado.copy(erro = "Falta o alumnado deste grupo. Actualiza con BoxAbalar ou co servidor.")
                return false
            }
            val local = GaleriaLocal(materia.destinoLocal(conta, trimestre.nome, traballo.id))
            galeriaLocal = local
            estado = estado.copy(alumnos = local.alumnos.ordenadosPorNome { it.nome_completo })
        }
        estado = estado.copy(paso = PasoTraballos.FOTOS, erroSubida = null)
        return true
    }

    fun volverATraballo() {
        if (estado.resultados.isNotEmpty()) {
            estado = estado.copy(paso = PasoTraballos.RESULTADO)
            return
        }
        galeriaLocal = null
        estado = estado.copy(paso = PasoTraballos.TRABALLO, erroSubida = null)
    }

    fun engadirFotos(uris: List<Uri>) {
        if (estado.paso != PasoTraballos.FOTOS) return
        val procesadas = estado.resultados.mapNotNull { it.uriLocal }.toSet()
        estado = estado.copy(fotos = (estado.fotos + uris).distinct() - procesadas, erroSubida = null)
    }

    fun quitarFoto(uri: Uri) {
        estado = estado.copy(fotos = estado.fotos - uri)
    }

    // ---------- Paso 3: subida en tandas ----------

    /** Reduce e sube as fotos en tandas pequenas: dá progreso real e, se
     * unha tanda falla, as xa subidas non se repiten (quítanse da lista). */
    fun subir(contexto: Context) {
        val columnaId = estado.columnaSeleccionadaId ?: return
        val lote = estado.fotos
        if (lote.isEmpty() || estado.paso != PasoTraballos.FOTOS) return
        val app = contexto.applicationContext

        estado = estado.copy(paso = PasoTraballos.SUBINDO, subidas = 0, totalSubida = lote.size, erroSubida = null)

        if (estado.senServidor) {
            val local = checkNotNull(galeriaLocal)
            viewModelScope.launch { procesarGaleria(local, lote) }
            return
        }

        viewModelScope.launch {
            var feitas = 0
            try {
                for (tanda in lote.chunked(TAMANO_TANDA)) {
                    val temporais = mutableListOf<File>()
                    try {
                        val partes = tanda.mapIndexed { i, uri ->
                            val ficheiro = reducirImaxe(app, uri)
                            temporais += ficheiro
                            MultipartBody.Part.createFormData(
                                "ficheiros",
                                "mobil-${withContext(Dispatchers.IO) { UUID.nameUUIDFromBytes(ficheiro.readBytes()) }}.jpg",
                                ficheiro.asRequestBody("image/jpeg".toMediaType())
                            )
                        }
                        val resposta = ApiClient.servizo.cargarTraballos(
                            partes,
                            columnaId.toString().toRequestBody("text/plain".toMediaType())
                        )
                        val novos = resposta.resultados.map {
                            ResultadoFoto(
                                clave = UUID.randomUUID().toString(),
                                qrAtopado = it.qr_atopado,
                                alumnoId = it.alumno_id,
                                nomeAlumno = it.nome_alumno,
                                ficheiroId = it.ficheiro_id,
                                pendenteId = it.pendente_id,
                                dataSubida = it.data_subida
                            )
                        }
                        feitas += tanda.size
                        estado = estado.copy(
                            subidas = feitas,
                            fotos = estado.fotos - tanda.toSet(),
                            resultados = estado.resultados + novos
                        )
                    } finally {
                        temporais.forEach { it.delete() }
                    }
                }
                estado = estado.copy(paso = PasoTraballos.RESULTADO)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SubirTraballos", "Erro subindo fotos", e)
                val mensaxe = if (feitas > 0) {
                    "Subíronse $feitas fotos; quedan ${estado.fotos.size}. Proba de novo para enviar as que faltan."
                } else {
                    "Non se puido subir. Comproba a conexión e proba de novo."
                }
                estado = estado.copy(paso = PasoTraballos.FOTOS, erroSubida = mensaxe)
            }
        }
    }

    // Unha soa imaxe en memoria. Só se gardan as fotos cun alumno confirmado.
    private suspend fun procesarGaleria(local: GaleriaLocal, lote: List<Uri>) {
        val app = getApplication<Application>()
        var gardadas = false
        val lector = try { BarcodeScanning.getClient(opcionsQr) } catch (_: Exception) { null }
        try {
            for ((indice, uri) in lote.withIndex()) {
                val resultado = try {
                    conImaxeReducida(app, uri) { foto ->
                        val alumno = try {
                            lector?.let {
                                val codigos = Tasks.await(it.process(InputImage.fromBitmap(foto, 0)))
                                local.detectar(codigos.map { codigo -> codigo.rawValue })
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null // Se falla o lector, aínda se pode asignar a man.
                        }
                        val copia = alumno?.let {
                            gardarGaleria(local, it, foto.comoJpeg()).also { gardadas = true }
                        }
                        ResultadoFoto(
                            clave = UUID.randomUUID().toString(), qrAtopado = alumno != null,
                            alumnoId = alumno?.alumno_id, nomeAlumno = alumno?.nome_completo,
                            ficheiroId = null, pendenteId = null, uriLocal = uri, copiaPendente = copia
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                estado = estado.copy(
                    subidas = indice + 1,
                    fotos = if (resultado == null) estado.fotos else estado.fotos - uri,
                    resultados = if (resultado == null) estado.resultados else estado.resultados + resultado
                )
            }
        } finally {
            // Un único intento de conexión por lote, mesmo se se interrompe.
            if (gardadas) runCatching { EnvioFotos.programar(app) }
            lector?.close()
        }
        val erros = estado.fotos.size
        estado = estado.copy(
            paso = if (erros == 0) PasoTraballos.RESULTADO else PasoTraballos.FOTOS,
            erroSubida = if (erros == 0) null else
                "Fotos que non se puideron procesar: $erros. Téntao de novo ou volve atrás. Os orixinais seguen na galería."
        )
    }

    private suspend fun gardarGaleria(local: GaleriaLocal, alumno: FilaAlumnoGradebook, jpeg: ByteArray): File {
        val app = getApplication<Application>()
        val contaFoto = local.destino.conta
        check(SesionLocal.cargar()?.contaFotos == contaFoto)
        return AlmacenFotos(app, contaFoto).gardar(local.datos(alumno), jpeg)
    }

    // ---------- Paso 4: resultado e asignación a man ----------

    fun abrirAsignar(resultado: ResultadoFoto) {
        estado = estado.copy(fotoAAsignar = resultado, erroAsignar = null)
    }

    fun pecharAsignar() {
        if (estado.asignando) return
        estado = estado.copy(fotoAAsignar = null, erroAsignar = null)
    }

    fun asignar(alumno: FilaAlumnoGradebook) {
        val resultado = estado.fotoAAsignar ?: return
        val columnaId = estado.columnaSeleccionadaId ?: return
        if (estado.asignando || resultado.alumnoId != null) return
        estado = estado.copy(asignando = true, erroAsignar = null)
        viewModelScope.launch {
            try {
                val asignada = if (estado.senServidor) {
                    val local = checkNotNull(galeriaLocal)
                    val app = getApplication<Application>()
                    val copia = conImaxeReducida(app, checkNotNull(resultado.uriLocal)) { foto ->
                        gardarGaleria(local, alumno, foto.comoJpeg()).also { runCatching { EnvioFotos.programar(app) } }
                    }
                    resultado.copy(alumnoId = alumno.alumno_id, nomeAlumno = alumno.nome_completo, copiaPendente = copia)
                } else {
                    val resposta = ApiClient.servizo.asignarManual(
                        AsignacionManualIn(pendente_id = checkNotNull(resultado.pendenteId),
                            alumno_id = alumno.alumno_id, columna_id = columnaId)
                    )
                    resultado.copy(alumnoId = resposta.alumno_id, nomeAlumno = resposta.nome_alumno,
                        ficheiroId = resposta.ficheiro_id, pendenteId = null, dataSubida = resposta.data_subida)
                }
                estado = estado.copy(
                    asignando = false,
                    fotoAAsignar = null,
                    resultados = estado.resultados.map { if (it.clave == resultado.clave) asignada else it }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SubirTraballos", "Erro asignando foto", e)
                estado = estado.copy(asignando = false, erroAsignar = "Non se puido asignar. Proba de novo.")
            }
        }
    }

    suspend fun eliminarFoto(foto: ResultadoFoto) {
        check(foto in estado.resultados && SesionLocal.cargar()?.contaFotos == conta)
        if (estado.senServidor) {
            foto.copiaPendente?.let { EnvioFotos.retirarPendente(getApplication(), conta, it) }
        } else {
            ApiClient.servizo.eliminarFotoTraballo(checkNotNull(foto.ficheiroId), checkNotNull(foto.alumnoId),
                checkNotNull(estado.columnaSeleccionadaId), checkNotNull(foto.dataSubida))
        }
        estado = estado.copy(resultados = estado.resultados - foto)
    }

    /** Remata o fluxo: limpa fotos e resultados, mantendo materia e trimestre. */
    fun reiniciar() {
        galeriaLocal = null
        estado = estado.copy(
            paso = PasoTraballos.TRABALLO,
            fotos = emptyList(),
            resultados = emptyList(),
            subidas = 0,
            totalSubida = 0,
            erroSubida = null,
            fotoAAsignar = null
        )
    }

    private companion object {
        const val TAMANO_TANDA = 3
    }
}
