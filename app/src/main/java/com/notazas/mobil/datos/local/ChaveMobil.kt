package com.notazas.mobil.datos.local

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Unha clave propia da instalación. Só a pública sae do Android Keystore. */
internal object ChaveMobil {
    private const val NOME = "notazas.sesion.v1"
    private fun almacen() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    suspend fun publica() = withContext(Dispatchers.IO) {
        val clave = almacen().getCertificate(NOME)?.publicKey ?: KeyPairGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").run {
                initialize(KeyGenParameterSpec.Builder(NOME, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).build())
                generateKeyPair().public
            }
        Base64.getEncoder().encodeToString(clave.encoded)
    }

    fun asinar(id: String, reto: String): String? {
        require(id.matches(Regex("[a-f0-9]{48}")) && reto.matches(Regex("[a-f0-9]{64}")))
        val privada = almacen().getKey(NOME, null) as? PrivateKey ?: return null
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(privada)
            update("Notazas Android v1|$id|$reto".toByteArray())
            Base64.getEncoder().encodeToString(sign())
        }
    }

    fun borrar() = almacen().deleteEntry(NOME)
}
