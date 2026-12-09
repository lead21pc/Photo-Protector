package io.github.lead21pc.photoprotector.storage

import org.json.JSONException
import org.json.JSONObject

data class VaultSidecar(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val vaultFileName: String,
    val displayName: String,
    val mimeType: String,
    val sha256: String,
    val sizeBytes: Long,
    val originalUri: String,
    val createdAt: Long
) {
    fun toJson(): String = JSONObject().apply {
        put("schemaVersion", schemaVersion)
        put("vaultFileName", vaultFileName)
        put("displayName", displayName)
        put("mimeType", mimeType)
        put("sha256", sha256)
        put("sizeBytes", sizeBytes)
        put("originalUri", originalUri)
        put("createdAt", createdAt)
    }.toString()

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

        fun fromJson(raw: String): VaultSidecar? = try {
            val json = JSONObject(raw)
            val version = json.optInt("schemaVersion", -1)
            val vaultFileName = json.optString("vaultFileName", "").trim()
            val displayName = sanitizeDisplayName(json.optString("displayName", ""))
            val mimeType = json.optString("mimeType", "").trim()
            val sha256 = json.optString("sha256", "").trim().lowercase()
            val sizeBytes = json.optLong("sizeBytes", -1L)
            val originalUri = json.optString("originalUri", "").trim()
            val createdAt = json.optLong("createdAt", -1L)

            if (version != CURRENT_SCHEMA_VERSION ||
                vaultFileName.isEmpty() ||
                !SHA256_REGEX.matches(sha256) ||
                sizeBytes <= 0L ||
                !mimeType.startsWith("image/") ||
                createdAt <= 0L
            ) {
                null
            } else {
                VaultSidecar(
                    schemaVersion = version,
                    vaultFileName = vaultFileName,
                    displayName = displayName,
                    mimeType = mimeType,
                    sha256 = sha256,
                    sizeBytes = sizeBytes,
                    originalUri = originalUri,
                    createdAt = createdAt
                )
            }
        } catch (_: JSONException) {
            null
        }

        fun sanitizeDisplayName(raw: String?): String =
            raw?.take(256)?.filterNot { it.isISOControl() }?.trim()?.takeIf { it.isNotEmpty() } ?: "Photo"
    }
}
