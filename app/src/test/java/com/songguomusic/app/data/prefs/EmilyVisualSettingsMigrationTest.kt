package com.songguomusic.app.data.prefs

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmilyVisualSettingsMigrationTest {
    private val v4Preset = EmilyVisualSettings(
        stageJumpStrength = .65f, intensity = .75f, cameraStrength = .35f,
        depth = .30f, colorBoost = 1.08f, flowSpeed = .90f,
    )

    private fun stored(settings: EmilyVisualSettings, schema: Int): String =
        JSONObject(settings.toStored()).put("schemaVersion", schema).toString()

    @Test fun completeV4PresetMigratesOnceAndKeepsLyricsAndPointSize() {
        val custom = v4Preset.copy(
            pointScale = 1.3f, lyricScale = 1.2f, particleLyrics = false,
            lyricDisplayMode = "dual", lyricMotionStyle = "glass",
            lyricTranslationMode = "off", lyricGlow = false,
        )
        val input = stored(custom, 4)
        assertTrue(EmilyVisualSettings.requiresStorageMigration(input))
        val migrated = EmilyVisualSettings.fromStored(input)
        val expected = EmilyVisualSettings().copy(
            pointScale = 1.3f, lyricScale = 1.2f, particleLyrics = false,
            lyricDisplayMode = "dual", lyricMotionStyle = "glass",
            lyricTranslationMode = "off", lyricGlow = false,
        )
        assertEquals(expected, migrated)
        assertFalse(EmilyVisualSettings.requiresStorageMigration(migrated.toStored()))
        assertEquals(expected, EmilyVisualSettings.fromStored(migrated.toStored()))
    }

    @Test fun changingAnyV4VisualDialKeepsTheWholeVisualMix() {
        listOf(
            v4Preset.copy(stageJumpStrength = .66f), v4Preset.copy(intensity = .76f),
            v4Preset.copy(cameraStrength = .36f), v4Preset.copy(depth = .31f),
            v4Preset.copy(colorBoost = 1.07f), v4Preset.copy(flowSpeed = .91f),
            v4Preset.copy(stageJumpStrength = 0f),
        ).forEach { custom -> assertEquals(custom, EmilyVisualSettings.fromStored(stored(custom, 4))) }
    }

    @Test fun freshAndInvalidMotionSettingsUseTwentyPercent() {
        val defaults = EmilyVisualSettings()
        assertEquals(.2f, defaults.stageJumpStrength, 0f)
        assertEquals(.2f, defaults.cameraStrength, 0f)
        assertEquals(defaults, defaults.copy(stageJumpStrength = Float.NaN, cameraStrength = Float.NaN).normalized())
        assertEquals(defaults, EmilyVisualSettings.fromStored(null))
        assertEquals(defaults, EmilyVisualSettings.fromStored("{}"))
    }

    @Test fun baselineMotionMigratesOnlyForHistoricalPresets() {
        val expected = EmilyVisualSettings(lyricGlow = false)
        val baseline = expected.copy(stageJumpStrength = .55f, cameraStrength = .5f)
        for (schema in listOf(1, 2, 3, 5)) {
            val old = when (schema) {
                1 -> baseline.copy(stageJumpStrength = 0f)
                2 -> baseline.copy(stageJumpStrength = .4f)
                else -> baseline
            }
            assertEquals(expected, EmilyVisualSettings.fromStored(stored(old, schema)))
        }
        for (schema in listOf(3, 5)) {
            for (mix in listOf(baseline.copy(depth = .32f), baseline.copy(cameraStrength = 0f), baseline.copy(stageJumpStrength = .56f))) {
                assertEquals(mix, EmilyVisualSettings.fromStored(stored(mix, schema)))
            }
        }
        assertEquals(baseline, EmilyVisualSettings.fromStored(baseline.toStored()))
    }

    @Test fun otherSchemasRetainTheirOwnJumpRules() {
        assertEquals(v4Preset, EmilyVisualSettings.fromStored(stored(v4Preset, 3)))
        assertEquals(v4Preset, EmilyVisualSettings.fromStored(v4Preset.toStored()))
        val defaults = EmilyVisualSettings()
        assertEquals(defaults, EmilyVisualSettings.fromStored(stored(defaults.copy(stageJumpStrength = .4f), 2)))
        val zero = defaults.copy(stageJumpStrength = 0f)
        assertEquals(zero, EmilyVisualSettings.fromStored(stored(zero, 2)))
        assertEquals(defaults, EmilyVisualSettings.fromStored(stored(zero, 1)))
    }
}
