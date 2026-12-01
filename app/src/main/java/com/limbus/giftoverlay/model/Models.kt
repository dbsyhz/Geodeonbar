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
    @SerializedName("gifts") val gifts: List<GiftData> = emptyList()
)

data class GiftData(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("aliases") val aliases: List<String> = emptyList(),
    @SerializedName("tier") val tier: Int = 2,
    @SerializedName("icon") val icon: String = ""
)

/**
 * 한 판(1~15층) 전체의 상태를 유지합니다.
 * 시작 기프트 3개나 이전 층에서 얻은 기프트도 acquiredGiftIds에 누적되며,
 * 해당 팩에 진입하는 즉시 빨간색으로 표시됩니다.
 */
data class RunState(
    val currentFloor: Int? = null,
    val currentPackId: String? = null,
    val acquiredGiftIds: Set<String> = emptySet()
)
