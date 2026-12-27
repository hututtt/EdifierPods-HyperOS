package dev.hyperears.integration

/**
 * Edifier scene group table (sceneGroupIndex -> scene items), derived from
 * Panda35064/edifierpods-coloros (GPL-3.0), extracted from Edifier Connect
 * v8.5.8 ProtocolConfigurations.getScene(0..22). The scene query (0x08)
 * response is [sceneIndex][groupIndex] on models that report the group.
 * Spatial audio may live here (Space/SpaceEffect/SpaceTrack/SpaceOn items)
 * instead of the dedicated 0x6C/0x6D channel; the reference implementation
 * prefers 0x6D when the capability bit is set and falls back to the scene.
 */
internal object EdifierSceneGroups {
    data class Item(val wireIndex: Int, val labelZh: String, val enumType: String) {
        val isGameMode: Boolean
            get() = enumType in GAME_ENUMS
        val isSpatialAudio: Boolean
            get() = enumType in SPATIAL_ENUMS
    }

    private val GAME_ENUMS = setOf("Game", "GameMode", "GameOn", "FPS")
    private val SPATIAL_ENUMS = setOf(
        "SpaceEffect", "Space", "SpaceTrack", "SpaceOn", "DolbyEffect", "DolbyEffectTrack",
    )

    val groups: Map<Int, List<Item>> = mapOf(
        0 to listOf(Item(0, "游戏关", "GameOff"), Item(1, "游戏开", "GameOn")),
        1 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game")),
        2 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "影院", "Theaters")),
        3 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "空间音频(支持头部追踪)", "SpaceTrack")),
        4 to listOf(Item(0, "音乐", "Music"), Item(1, "空间音频开(支持头部追踪)", "SpaceOn")),
        5 to listOf(Item(0, "蓝牙", "Bluetooth"), Item(1, "FM", "FM")),
        6 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "空间音效", "SpaceEffect")),
        7 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "运动", "Sport"), Item(3, "听书", "Book"), Item(4, "影院", "Theaters")),
        8 to listOf(Item(0, "音乐", "Music"), Item(1, "空间音效", "SpaceEffect")),
        9 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "空间音频", "Space")),
        10 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "空间音频(支持头部追踪)", "SpaceTrack")),
        11 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "运动", "Sport"), Item(3, "听书", "Book"), Item(4, "空间音效", "SpaceEffect")),
        12 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "空间音效", "SpaceEffect")),
        13 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "电影", "Movie")),
        14 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "运动", "Sport"), Item(3, "空间音效", "SpaceEffect")),
        15 to listOf(Item(0, "音乐", "Music"), Item(1, "耳返", "EarReturn")),
        16 to listOf(Item(0, "FPS(FPS音效不可调)", "FPS"), Item(1, "均衡", "Balance")),
        17 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "运动", "Sport"), Item(3, "听书", "Book"), Item(4, "影院", "Theaters")),
        18 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "影院", "Theaters")),
        19 to listOf(Item(0, "音乐模式", "MusicMode"), Item(1, "游戏模式", "GameMode"), Item(2, "杜比音效", "DolbyEffect")),
        20 to listOf(Item(0, "音乐模式", "MusicMode"), Item(1, "游戏模式", "GameMode"), Item(2, "杜比音效(支持头部追踪)", "DolbyEffectTrack")),
        21 to listOf(Item(0, "音乐模式", "MusicMode"), Item(1, "游戏模式", "GameMode"), Item(2, "专属调音", "ExclusiveTuning")),
        22 to listOf(Item(0, "音乐", "Music"), Item(1, "游戏", "Game"), Item(2, "运动", "Sport"), Item(3, "听书", "Book"), Item(4, "影院", "Theaters")),
    )

    fun items(groupIndex: Int): List<Item> = groups[groupIndex].orEmpty()
    fun item(groupIndex: Int, wireIndex: Int): Item? =
        items(groupIndex).firstOrNull { it.wireIndex == wireIndex }
    fun spatialItem(groupIndex: Int): Item? =
        items(groupIndex).firstOrNull { it.isSpatialAudio }
    fun musicItem(groupIndex: Int): Item? =
        items(groupIndex).firstOrNull { !it.isGameMode && !it.isSpatialAudio }
}
