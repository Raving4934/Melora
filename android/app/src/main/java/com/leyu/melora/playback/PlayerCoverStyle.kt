package com.leyu.melora.playback

enum class PlayerCoverStyle(val storageValue: String) {
    Default("default"),
    Circle("circle"),
    Vinyl("vinyl"),
    FluidGlow("fluid_glow"),
    LiquidPlanet("liquid_planet");

    val isFluid: Boolean get() = this == FluidGlow || this == LiquidPlanet

    companion object {
        fun restore(value: String?, fallback: PlayerCoverStyle = Default): PlayerCoverStyle =
            entries.firstOrNull { it.storageValue == value } ?: fallback
    }
}
