package com.notazas.mobil.datos.modelos

import kotlinx.serialization.Serializable

@Serializable
data class ItemRubrica(val nome: String, val peso: Int)

@Serializable
data class Rubrica(val version: Int, val nome: String, val items: List<ItemRubrica>) {
    fun normalizada(): Rubrica {
        val copia = copy(nome = nome.trim(), items = items.map { it.copy(nome = it.nome.trim()) })
        require(version == 1 && copia.nome.length in 1..80 && items.size in 1..20)
        require(copia.items.all { it.nome.length in 1..80 && it.peso in 1..100 })
        require(copia.items.distinctBy { it.nome.lowercase() }.size == items.size)
        return copia
    }

    fun nota(estrelas: List<Int>): Double? {
        if (estrelas.size != items.size || estrelas.any { it !in 1..5 }) return null
        val total = items.sumOf { it.peso }
        if (total <= 0) return null
        val puntos = items.indices.sumOf { items[it].peso * estrelas[it] }
        return ((200 * puntos + total / 2) / total) / 100.0
    }

    companion object {
        val proposta = Rubrica(1, "Traballo creativo",
            listOf("Creatividade", "Presentación", "Técnica", "Autonomía").map { ItemRubrica(it, 25) })
    }
}
