package xyz.bi7khi.inventree.mobile.data.label

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.random.Random

private val Context.labelDataStore by preferencesDataStore(name = "inventree_labels")

/**
 * Stores label layouts and print settings.
 *
 * Every template type (stock / part / location) has a small library:
 * three read-only built-in layouts plus any number of user-saved presets. The
 * selected preset is persisted so the print screen reopens with the same
 * arrangement. Designs saved by older app versions are migrated into a custom
 * preset the first time the library is read.
 */
class LabelDesignStore(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }
    private val presetListSerializer = ListSerializer(LabelPreset.serializer())
    private val mutex = Mutex()

    suspend fun loadPresets(type: LabelTemplateType): List<LabelPreset> {
        val custom = ensureMigrated(type)
        return DefaultLabelDesigns.builtInPresets(type) + custom
    }

    suspend fun loadActivePreset(type: LabelTemplateType): LabelPreset {
        val presets = loadPresets(type)
        val activeId = context.labelDataStore.data.first()[activeKey(type)]
        return presets.firstOrNull { it.id == activeId } ?: presets.first()
    }

    suspend fun setActivePreset(type: LabelTemplateType, id: String) {
        val exists = loadPresets(type).any { it.id == id }
        if (!exists) return
        context.labelDataStore.edit { it[activeKey(type)] = id }
    }

    suspend fun createPreset(
        type: LabelTemplateType,
        name: String,
        design: LabelDesign,
    ): LabelPreset = mutex.withLock {
        var created: LabelPreset? = null
        context.labelDataStore.edit { prefs ->
            val custom = decodePresets(prefs[customKey(type)])
            val preset = LabelPreset(
                id = newCustomId(),
                name = uniqueName(name, DefaultLabelDesigns.builtInPresets(type) + custom),
                design = design,
            )
            prefs[customKey(type)] = encodePresets(custom + preset)
            prefs[activeKey(type)] = preset.id
            created = preset
        }
        checkNotNull(created)
    }

    /**
     * Updates a custom preset in place. Built-in presets are immutable, so
     * updating one transparently creates a custom copy instead.
     */
    suspend fun updatePreset(
        type: LabelTemplateType,
        id: String,
        design: LabelDesign,
        name: String? = null,
    ): LabelPreset {
        val builtIn = DefaultLabelDesigns.builtInPresets(type).firstOrNull { it.id == id }
        if (builtIn != null) {
            return createPreset(
                type = type,
                name = name ?: "${builtIn.name} 自定义",
                design = design,
            )
        }
        return mutex.withLock {
            var updated: LabelPreset? = null
            context.labelDataStore.edit { prefs ->
                val custom = decodePresets(prefs[customKey(type)])
                val index = custom.indexOfFirst { it.id == id }
                if (index >= 0) {
                    val finalName = name?.trim()?.takeIf { it.isNotBlank() } ?: custom[index].name
                    val preset = custom[index].copy(name = finalName, design = design)
                    prefs[customKey(type)] = encodePresets(
                        custom.toMutableList().also { it[index] = preset },
                    )
                    updated = preset
                } else {
                    val preset = LabelPreset(
                        id = newCustomId(),
                        name = uniqueName(
                            name ?: "我的版式",
                            DefaultLabelDesigns.builtInPresets(type) + custom,
                        ),
                        design = design,
                    )
                    prefs[customKey(type)] = encodePresets(custom + preset)
                    prefs[activeKey(type)] = preset.id
                    updated = preset
                }
            }
            checkNotNull(updated)
        }
    }

    suspend fun renamePreset(
        type: LabelTemplateType,
        id: String,
        name: String,
    ): LabelPreset? = mutex.withLock {
        val finalName = name.trim().takeIf { it.isNotBlank() } ?: return@withLock null
        var renamed: LabelPreset? = null
        context.labelDataStore.edit { prefs ->
            val custom = decodePresets(prefs[customKey(type)])
            val index = custom.indexOfFirst { it.id == id }
            if (index < 0) return@edit
            val updated = custom[index].copy(name = finalName)
            prefs[customKey(type)] = encodePresets(
                custom.toMutableList().also { it[index] = updated },
            )
            renamed = updated
        }
        renamed
    }

    suspend fun deletePreset(type: LabelTemplateType, id: String): Boolean = mutex.withLock {
        if (DefaultLabelDesigns.builtInPresets(type).any { it.id == id }) return@withLock false
        var removed = false
        context.labelDataStore.edit { prefs ->
            val custom = decodePresets(prefs[customKey(type)])
            val remaining = custom.filterNot { it.id == id }
            if (remaining.size == custom.size) return@edit
            prefs[customKey(type)] = encodePresets(remaining)
            if (prefs[activeKey(type)] == id) {
                prefs[activeKey(type)] = DefaultLabelDesigns.builtInPresets(type).first().id
            }
            removed = true
        }
        removed
    }

    /** Legacy single-design API retained for compatibility. */
    suspend fun load(type: LabelTemplateType): LabelDesign = loadActivePreset(type).design

    /** Legacy single-design API: saves into the active preset (copying built-ins). */
    suspend fun save(type: LabelTemplateType, design: LabelDesign) {
        updatePreset(type, loadActivePreset(type).id, design)
    }

    /** Removes all custom presets for a template and re-selects the standard layout. */
    suspend fun reset(type: LabelTemplateType) {
        context.labelDataStore.edit { prefs ->
            prefs.remove(legacyKey(type))
            prefs.remove(customKey(type))
            prefs.remove(activeKey(type))
        }
    }

    suspend fun loadSettings(): LabelPrintSettings {
        val raw = context.labelDataStore.data.first()[KEY_SETTINGS]
        if (raw.isNullOrBlank()) return LabelPrintSettings()
        return runCatching { json.decodeFromString<LabelPrintSettings>(raw) }
            .getOrElse { LabelPrintSettings() }
    }

    suspend fun saveSettings(settings: LabelPrintSettings) {
        context.labelDataStore.edit {
            it[KEY_SETTINGS] = json.encodeToString(LabelPrintSettings.serializer(), settings)
        }
    }

    private suspend fun ensureMigrated(type: LabelTemplateType): List<LabelPreset> =
        mutex.withLock {
            val prefs = context.labelDataStore.data.first()
            val rawCustom = prefs[customKey(type)]
            if (rawCustom != null) return@withLock decodePresets(rawCustom)

            val legacy = prefs[legacyKey(type)]
                ?.let { runCatching { json.decodeFromString<LabelDesign>(it) }.getOrNull() }
                ?: return@withLock emptyList()
            val migrated = LabelPreset(
                id = "custom-${type.key}-legacy",
                name = legacy.name.ifBlank { "${type.displayName} 自定义" },
                design = legacy,
            )
            context.labelDataStore.edit { editable ->
                editable[customKey(type)] = encodePresets(listOf(migrated))
                if (editable[activeKey(type)].isNullOrBlank()) {
                    editable[activeKey(type)] = migrated.id
                }
            }
            listOf(migrated)
        }

    private fun decodePresets(raw: String?): List<LabelPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(presetListSerializer, raw) }
            .getOrElse { emptyList() }
    }

    private fun encodePresets(presets: List<LabelPreset>): String =
        json.encodeToString(presetListSerializer, presets)

    private fun uniqueName(requested: String, existing: List<LabelPreset>): String {
        val base = requested.trim().ifBlank { "我的版式" }
        if (existing.none { it.name == base }) return base
        var index = 2
        while (existing.any { it.name == "$base ($index)" }) index++
        return "$base ($index)"
    }

    private fun newCustomId(): String =
        "custom-${System.currentTimeMillis()}-${Random.nextInt(1000, 9999)}"

    private fun legacyKey(type: LabelTemplateType) = stringPreferencesKey("design_${type.key}")

    private fun customKey(type: LabelTemplateType) = stringPreferencesKey("presets_${type.key}")

    private fun activeKey(type: LabelTemplateType) = stringPreferencesKey("active_preset_${type.key}")

    private companion object {
        val KEY_SETTINGS = stringPreferencesKey("print_settings")
    }
}
