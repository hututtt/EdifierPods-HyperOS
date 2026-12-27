package dev.hyperears.integration

/**
 * Edifier ANC group table (wire index -> noise mode), derived from the ANC group
 * definitions in Panda35064/edifierpods-coloros (GPL-3.0), which extracted them from
 * Edifier Connect v8.5.8 ProtocolConfigurations.getANC(1..54). The ANC query (0xCC)
 * response payload is [groupIndex][ancConfigIndex][gain?]; the group reported by the
 * headset selects the dialect, so models without a captured dialect (e.g. Lolli Pro 5)
 * still get correct mode read/write once the headset answers.
 */
internal object EdifierAncGroups {
    /** groupIndex -> (ancConfigIndex -> mode) */
    val groups: Map<Int, Map<Int, NoiseMode>> = mapOf(
        1 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY),
        2 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.TRANSPARENCY),
        3 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY),
        4 to mapOf(1 to NoiseMode.TRANSPARENCY, 2 to NoiseMode.OFF),
        5 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.TRANSPARENCY),
        6 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.TRANSPARENCY),
        7 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC),
        8 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.TRANSPARENCY, 6 to NoiseMode.WIND),
        9 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC),
        10 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.WIND),
        11 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC),
        12 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY),
        13 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY, 4 to NoiseMode.TRANSPARENCY),
        14 to mapOf(1 to NoiseMode.OFF, 2 to NoiseMode.TRANSPARENCY, 3 to NoiseMode.ANC, 4 to NoiseMode.ANC, 5 to NoiseMode.ANC),
        15 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY, 4 to NoiseMode.OFF, 5 to NoiseMode.WIND),
        16 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.WIND, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.OFF),
        17 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY, 3 to NoiseMode.OFF),
        18 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY, 4 to NoiseMode.OFF),
        19 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.WIND, 6 to NoiseMode.OFF),
        20 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY, 4 to NoiseMode.OFF),
        21 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY, 3 to NoiseMode.WIND),
        22 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.WIND, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.OFF),
        23 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY, 3 to NoiseMode.OFF),
        24 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY, 3 to NoiseMode.WIND),
        25 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.WIND, 5 to NoiseMode.TRANSPARENCY, 6 to NoiseMode.OFF),
        26 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.WIND, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.OFF),
        27 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.WIND, 5 to NoiseMode.TRANSPARENCY, 6 to NoiseMode.OFF),
        28 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY, 3 to NoiseMode.OFF),
        29 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.WIND, 6 to NoiseMode.OFF),
        31 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.WIND, 6 to NoiseMode.OFF),
        32 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.WIND, 6 to NoiseMode.OFF),
        33 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY),
        34 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.WIND, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.OFF),
        35 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY),
        36 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY, 4 to NoiseMode.WIND, 5 to NoiseMode.OFF),
        37 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.OFF),
        38 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.OFF),
        39 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.OFF),
        40 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY, 3 to NoiseMode.OFF),
        41 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY, 4 to NoiseMode.WIND, 5 to NoiseMode.OFF),
        42 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.OFF),
        43 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY, 3 to NoiseMode.WIND, 4 to NoiseMode.OFF),
        44 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.WIND, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.OFF),
        45 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.OFF),
        46 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.WIND, 5 to NoiseMode.TRANSPARENCY, 6 to NoiseMode.OFF),
        47 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.WIND, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.OFF),
        48 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.ANC, 4 to NoiseMode.WIND, 5 to NoiseMode.TRANSPARENCY, 6 to NoiseMode.OFF),
        49 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY, 4 to NoiseMode.OFF),
        50 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.TRANSPARENCY, 4 to NoiseMode.OFF),
        51 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.ANC, 3 to NoiseMode.WIND, 4 to NoiseMode.TRANSPARENCY, 5 to NoiseMode.OFF),
        53 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.WIND, 3 to NoiseMode.TRANSPARENCY, 4 to NoiseMode.OFF),
        54 to mapOf(1 to NoiseMode.ANC, 2 to NoiseMode.TRANSPARENCY, 3 to NoiseMode.OFF),
    )

    fun dialect(groupIndex: Int): EdifierAncDialect? {
        val read = groups[groupIndex] ?: return null
        // Write with the first (primary) wire index offered for each mode.
        val write = LinkedHashMap<NoiseMode, Int>()
        for ((index, mode) in read) write.putIfAbsent(mode, index)
        if (write.isEmpty()) return null
        return EdifierAncDialect(index = groupIndex, readValues = read, writeValues = write)
    }
}
