package xyz.bi7khi.inventree.mobile

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.bi7khi.inventree.mobile.data.label.DefaultLabelDesigns
import xyz.bi7khi.inventree.mobile.data.label.LabelPreset
import xyz.bi7khi.inventree.mobile.data.label.LabelTemplateType

class LabelPresetTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `every template exposes three distinct built-in layouts`() {
        LabelTemplateType.entries.forEach { type ->
            val presets = DefaultLabelDesigns.builtInPresets(type)
            assertEquals("built-in layout count for $type", 3, presets.size)
            assertEquals(presets.size, presets.map { it.id }.toSet().size)
            assertTrue(presets.all { it.builtIn })
            assertTrue(presets.all { it.name.isNotBlank() })
            assertTrue(presets.all { it.design.elements.isNotEmpty() })
        }
    }

    @Test
    fun `built-in elements stay inside the label bounds`() {
        LabelTemplateType.entries.forEach { type ->
            DefaultLabelDesigns.builtInPresets(type).forEach { preset ->
                assertTrue("${preset.id} width", preset.design.widthMm > 0f)
                assertTrue("${preset.id} height", preset.design.heightMm > 0f)
                preset.design.elements.forEach { element ->
                    assertTrue("${preset.id}/${element.id} x", element.x >= 0f)
                    assertTrue("${preset.id}/${element.id} y", element.y >= 0f)
                    assertTrue("${preset.id}/${element.id} width", element.width > 0f)
                    assertTrue("${preset.id}/${element.id} height", element.height > 0f)
                    assertTrue(
                        "${preset.id}/${element.id} right edge",
                        element.x + element.width <= 1.001f,
                    )
                    assertTrue(
                        "${preset.id}/${element.id} bottom edge",
                        element.y + element.height <= 1.001f,
                    )
                }
            }
        }
    }

    @Test
    fun `standard layout remains the fallback design`() {
        LabelTemplateType.entries.forEach { type ->
            val standard = DefaultLabelDesigns.builtInPresets(type).first()
            assertEquals(standard.design, DefaultLabelDesigns.forType(type))
        }
    }

    @Test
    fun `label preset round-trips through json`() {
        val original = DefaultLabelDesigns.builtInPresets(LabelTemplateType.STOCK).last()
        val encoded = json.encodeToString(LabelPreset.serializer(), original)
        val decoded = json.decodeFromString(LabelPreset.serializer(), encoded)
        assertEquals(original, decoded)
        assertNotNull(decoded.design.elements.firstOrNull())
    }
}
