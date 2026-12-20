package com.visionaid.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SonarFeedbackTest {
    private val sonar = SonarFeedbackController(SonarSettings(3000L, 260f, 420f, 1150f, 1050L, 240L, .18f))

    @Test
    fun centeredTargetIsHigherAndFasterWhileVibrationDependsOnArea() {
        val edge = sonar.map(SonarTarget(.5f, .5f, .04f))
        val center = sonar.map(SonarTarget(0f, 0f, .04f))
        val closer = sonar.map(SonarTarget(0f, 0f, .18f))
        assertEquals(420f, edge.frequencyHz, 1e-5f)
        assertEquals(1050L, edge.intervalMs)
        assertEquals(1150f, center.frequencyHz, 1e-5f)
        assertEquals(240L, center.intervalMs)
        assertEquals(edge.vibration, center.vibration, 1e-5f)
        assertTrue(closer.vibration > center.vibration)
    }

    @Test
    fun scanPulsesEveryThreeSecondsAndLockChangesAudibleState() {
        val first = sonar.tick(1000L, null)!!
        assertEquals(260f, first.frequencyHz, 1e-5f)
        assertEquals(0f, first.vibration, 0f)
        assertNull(sonar.tick(3999L, null))
        assertEquals(first, sonar.tick(4000L, null))
        val target = SonarTarget(0f, 0f, .10f)
        assertEquals(sonar.map(target), sonar.tick(4100L, target))
        assertNull(sonar.tick(4339L, target))
        assertEquals(sonar.map(target), sonar.tick(4340L, target))
        assertEquals(first, sonar.tick(4350L, null))
    }
}
