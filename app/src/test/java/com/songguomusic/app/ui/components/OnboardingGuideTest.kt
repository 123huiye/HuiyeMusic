package com.songguomusic.app.ui.components

import com.songguomusic.app.data.prefs.ONBOARDING_SKIP_ALL_TOKEN
import com.songguomusic.app.data.prefs.decodeSeenOnboardingScenes
import com.songguomusic.app.data.prefs.encodeSeenOnboardingScenes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingGuideTest {
    @Test
    fun allScenesAndStepsHaveUniqueIdsAndValidFallbackBounds() {
        val sceneIds = OnboardingScene.entries.map(OnboardingScene::id)
        assertEquals(sceneIds.size, sceneIds.toSet().size)
        val stepIds = OnboardingScene.entries.flatMap { it.steps }.map(OnboardingStep::id)
        assertEquals(stepIds.size, stepIds.toSet().size)
        OnboardingScene.entries.forEach { scene ->
            assertTrue(scene.sceneLabel.isNotBlank())
            assertTrue(scene.steps.isNotEmpty())
            scene.steps.forEach { step ->
                assertTrue(step.title.isNotBlank() && step.detail.isNotBlank())
                assertTrue("Step ${step.id} should bind a live anchorKey", !step.anchorKey.isNullOrBlank())
                assertTrue(step.fallbackLeftF < step.fallbackRightF)
                assertTrue(step.fallbackTopF < step.fallbackBottomF)
            }
        }
        assertEquals(2, OnboardingScene.HOME.steps.size)
        assertEquals(1, OnboardingScene.ACCOUNT.steps.size)
        assertEquals(1, OnboardingScene.ACCOUNT_EXPANDED.steps.size)
        assertEquals(4, OnboardingScene.PLAYLIST.steps.size)
        assertEquals(3, OnboardingScene.PLAYER.steps.size)
    }

    @Test
    fun encodeDecodeRoundTripAndSkipAllBehavior() {
        val encoded = encodeSeenOnboardingScenes(setOf(OnboardingScene.HOME.id, OnboardingScene.PLAYER.id))
        val decoded = decodeSeenOnboardingScenes(encoded)
        assertTrue(OnboardingScene.isSeen(decoded, OnboardingScene.HOME))
        assertTrue(OnboardingScene.isSeen(decoded, OnboardingScene.PLAYER))
        assertFalse(OnboardingScene.isSeen(decoded, OnboardingScene.ARCHIVE))

        val skipped = decodeSeenOnboardingScenes(ONBOARDING_SKIP_ALL_TOKEN)
        assertTrue(OnboardingScene.entries.all { OnboardingScene.isSeen(skipped, it) })
    }
}
