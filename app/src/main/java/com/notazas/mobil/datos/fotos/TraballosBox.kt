package com.notazas.mobil.datos.fotos

import android.content.Context
import com.notazas.mobil.datos.local.CredenciaisRemotas
import com.notazas.mobil.datos.local.SesionGardada
import com.notazas.mobil.datos.local.SesionLocal
import com.notazas.mobil.datos.offline.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import java.io.File

private val formatoBox = Json { ignoreUnknownKeys = true }

internal fun SnapshotAsignacion.conTraballosNovos(novos: List<TraballoPendente>): SnapshotAsignacion {
    val lista = trimestres.toMutableMap()
    for (t in novos) {
        check(t.ano == ano_academico && t.grupo == curso_nome + grupo_letra && t.materia == materia)
        check(t.columna.tipo == "traballo" && t.uid.isNotBlank())
        if (borrados.any { it.uid == t.uid }) continue
        val actual = lista[t.trimestre] ?: SnapshotTrimestre()
        if (actual.columnas.any { it.uid == t.uid && it.tipo == "traballo" }) continue
        check(lista.values.none { tri -> tri.columnas.any { it.uid == t.uid } })
        lista[t.trimestre] = actual.copy(columnas = actual.columnas + t.columna)
    }
    return if (lista == trimestres) this else copy(trimestres = lista, modificado_en = horaIsoUtcEstiloPython())
}

/** Sen copia do caderno, verificar primeiro a asignación no centro. Permite crear
 * o primeiro ficheiro persoal da materia cando aínda non existe en BoxAbalar. */
internal fun CentroFotos.baseTraballo(a: AsignacionBox): SnapshotAsignacion {
    val grupo = cursos.single { it.nome == a.curso_nome && it.ano_academico == a.ano_academico }
        .grupos.single { it.letra == a.grupo_letra }
    return SnapshotAsignacion(versao = 2, materia = a.materia, curso_nome = a.curso_nome,
        grupo_letra = a.grupo_letra, ano_academico = a.ano_academico, profesor_email = a.profesor_email,
        alumnado = grupo.alumnado.filter { it.activo }.map {
            SnapshotAlumnoBase(it.nome, it.apelidos, it.data_nacemento, it.qr_uid)
        }, modificado_en = horaIsoUtcEstiloPython())
}

/** Unha escritura por materia. O recibo de Box non substitúe a confirmación do
 * servidor que necesita a cámara para enviar as fotos e as avaliacións. */
internal suspend fun enviarTraballosBox(c: Context, sesion: SesionGardada, almacen: AlmacenFotos, ficheiros: List<File>) {
    val novos = ficheiros.mapNotNull { f -> runCatching { almacen.lerTraballo(f) }.getOrNull() }
        .filterNot { it.enBox }
    if (novos.isEmpty()) return
    val conta = sesion.contaFotos
    val acceso = CredenciaisRemotas.cargar() ?: CredenciaisRemotas.recuperarAccesoAntigo(sesion)
    val persoal = acceso?.nextcloudPersoal
    if (acceso == null || acceso.contaFotos != conta || persoal == null) {
        EstadoEnvios.rexistrar(c, conta, "Traballos", "Para enviar a BoxAbalar sen servidor, configura a conta persoal e escanea o QR de acceso.")
        return
    }
    val cliente = WebDavClient(persoal.urlServidor, persoal.usuario, persoal.token)
    var centro: CentroFotos? = null
    var fallos = 0
    for (lote in novos.groupBy { Triple(it.ano, it.grupo, it.materia) }.values) {
        try {
            if (!sesion.mesma(SesionLocal.cargar())) return
            val t = lote.first()
            val locais = CacheOffline.listarAsignacionsCacheadas(c).filter {
                val s = it.snapshot
                it.contaLocal == conta && s.materia == t.materia && s.ano_academico == t.ano &&
                    s.curso_nome + s.grupo_letra == t.grupo
            }
            val entrada = if (locais.isNotEmpty()) locais.single() else {
                val base = centro ?: run {
                    val dav = WebDavClient(acceso.urlServidorCentro, acceso.usuarioCentro, acceso.tokenCentro)
                    val datos = checkNotNull(dav.ler("/Notazas/centro.json"))
                    formatoBox.decodeFromString<CentroFotos>(FernetCifrado.descifrar(datos, acceso.notazasFieldKey))
                        .also { centro = it }
                }
                val a = checkNotNull(base.propias(sesion, acceso)).single {
                    it.grupo == t.grupo && it.ano_academico == t.ano && it.materia == t.materia
                }
                CacheAsignacionEntrada(0, a.ruta(persoal.usuario), base.baseTraballo(a), conta)
            }
            val s = entrada.snapshot
            val ruta = AsignacionBox(s.materia, s.curso_nome, s.grupo_letra, s.ano_academico).ruta(persoal.usuario)
            check(entrada.ruta_webdav == ruta && sesion.mesma(SesionLocal.cargar()))
            val resultado = fusionarEnBoxAbalar(cliente, entrada, acceso.notazasFieldKey, lote, soBaseCentro = locais.isEmpty())
            if (!sesion.mesma(SesionLocal.cargar())) return
            if (locais.isEmpty()) {
                CacheOffline.engadirDeBox(c, conta, ruta, resultado)
            } else if (!CacheOffline.confirmar(c, entrada, resultado)) {
                // A edición local feita mentres se subía o traballo debe seguir pendente.
                CacheOffline.actualizar(c, entrada) { actual ->
                    actual.copy(snapshot = actual.snapshot.conTraballosNovos(lote))
                }
            }
            for (novo in lote) {
                if (resultado.trimestres[novo.trimestre]?.columnas?.any { it.uid == novo.uid } == true)
                    almacen.gardarTraballo(novo.copy(enBox = true))
                else fallos++
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { fallos++ }
    }
    EstadoEnvios.rexistrar(c, conta, "Traballos", if (fallos == 0) null else
        "Hai traballos gardados no móbil sen confirmar en BoxAbalar. Reintentarase o envío.")
}
