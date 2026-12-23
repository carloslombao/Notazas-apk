package com.notazas.mobil.datos.fotos

import android.content.Context
import android.system.Os
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import com.notazas.mobil.datos.local.SesionGardada
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.util.UUID

internal val SesionGardada.contaFotos: String
    get() = UUID.nameUUIDFromBytes("${servidor.trimEnd('/')}|${usuario.id}".toByteArray()).toString()

/** Só en IO. A cola é independente da sesión, da caché e das copias de seguridade. */
internal class AlmacenFotos(private val contexto: Context, conta: String) {
    private val raiz = File(contexto.noBackupFilesDir, "fotos/$conta")
    private val catalogo = File(raiz, "catalogo")
    private val chave by lazy {
        MasterKey.Builder(contexto).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
    }

    private fun cifrado(ficheiro: File) = EncryptedFile.Builder(
        contexto, ficheiro, chave, EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB
    ).build()

    // EncryptedFile autentica o nome. Escribir co mesmo nome noutro
    // directorio permite substituír atomicamente incluso ao actualizar pendenteId.
    private fun escribir(destino: File, gravar: (OutputStream) -> Unit) {
        val temporal = File(raiz, ".${UUID.randomUUID()}")
        check(temporal.mkdirs())
        try {
            val novo = File(temporal, destino.name)
            cifrado(novo).openFileOutput().use(gravar)
            Os.rename(novo.path, destino.path)
        } finally {
            temporal.deleteRecursively()
        }
    }

    fun gardarTraballo(novo: TraballoPendente) {
        escribir(File(raiz, "${novo.uid}.traballo")) { it.write(Json.encodeToString(novo).toByteArray()) }
    }

    fun traballos() = raiz.listFiles { f -> f.extension == "traballo" }.orEmpty().sortedBy { it.name }

    fun lerTraballo(f: File): TraballoPendente = cifrado(f).openFileInput().bufferedReader().use {
        Json.decodeFromString<TraballoPendente>(it.readText())
    }

    fun gardarCatalogo(materias: List<MateriaFotos>) {
        escribir(catalogo) { it.write(Json.encodeToString(materias).toByteArray()) }
    }

    fun lerCatalogo(): List<MateriaFotos> {
        if (!catalogo.exists()) return emptyList()
        return cifrado(catalogo).openFileInput().bufferedReader().use {
            Json.decodeFromString<List<MateriaFotos>>(it.readText())
        }
    }

    // A nota pode chegar despois de que o servidor xa confirmase a imaxe.
    // Mantela nunha cola cifrada propia, sen volver enviar a foto.
    fun avaliacions() = raiz.listFiles { f -> f.extension == "avaliacion" }.orEmpty().toList()

    private fun destinoNota(datos: DatosFoto) = File(raiz, UUID.nameUUIDFromBytes(
        ("${resumo(datos).name}|${datos.qr}").toByteArray()).toString() + ".avaliacion")

    fun gardarNota(nota: AvaliacionFoto) = synchronized(AlmacenFotos::class.java) {
        val f = destinoNota(nota.datos)
        escribir(f) { it.write(Json.encodeToString(nota).toByteArray()) }
        marca(f).delete()
        Unit
    }

    fun marcarConflito(f: File, nota: AvaliacionFoto) = synchronized(AlmacenFotos::class.java) {
        if (f.exists() && lerNota(f) == nota) marcarParaRevisar(f)
    }

    fun resolverConflito(nota: AvaliacionFoto, usarLocal: Boolean) = synchronized(AlmacenFotos::class.java) {
        val f = destinoNota(nota.datos)
        check(precisaRevision(f) && lerNota(f) == nota)
        if (usarLocal) gardarNota(nota.copy(instante = com.notazas.mobil.datos.offline.horaIsoUtcEstiloPython()))
        else confirmarNota(f, nota)
    }

    fun lerNota(f: File): AvaliacionFoto = cifrado(f).openFileInput().bufferedReader().use {
        Json.decodeFromString<AvaliacionFoto>(it.readText())
    }

    fun confirmarNota(f: File, nota: AvaliacionFoto) = synchronized(AlmacenFotos::class.java) {
        if (f.exists() && lerNota(f) == nota) {
            check(f.delete())
            marca(f).delete()
        }
        Unit
    }

    fun pendentes(): List<File> = raiz.listFiles { f -> f.extension == "foto" }
        .orEmpty().sortedBy { it.lastModified() }

    private fun marca(ficheiro: File) = File(raiz, "${ficheiro.nameWithoutExtension}.revisar")

    fun marcarParaRevisar(ficheiro: File) {
        check(marca(ficheiro).createNewFile() || precisaRevision(ficheiro))
    }

    fun precisaRevision(ficheiro: File) = marca(ficheiro).exists()

    fun resolver(ficheiro: File, xaRecibida: Boolean) {
        check(ficheiro.parentFile == raiz && precisaRevision(ficheiro))
        if (xaRecibida) {
            anotar(lerDatos(ficheiro))
            check(ficheiro.delete())
        } else {
            val (datos, jpeg) = ler(ficheiro)
            gardar(datos.copy(ficheirosPrevios = null), jpeg, ficheiro)
        }
        check(marca(ficheiro).delete())
    }

    fun gardar(datos: DatosFoto, jpeg: ByteArray, destino: File = File(raiz, "${UUID.randomUUID()}.foto")): File {
        require(jpeg.isNotEmpty())
        escribir(destino) {
            val fluxo = DataOutputStream(it)
            fluxo.writeUTF(Json.encodeToString(datos))
            fluxo.write(jpeg)
        }
        return destino
    }

    fun lerDatos(ficheiro: File): DatosFoto =
        DataInputStream(cifrado(ficheiro).openFileInput()).use { Json.decodeFromString<DatosFoto>(it.readUTF()) }

    private fun resumo(datos: DatosFoto): File {
        val clave = listOf(datos.ano, datos.grupo, datos.nomeMateria, datos.trimestre,
            datos.columnaUid ?: datos.columnaId ?: datos.traballo).joinToString("|")
        return File(raiz, "cobertura-${UUID.nameUUIDFromBytes(clave.toByteArray())}")
    }

    private fun enviadas(datos: DatosFoto): Set<String> = runCatching {
        cifrado(resumo(datos)).openFileInput().bufferedReader().use { Json.decodeFromString<Set<String>>(it.readText()) }
    }.getOrDefault(emptySet())

    fun anotar(datos: DatosFoto, lista: Set<String>? = null) = synchronized(AlmacenFotos::class.java) {
        val novos = lista ?: (enviadas(datos) + datos.qr)
        escribir(resumo(datos)) { it.write(Json.encodeToString(novos).toByteArray()) }
    }

    fun cobertura(destino: DestinoFoto, remotas: Set<String>?): Set<String> {
        val modelo = destino.metadatos(destino.alumnos.keys.first())
        if (remotas != null) anotar(modelo, remotas)
        val locais = pendentes().mapNotNull { f ->
            runCatching {
                DataInputStream(cifrado(f).openFileInput()).use { fluxo ->
                    val foto = Json.decodeFromString<DatosFoto>(fluxo.readUTF())
                    foto.qr.takeIf { foto.doTraballo(destino) && fluxo.read() != -1 }
                }
            }.getOrNull()
        }
        return (enviadas(modelo) + locais).intersect(destino.alumnos.keys)
    }

    fun ler(ficheiro: File): Pair<DatosFoto, ByteArray> =
        DataInputStream(cifrado(ficheiro).openFileInput()).use {
            Json.decodeFromString<DatosFoto>(it.readUTF()) to it.readBytes()
        }
}
