package com.kadu.ilha

data class TileDef(val id: String, val emoji: String, val label: String)

object Tiles {
    val ALL = listOf(
        TileDef("lanterna", "🔦", "Lanterna"),
        TileDef("wifi", "📶", "Wi-Fi"),
        TileDef("internet", "🌐", "Internet"),
        TileDef("bluetooth", "🔵", "Bluetooth"),
        TileDef("nao_perturbe", "🌙", "Não perturbe"),
        TileDef("rotacao", "🔄", "Rotação"),
        TileDef("som", "🔔", "Som"),
        TileDef("volume", "🔊", "Volume"),
        TileDef("camera", "📷", "Câmera"),
        TileDef("calculadora", "🧮", "Calculadora"),
        TileDef("timer", "⏱️", "Timer"),
        TileDef("ia", "✨", "Assistente"),
        TileDef("ajustes", "⚙️", "Ajustes"),
        TileDef("ilha", "🏝️", "Ilha"),
    )

    const val DEFAULT = "wifi,bluetooth,nao_perturbe,rotacao,som,camera,ia,ajustes"

    fun byId(id: String): TileDef? = ALL.firstOrNull { it.id == id }
}
