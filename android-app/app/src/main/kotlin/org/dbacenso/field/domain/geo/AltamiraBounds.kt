package org.dbacenso.field.domain.geo

/**
 * Límites geográficos del área operativa exclusiva:
 * Municipio de Altamira, Tamaulipas (INEGI 28003 — zonas urbana y rural).
 */
object AltamiraBounds {
    const val SOUTH = 22.30
    const val WEST = -98.45
    const val NORTH = 22.95
    const val EAST = -97.80

    const val CENTER_LAT = 22.3958
    const val CENTER_LON = -97.9369

    const val MIN_ZOOM = 10.5
    const val MAX_ZOOM = 19.5

    fun contains(lat: Double, lon: Double): Boolean =
        lat in SOUTH..NORTH && lon in WEST..EAST
}
