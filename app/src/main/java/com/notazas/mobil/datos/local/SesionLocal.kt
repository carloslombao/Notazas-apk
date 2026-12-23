package com.notazas.mobil.datos.local

import android.content.Context
import com.notazas.mobil.datos.fotos.contaFotos
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.notazas.mobil.datos.modelos.UsuarioSelector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "SesionLocal"
private const val FICHEIRO_PREFS = "sesion_notazas_cifrada"
private const val FICHEIRO_PREFS_VELLO = "sesion_notazas" // sen cifrar — só para a migración

data class SesionGardada(val token: String, val usuario: UsuarioSelector, val servidor: String, val dispositivo: String? = null) {
    fun mesma(outra: SesionGardada?) = outra != null && usuario.id == outra.usuario.id &&
        servidor == outra.servidor && if (dispositivo == null) token == outra.token else dispositivo == outra.dispositivo
}

/**
 * Sesión persistida no móbil: para que non haxa que iniciar sesión
 * cada vez que se abre a app. Só se garda UN usuario (o móbil é
 * persoal dun profesor — non é o caso dos PCs compartidos do
 * colexio). O desbloqueo posterior faise con biometría (ver
 * ui/seguridade/Biometria.kt).
 *
 * Usa EncryptedSharedPreferences (clave en Android Keystore) — o
 * token JWT dá acceso completo á conta dese profesor, así que vai
 * cifrado en repouso, igual cós tokens de BoxAbalar en
 * CredenciaisRemotas.kt.
 *
 * Antes disto usábase SharedPreferences normal (en texto plano); a
 * primeira lectura despois de actualizar migra automaticamente
 * calquera sesión xa gardada dese ficheiro vello ao novo cifrado e
 * borra o vello, para non obrigar a ninguén a iniciar sesión de novo.
 */
object SesionLocal {
    @Volatile internal var contaSeleccion: String? = null
        private set
    private lateinit var appContext: Context

    fun iniciar(context: Context) {
        appContext = context.applicationContext
    }

    private object Claves {
        const val DISPOSITIVO = "dispositivo"
        const val TOKEN = "token"
        const val USUARIO_ID = "usuario_id"
        const val USUARIO_NOME = "usuario_nome"
        const val USUARIO_APELIDOS = "usuario_apelidos"
        const val USUARIO_ROL = "usuario_rol"
        const val USUARIO_AVATAR_COR = "usuario_avatar_cor"
        const val SERVIDOR = "servidor"
    }

    private fun prefs() = preferencias
    private val preferencias: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            FICHEIRO_PREFS,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    /** Copia unha sesión gardada co esquema vello (sen cifrar) ao
     * cifrado, se a hai, e borra o ficheiro vello. Idempotente: se xa
     * non queda nada no ficheiro vello, non fai nada. */
    private fun migrarDendeVelloSeFaiFalta() {
        val prefsVello = appContext.getSharedPreferences(FICHEIRO_PREFS_VELLO, Context.MODE_PRIVATE)
        val tokenVello = prefsVello.getString(Claves.TOKEN, null) ?: return

        val id = if (prefsVello.contains(Claves.USUARIO_ID)) prefsVello.getInt(Claves.USUARIO_ID, -1) else return
        val nome = prefsVello.getString(Claves.USUARIO_NOME, null) ?: return
        val apelidos = prefsVello.getString(Claves.USUARIO_APELIDOS, null) ?: return
        val rol = prefsVello.getString(Claves.USUARIO_ROL, null) ?: return
        val avatarCor = prefsVello.getString(Claves.USUARIO_AVATAR_COR, null) ?: return
        val servidor = prefsVello.getString(Claves.SERVIDOR, null) ?: return

        val ok = prefs().edit()
            .putString(Claves.TOKEN, tokenVello)
            .putInt(Claves.USUARIO_ID, id)
            .putString(Claves.USUARIO_NOME, nome)
            .putString(Claves.USUARIO_APELIDOS, apelidos)
            .putString(Claves.USUARIO_ROL, rol)
            .putString(Claves.USUARIO_AVATAR_COR, avatarCor)
            .putString(Claves.SERVIDOR, servidor)
            .commit()
        prefsVello.edit().clear().commit()
        Log.d(TAG, "migrarDendeVelloSeFaiFalta(): sesión migrada ao almacenamento cifrado, commit=$ok")
    }

    suspend fun gardar(token: String, usuario: UsuarioSelector, servidor: String, dispositivo: String? = null) = withContext(Dispatchers.IO) {
        val ok = prefs().edit()
            .putString(Claves.DISPOSITIVO, dispositivo)
            .putString(Claves.TOKEN, token)
            .putInt(Claves.USUARIO_ID, usuario.id)
            .putString(Claves.USUARIO_NOME, usuario.nome)
            .putString(Claves.USUARIO_APELIDOS, usuario.apelidos)
            .putString(Claves.USUARIO_ROL, usuario.rol)
            .putString(Claves.USUARIO_AVATAR_COR, usuario.avatar_cor)
            .putString(Claves.SERVIDOR, servidor)
            .commit() // síncrono: garante que xa está no disco ao rematar
        check(ok)
        contaSeleccion = SesionGardada(token, usuario, servidor).contaFotos
    }

    suspend fun limpar() = withContext(Dispatchers.IO) {
        contaSeleccion = null
        synchronized(this@SesionLocal) {
            prefs().edit().clear().commit()
            runCatching { ChaveMobil.borrar() }
        }
        Log.d(TAG, "limpar(): sesión borrada")
    }

    @Synchronized
    internal fun actualizarToken(anterior: SesionGardada, novo: String): Boolean {
        if (ler() != anterior) return false
        return prefs().edit().putString(Claves.TOKEN, novo).commit()
    }

    suspend fun cargar(): SesionGardada? = withContext(Dispatchers.IO) { ler() }

    @Synchronized
    internal fun ler(): SesionGardada? {
        migrarDendeVelloSeFaiFalta()

        val p = prefs()
        val token = p.getString(Claves.TOKEN, null)
        if (token == null) return null

        val id = if (p.contains(Claves.USUARIO_ID)) p.getInt(Claves.USUARIO_ID, -1) else return null
        val nome = p.getString(Claves.USUARIO_NOME, null) ?: return null
        val apelidos = p.getString(Claves.USUARIO_APELIDOS, null) ?: return null
        val rol = p.getString(Claves.USUARIO_ROL, null) ?: return null
        val avatarCor = p.getString(Claves.USUARIO_AVATAR_COR, null) ?: return null
        val servidor = p.getString(Claves.SERVIDOR, null) ?: return null

        return SesionGardada(
            dispositivo = p.getString(Claves.DISPOSITIVO, null),
            token = token,
            usuario = UsuarioSelector(id, nome, apelidos, rol, avatarCor),
            servidor = servidor
        ).also { contaSeleccion = it.contaFotos }
    }
}
