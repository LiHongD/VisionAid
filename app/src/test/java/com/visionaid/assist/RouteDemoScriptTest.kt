package com.visionaid.assist

import com.visionaid.assist.phone.route.RouteDemoScript
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteDemoScriptTest {
    @Test
    fun everySpokenRouteStepIsIdentifiedAsSimulation() {
        val steps = RouteDemoScript.steps
        assertTrue(steps.size > 1)
        assertTrue(steps.last().isFinal)
        for (step in steps) {
            assertTrue(step.phrase.startsWith("路线演示，模拟"))
            assertFalse(step.phrase.contains("请") || step.phrase.contains("安全"))
        }
        assertTrue(steps.any { it.phrase.contains("椅子") && it.phrase.contains("茶吧机") })
        assertTrue(steps.last().phrase.contains("前方能否通行未确认"))
        assertFalse(steps.any { it.phrase.contains("直行") || it.phrase.contains("右转") || it.phrase.contains("左转") })
    }
}
