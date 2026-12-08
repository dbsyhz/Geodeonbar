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
    @SerializedName("floors_normal") val floorsNormal: List<Int> = emptyList(),
    @SerializedName("floors_hard") val floorsHard: List<Int> = emptyList(),
    @SerializedName("gifts") val gifts: List<GiftData> = emptyList(),
    @SerializedName("pack_image") val packImage: String? = null
)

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
    /** 이 루트가 어느 난이도용인지. 비어 있으면 예전에 만든 루트다. */
    @SerializedName("difficulty") val difficulty: String = "",
    @SerializedName("floors") val floors: List<FloorPlan> = emptyList()
)

data class RoutePresetStore(
    @SerializedName("selected_slot_index") val selectedSlotIndex: Int = 0,
    @SerializedName("slots") val slots: List<RoutePreset> = emptyList()
)

data class RunState(
    val currentFloor: Int? = null,
    val currentPackId: String? = null,
    val acquiredGiftIds: Set<String> = emptySet()
)
