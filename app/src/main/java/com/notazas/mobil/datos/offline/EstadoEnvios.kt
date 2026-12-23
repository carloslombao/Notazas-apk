package com.notazas.mobil.datos.offline

import android.content.Context
import com.notazas.mobil.datos.fotos.*
import com.notazas.mobil.datos.local.SesionLocal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

internal data class ResumoEnvios(val notas: List<String>, val fotos: List<String>,
    val avisos: List<String>, val datas: List<String>, val traballos: List<String>)

internal object EstadoEnvios {
    private fun prefs(c: Context, conta: String) = c.getSharedPreferences("envios_$conta", Context.MODE_PRIVATE)

    // Só se persisten datas e avisos xenéricos. Os nomes lense dos rexistros cifrados.
    suspend fun rexistrar(c: Context, conta: String?, tipo: String, aviso: String? = null) {
        if (conta == null || SesionLocal.cargar()?.contaFotos != conta) return
        val editor = prefs(c, conta).edit()
        if (aviso == null) editor.putLong(tipo, System.currentTimeMillis())
        editor.putString("erro_$tipo", aviso).apply()
    }

    suspend fun resumo(c: Context): ResumoEnvios? = withContext(Dispatchers.IO) {
        val conta = SesionLocal.cargar()?.contaFotos ?: return@withContext null
        val prefs = prefs(c, conta)
        val notas = CacheOffline.listarPendentesIds(c).map { id ->
            val s = CacheOffline.lerAsignacion(c, id)?.snapshot
            if (s == null) "Materia $id · copia ilexible, conservada para revisión"
            else "${s.curso_nome}${s.grupo_letra} · ${s.materia}"
        }
        val almacen = AlmacenFotos(c, conta)
        val traballos = almacen.traballos().map { f ->
            runCatching {
                val t = almacen.lerTraballo(f)
                "${t.columna.nome} · " + if (t.enBox) "en BoxAbalar, falta o servidor" else "pendente de sincronizar"
            }.getOrDefault("Traballo pendente de revisión")
        }
        val fotos = almacen.pendentes().map { f ->
            runCatching {
                val d = almacen.lerDatos(f)
                "${d.alumno} · ${d.traballo}" + if (almacen.precisaRevision(f)) " · revisar en Traballos" else ""
            }.getOrDefault("Foto ilexible · conservada para revisión")
        }
        val avisos = mutableListOf<String>()
        val datas = listOf("BoxAbalar", "Servidor", "Traballos", "Fotos").map { tipo ->
            val ms = prefs.getLong(tipo, 0)
            if ((tipo != "Fotos" || fotos.isNotEmpty()) && (tipo != "Traballos" || traballos.isNotEmpty()))
                prefs.getString("erro_$tipo", null)?.let { avisos.add(it) }
            val data = if (ms > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))
                else "sen confirmación"
            "$tipo · $data"
        }
        val antigo = c.getSharedPreferences("cache_offline_pendentes", Context.MODE_PRIVATE)
        if (antigo.getStringSet("asignacions_pendentes", emptySet()).orEmpty().any {
                java.io.File(c.filesDir, "cache_offline/asignacion_$it.json").exists()
            }) avisos.add("Quedan cambios dunha versión anterior. Conecta co servidor coa conta orixinal para verificalos.")
        if (SesionLocal.cargar()?.contaFotos == conta) ResumoEnvios(notas, fotos, avisos, datas, traballos) else null
    }
}
