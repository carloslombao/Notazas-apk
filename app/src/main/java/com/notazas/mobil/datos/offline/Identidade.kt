package com.notazas.mobil.datos.offline

internal fun SnapshotAsignacion.mesmaMateria(outra: SnapshotAsignacion) =
    materia == outra.materia && curso_nome == outra.curso_nome &&
        ano_academico == outra.ano_academico && grupo_letra == outra.grupo_letra

internal val SnapshotAlumnoBase.nomeClave get() = claveAlumno(nome, apelidos)
internal val SnapshotAlumnoBase.identidade get() = qr_uid?.takeIf { it.isNotBlank() }?.let { "qr:$it" } ?: nomeClave
internal val SnapshotAlumnoBase.idLocal get() = identidade.hashCode()

internal fun SnapshotAsignacion.clave(a: SnapshotAlumnoBase) =
    if (alumnado.count { it.nomeClave == a.nomeClave } > 1) a.identidade else a.nomeClave

internal fun SnapshotAsignacion.claveEdicion(id: Int?, nome: String, apelidos: String): String {
    if (id == null && alumnado.isEmpty()) return claveAlumno(nome, apelidos)
    val a = if (id == null) alumnado.single { it.nome == nome && it.apelidos == apelidos }
        else alumnado.single { it.idLocal == id }
    return clave(a)
}

internal fun SnapshotAsignacion.validarIdentidades() {
    check(alumnado.distinctBy { it.idLocal }.size == alumnado.size) { "Revisa a matrícula. Hai identidades repetidas." }
    val duplicados = alumnado.groupBy { it.nomeClave }.filterValues { it.size > 1 }
    if (duplicados.isEmpty()) return
    check(duplicados.values.flatten().all { !it.qr_uid.isNullOrBlank() } &&
        xade_final.none { it.alumno in duplicados } && trimestres.values.none { t ->
            t.notas.any { it.alumno in duplicados } || t.actitude.any { it.alumno in duplicados } ||
                t.xade.any { it.alumno in duplicados }
        }) { "Hai datos antigos con nomes repetidos. Revisa a matrícula antes de sincronizar." }
}

/** Resolver por QR antes de comparar os rexistros. Só usar nomes en copias antigas inequívocas. */
internal fun SnapshotAsignacion.conciliar(outra: SnapshotAsignacion): Pair<SnapshotAsignacion, SnapshotAsignacion> {
    validarIdentidades()
    outra.validarIdentidades()
    val lista = outra.alumnado.toMutableList()
    val pares = alumnado.map { local ->
        val poloId = lista.singleOrNull { it.identidade == local.identidade }
        val porNome = lista.filter { it.nomeClave == local.nomeClave }
        val destino = poloId ?: when {
            porNome.isEmpty() -> local.also { lista.add(it) }
            porNome.size == 1 && (local.qr_uid.isNullOrBlank() || porNome.single().qr_uid.isNullOrBlank()) -> porNome.single()
            else -> error("Identidade ambigua. Revisa os QR do grupo.")
        }
        val unido = destino.copy(qr_uid = destino.qr_uid ?: local.qr_uid,
            data_nacemento = destino.data_nacemento?.takeIf { it.isNotBlank() } ?: local.data_nacemento)
        lista[lista.indexOf(destino)] = unido
        local to unido
    }
    val final = copy(alumnado = lista)
    fun SnapshotAsignacion.adaptar(mapa: Map<String, String>): SnapshotAsignacion {
        fun chave(k: String) = mapa[k] ?: k
        return copy(alumnado = lista, trimestres = trimestres.mapValues { (_, t) ->
            t.copy(notas = t.notas.map { it.copy(alumno = chave(it.alumno)) },
                actitude = t.actitude.map { it.copy(alumno = chave(it.alumno)) },
                xade = t.xade.map { it.copy(alumno = chave(it.alumno)) })
        }, xade_final = xade_final.map { it.copy(alumno = chave(it.alumno)) }).also { it.validarIdentidades() }
    }
    return adaptar(pares.associate { (a, b) -> clave(a) to final.clave(b) }) to
        outra.adaptar(outra.alumnado.associate { outra.clave(it) to final.clave(it) })
}
