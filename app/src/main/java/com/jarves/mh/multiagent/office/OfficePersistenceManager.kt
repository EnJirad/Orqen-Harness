package com.jarves.mh.multiagent.office

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Persistence manager for AI Office configuration and user preferences.
 *
 * Persists:
 * - Last selected AI Universe view mode (Galaxy vs Office)
 * - Last selected Office camera mode (2D vs 3D) and camera preferences
 * - Last selected room
 * - Stable workspace desk assignments & preferred rooms
 * - Custom agent visual appearances
 * - Custom furniture placements
 *
 * Strictly NEVER persists temporary visual/execution states as authoritative Agent state.
 * Authoritative Agent execution state always remains owned by the ORQEN Agent Runtime.
 */
class OfficePersistenceManager(
    private val configFile: File,
) {
    private val fileLock: Any = fileLocks.computeIfAbsent(configFile.absolutePath) { Any() }

    fun save(config: OfficePersistedConfig) {
        synchronized(fileLock) {
            val parent = configFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val json = serialize(config)
            val tempFile = File(configFile.parentFile, "${configFile.name}.tmp")
            tempFile.writeText(json.toString(2), Charsets.UTF_8)
            if (!tempFile.renameTo(configFile)) {
                configFile.writeText(json.toString(2), Charsets.UTF_8)
                tempFile.delete()
            }
        }
    }

    fun load(): OfficePersistedConfig {
        synchronized(fileLock) {
            if (!configFile.isFile) return OfficePersistedConfig()
            return runCatching {
                val raw = configFile.readText(Charsets.UTF_8)
                if (raw.isBlank()) return OfficePersistedConfig()
                deserialize(JSONObject(raw))
            }.getOrElse {
                OfficePersistedConfig()
            }
        }
    }

    fun serialize(config: OfficePersistedConfig): JSONObject {
        val root = JSONObject()
        root.put("version", SCHEMA_VERSION)
        root.put("lastViewMode", config.lastViewMode.name)
        root.put("lastCameraMode", config.lastCameraMode.name)
        if (config.lastSelectedRoomId != null) {
            root.put("lastSelectedRoomId", config.lastSelectedRoomId)
        }
        root.put("cameraZoom", config.cameraZoom.toDouble())
        root.put("cameraYawRad", config.cameraYawRad.toDouble())
        root.put("cameraPitchRad", config.cameraPitchRad.toDouble())

        val wsObj = JSONObject()
        config.workspaceAssignments.forEach { (agentId, deskId) -> wsObj.put(agentId, deskId) }
        root.put("workspaceAssignments", wsObj)

        val prefRoomsObj = JSONObject()
        config.preferredRoomsByAgent.forEach { (agentId, roomId) -> prefRoomsObj.put(agentId, roomId) }
        root.put("preferredRoomsByAgent", prefRoomsObj)

        val appearancesObj = JSONObject()
        config.agentAppearances.forEach { (agentId, app) ->
            appearancesObj.put(
                agentId,
                JSONObject().apply {
                    put("spriteSheetKey", app.spriteSheetKey)
                    put("skinToneArgb", app.skinToneArgb)
                    put("hairColorArgb", app.hairColorArgb)
                    put("outfitPrimaryArgb", app.outfitPrimaryArgb)
                    put("outfitSecondaryArgb", app.outfitSecondaryArgb)
                    put("accessoryKey", app.accessoryKey)
                },
            )
        }
        root.put("agentAppearances", appearancesObj)

        val furnitureArr = JSONArray()
        config.customFurniture.forEach { f ->
            furnitureArr.put(
                JSONObject().apply {
                    put("id", f.id)
                    put("type", f.type.name)
                    put("roomId", f.roomId)
                    put("gridX", f.gridX)
                    put("gridY", f.gridY)
                    put("widthTiles", f.widthTiles)
                    put("heightTiles", f.heightTiles)
                    put("facing", f.facing.name)
                    put("label", f.label)
                },
            )
        }
        root.put("customFurniture", furnitureArr)
        return root
    }

    fun deserialize(root: JSONObject): OfficePersistedConfig {
        val lastViewMode = parseEnum(root.optString("lastViewMode"), UniverseViewMode.GALAXY)
        val lastCameraMode = parseEnum(root.optString("lastCameraMode"), OfficeCameraMode.ISOMETRIC_2D)
        val lastSelectedRoomId = root.optString("lastSelectedRoomId", "").ifBlank { null }
        val cameraZoom = root.optDouble("cameraZoom", 1.0).toFloat()
            .coerceIn(OfficeCameraState.MIN_ZOOM, OfficeCameraState.MAX_ZOOM)
        val cameraYawRad = root.optDouble("cameraYawRad", OfficeCameraState.FIXED_ISO_YAW_RAD.toDouble()).toFloat()
        val cameraPitchRad = root.optDouble("cameraPitchRad", OfficeCameraState.FIXED_ISO_PITCH_RAD.toDouble()).toFloat()

        val wsMap = LinkedHashMap<String, String>()
        root.optJSONObject("workspaceAssignments")?.let { obj ->
            obj.keys().forEach { key ->
                val value = obj.optString(key, "")
                if (value.isNotBlank()) wsMap[key] = value
            }
        }

        val prefRoomsMap = LinkedHashMap<String, String>()
        root.optJSONObject("preferredRoomsByAgent")?.let { obj ->
            obj.keys().forEach { key ->
                val value = obj.optString(key, "")
                if (value.isNotBlank()) prefRoomsMap[key] = value
            }
        }

        val appearancesMap = LinkedHashMap<String, CharacterAppearance>()
        root.optJSONObject("agentAppearances")?.let { obj ->
            obj.keys().forEach { agentId ->
                val item = obj.optJSONObject(agentId) ?: return@forEach
                appearancesMap[agentId] = CharacterAppearance(
                    spriteSheetKey = item.optString("spriteSheetKey", "pixel_agent_default"),
                    skinToneArgb = item.optLong("skinToneArgb", 0xFFF5CBA7L),
                    hairColorArgb = item.optLong("hairColorArgb", 0xFF2C1E14L),
                    outfitPrimaryArgb = item.optLong("outfitPrimaryArgb", 0xFF059669L),
                    outfitSecondaryArgb = item.optLong("outfitSecondaryArgb", 0xFFD1FAE5L),
                    accessoryKey = item.optString("accessoryKey", "none"),
                )
            }
        }

        val customFurniture = mutableListOf<OfficeFurniture>()
        root.optJSONArray("customFurniture")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id", "")
                val roomId = item.optString("roomId", "")
                if (id.isBlank() || roomId.isBlank()) continue
                customFurniture += OfficeFurniture(
                    id = id,
                    type = parseEnum(item.optString("type"), FurnitureType.PLANT),
                    roomId = roomId,
                    gridX = item.optInt("gridX", 0),
                    gridY = item.optInt("gridY", 0),
                    widthTiles = item.optInt("widthTiles", 1).coerceAtLeast(1),
                    heightTiles = item.optInt("heightTiles", 1).coerceAtLeast(1),
                    facing = parseEnum(item.optString("facing"), CharacterDirection.SOUTH),
                    label = item.optString("label", ""),
                )
            }
        }

        return OfficePersistedConfig(
            lastViewMode = lastViewMode,
            lastCameraMode = lastCameraMode,
            lastSelectedRoomId = lastSelectedRoomId,
            cameraZoom = cameraZoom,
            cameraYawRad = cameraYawRad,
            cameraPitchRad = cameraPitchRad,
            workspaceAssignments = wsMap,
            preferredRoomsByAgent = prefRoomsMap,
            agentAppearances = appearancesMap,
            customFurniture = customFurniture,
        )
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return runCatching { enumValueOf<T>(raw) }.getOrElse { fallback }
    }

    companion object {
        const val SCHEMA_VERSION = 1
        private val fileLocks = ConcurrentHashMap<String, Any>()
    }
}
