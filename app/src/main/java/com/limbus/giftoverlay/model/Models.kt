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
    @SerializedName("floors") val floors: List<Int> = emptyList(),
    @SerializedName("gifts") val gifts: List<GiftData> = emptyList(),
    @SerializedName("pack_image") val packImage: String? = null
)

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
    @SerializedName("floors") val floors: List<FloorPlan> = emptyList()
)

data class RoutePresetStore(
    @SerializedName("selected_slot_index") val selectedSlotIndex: Int = 0,
    @SerializedName("slots") val slots: List<RoutePreset> = emptyList()
)

data class RunState(
    val currentFloor: Int? = null,
    val currentPackId: String? = null,
    val acquiredGiftIds: Set<String> = emptySet(),
    /** 기프트 ID -> 실제 획득을 감지한 elapsedRealtime. 일괄 등록분은 담지 않는다. */
    val acquiredAtMs: Map<String, Long> = emptyMap()
)
