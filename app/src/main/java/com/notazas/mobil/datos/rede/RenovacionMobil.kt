package com.notazas.mobil.datos.rede

import com.notazas.mobil.datos.local.ChaveMobil
import com.notazas.mobil.datos.local.SesionGardada
import com.notazas.mobil.datos.local.SesionLocal
import com.notazas.mobil.datos.modelos.TokenResponse
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Cliente independente, sen interceptor de autenticación nin redireccións. */
internal class RenovacionMobil(
    private val cliente: OkHttpClient = OkHttpClient.Builder().followRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).callTimeout(10, TimeUnit.SECONDS).build(),
    private val ler: () -> SesionGardada? = SesionLocal::ler,
    private val gardar: (SesionGardada, String) -> Boolean = SesionLocal::actualizarToken,
    private val asinar: (String, String) -> String? = ChaveMobil::asinar
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun enviar(base: String, ruta: String, datos: Map<String, String>): String? {
        val corpo = json.encodeToString(datos).toRequestBody("application/json".toMediaType())
        val peticion = Request.Builder().url("${base}auth/mobil/$ruta").post(corpo).build()
        return cliente.newCall(peticion).execute().use {
            if (it.code == 401) return null
            if (!it.isSuccessful) throw IOException("Non se puido renovar a sesión (${it.code})")
            it.body?.string() ?: throw IOException("Falta a resposta de renovación")
        }
    }

    // Unha soa renovación para as peticións simultáneas do caderno e dos envíos.
    @Synchronized
    fun renovar(base: String, token: String, fixada: SesionGardada?): String? {
        val local = ler() ?: return null
        if (local.servidor != base || (fixada != null && !fixada.mesma(local))) return null
        if (local.token != token) return if (fixada != null || token == ultimoAnterior && local.token == ultimoNovo)
            local.token else null
        val id = local.dispositivo ?: return null
        val datos = mapOf("dispositivo" to id)
        try {
            val texto = enviar(base, "reto", datos) ?: return null
            val reto = json.decodeFromString<Map<String, String>>(texto).getValue("reto")
            val sinatura = asinar(id, reto) ?: return null
            val resposta = enviar(base, "renovar", datos + mapOf("reto" to reto, "sinatura" to sinatura)) ?: return null
            val nova = json.decodeFromString<TokenResponse>(resposta)
            if (nova.dispositivo != id || nova.usuario.id != local.usuario.id || nova.access_token.isBlank())
                throw IOException("O servidor devolveu outra identidade")
            if (!gardar(local, nova.access_token)) throw IOException("Cambiou a sesión durante a renovación")
            ultimoAnterior = token
            ultimoNovo = nova.access_token
            return nova.access_token
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Non se puido comprobar a sesión", e)
        }
    }

    private var ultimoAnterior: String? = null
    private var ultimoNovo: String? = null
}
