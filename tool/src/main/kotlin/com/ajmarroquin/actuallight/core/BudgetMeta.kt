package com.ajmarroquin.actuallight.core

import java.io.File

/** What the app keeps next to a downloaded budget (like Actual's metadata.json). */
data class BudgetMeta(
    val cloudFileId: String,
    val groupId: String,
    val encryptKeyId: String?,
    val budgetName: String,
    val lastSyncedTimestamp: String?,
) {
    fun toJson(): String = buildString {
        append("{\"cloudFileId\":").append(Json.quote(cloudFileId))
        append(",\"groupId\":").append(Json.quote(groupId))
        append(",\"encryptKeyId\":").append(encryptKeyId?.let { Json.quote(it) } ?: "null")
        append(",\"budgetName\":").append(Json.quote(budgetName))
        append(",\"lastSyncedTimestamp\":")
        append(lastSyncedTimestamp?.let { Json.quote(it) } ?: "null")
        append("}")
    }

    fun save(file: File) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(toJson())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    companion object {
        fun load(file: File): BudgetMeta? {
            if (!file.exists()) return null
            val o = Json.parseObject(file.readText())
            return BudgetMeta(
                cloudFileId = Json.str(o["cloudFileId"]) ?: return null,
                groupId = Json.str(o["groupId"]) ?: return null,
                encryptKeyId = Json.str(o["encryptKeyId"]),
                budgetName = Json.str(o["budgetName"]) ?: "Budget",
                lastSyncedTimestamp = Json.str(o["lastSyncedTimestamp"]),
            )
        }
    }
}
