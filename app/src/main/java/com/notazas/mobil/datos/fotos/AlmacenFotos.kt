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

    fun gardarCatalogo(materias: List<MateriaFotos>) {
        escribir(catalogo) { it.write(Json.encodeToString(materias).toByteArray()) }
    }

    fun lerCatalogo(): List<MateriaFotos> {
        if (!catalogo.exists()) return emptyList()
        return cifrado(catalogo).openFileInput().bufferedReader().use {
            Json.decodeFromString<List<MateriaFotos>>(it.readText())
        }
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
            runCatching { lerDatos(f) }.getOrNull()?.takeIf { it.doTraballo(destino) }?.qr
        }
        return (enviadas(modelo) + locais).intersect(destino.alumnos.keys)
    }

    fun ler(ficheiro: File): Pair<DatosFoto, ByteArray> =
        DataInputStream(cifrado(ficheiro).openFileInput()).use {
            Json.decodeFromString<DatosFoto>(it.readUTF()) to it.readBytes()
        }
}
