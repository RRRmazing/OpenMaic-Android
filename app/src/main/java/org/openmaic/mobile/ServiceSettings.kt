package org.openmaic.mobile

import org.json.JSONArray
import org.json.JSONObject

internal val playbackRates = listOf(.75f, 1f, 1.25f, 1.5f, 2f)

internal data class VoicePreferences(
    val speed: Float = 1f,
    val mute: Boolean = false,
    val deviceOnly: Boolean = false,
    val pitch: Float = 1f,
)

internal data class ModelSlot(
    val id: String,
    val capability: String,
    val current: String,
    val status: Int,
    val readOnly: Boolean,
    val hasAssignment: Boolean,
    val options: List<String>,
)

internal data class ServiceSettings(val revision: Long?, val slots: List<ModelSlot>) {
    fun change(slot: ModelSlot, target: String?): JSONObject {
        require(slot in slots && !slot.readOnly)
        val change = obj("kind" to "slots")
        when (target) {
            null -> {
                require(slot.hasAssignment)
                change.put("clear", JSONArray().put(slot.id))
            }
            else -> {
                require(target in slot.options)
                change.put("set", obj(slot.id to target))
            }
        }
        return obj("revision" to revision, "change" to change)
    }
}

// Keep only display fields. Provider credentials, endpoints and options stay out of UI state.
internal fun parseSettings(data: JSONObject): ServiceSettings {
    val revision = data.get("revision")
    require(revision == JSONObject.NULL || (revision is Long || revision is Int) && data.getLong("revision") >= 0)
    val providers = data.getJSONArray("providers").objects()
    val choices = mutableMapOf<String, List<String>>()
    val slots = data.getJSONArray("slots").objects().map { item ->
        val capability = item.getString("capability")
        val effective = item.getJSONObject("effective")
        val current = when (effective.str("status")) {
            "assigned" -> listOf(effective.str("providerId"), effective.str("modelId"))
                .filter(String::isNotBlank).joinToString(":")
            else -> ""
        }
        val status = when (effective.str("status")) {
            "disabled" -> R.string.disabled_model
            "unassigned" -> R.string.unset_model
            else -> R.string.invalid_model
        }
        // Object assignments can carry fallback and transport settings. Preserve them on the web.
        val readOnly = item.optBoolean("locked", true) || item.optBoolean("configOnly") ||
            item.optJSONObject("assignment") != null
        val options = choices.getOrPut(capability) {
            providers.flatMap { provider ->
                val id = provider.str("id")
                val service = provider.optJSONObject("capabilities")?.optJSONObject(capability)
                if (id.isBlank() || service == null || capability in
                    provider.optJSONArray("unsupportedCapabilities").strings()) return@flatMap emptyList()
                val models = service.items("models").map { it.str("id") }.filter(String::isNotBlank)
                when {
                    capability in listOf("document", "webSearch", "webFetch") -> listOf(id)
                    models.isEmpty() && capability != "chat" -> listOf(id)
                    else -> models.map { "$id:$it" }
                }
            }.distinct()
        }
        ModelSlot(item.getString("slot"), capability, current, status, readOnly, item.has("assignment"), options)
    }
    return ServiceSettings(if (revision == JSONObject.NULL) null else data.getLong("revision"), slots)
}
