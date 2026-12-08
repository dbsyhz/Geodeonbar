package com.limbus.giftoverlay.model

import com.google.gson.annotations.SerializedName

data class PackConfig(
    @SerializedName("version") val version: Int = 1,
    @SerializedName("packs") val packs: List<PackData> = emptyList()
)

data class PackData(
    @SerializedName("pack_id") val packId: String,
    @SerializedName("pack_name") val packName: String,
    @SerializedName("aliases") val aliases: List<String> = emptyList(),
    /** 노말과 하드를 합친 층. 난이도를 아직 모를 때 쓴다. */
    @SerializedName("floors") val floors: List<Int> = emptyList(),
    // Gson 은 생성자를 거치지 않고 필드를 채우므로, 없는 키는 기본값이 아니라
    // null 이 된다. 이 두 칸이 없던 때의 packs.json 이 기기에 남아 있을 수
    // 있어서 null 을 받을 수 있게 두고, 읽을 때 빈 목록으로 바꾼다.
    @SerializedName("floors_normal") private val floorsNormalRaw: List<Int>? = null,
    @SerializedName("floors_hard") private val floorsHardRaw: List<Int>? = null,
    @SerializedName("gifts") val gifts: List<GiftData> = emptyList(),
    @SerializedName("pack_image") val packImage: String? = null
) {
    val floorsNormal: List<Int> get() = floorsNormalRaw ?: emptyList()
    val floorsHard: List<Int> get() = floorsHardRaw ?: emptyList()
}

/** 거울던전 난이도. 층마다 나오는 팩이 다르다. */
enum class Difficulty { UNKNOWN, NORMAL, HARD }

data class GiftData(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("aliases") val aliases: List<String> = emptyList(),
    @SerializedName("icon") val icon: String = ""
)

data class FloorPlan(
    @SerializedName("floor") val floor: Int,
    @SerializedName("pack_id") val packId: String,
    @SerializedName("gift_ids") val giftIds: List<String> = emptyList()
)

data class RoutePreset(
    @SerializedName("slot_index") val slotIndex: Int = 0,
    @SerializedName("name") val name: String = "",
    @SerializedName("max_floor") val maxFloor: Int = 15,
    /**
     * 이 루트가 어느 난이도용인지. 비어 있으면 이 칸이 생기기 전에 만든 루트다.
     * Gson 이 없는 키를 null 로 두므로 null 을 받을 수 있게 둔다.
     */
    @SerializedName("difficulty") private val difficultyRaw: String? = null,
    @SerializedName("floors") val floors: List<FloorPlan> = emptyList()
) {
    val difficulty: String get() = difficultyRaw ?: ""
}

data class RoutePresetStore(
    @SerializedName("selected_slot_index") val selectedSlotIndex: Int = 0,
    @SerializedName("slots") val slots: List<RoutePreset> = emptyList()
)

data class RunState(
    val currentFloor: Int? = null,
    val currentPackId: String? = null,
    val acquiredGiftIds: Set<String> = emptySet()
)
