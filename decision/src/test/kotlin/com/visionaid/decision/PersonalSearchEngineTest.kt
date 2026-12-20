package com.visionaid.decision

import com.visionaid.perception.BoundingBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalSearchEngineTest {
    @Test
    fun matcherAveragesTheBestTwoInAnyOrder() {
        val templates = listOf(floatArrayOf(-1f, 0f), floatArrayOf(.6f, .8f),
            floatArrayOf(1f, 0f), floatArrayOf(0f, 1f))
        assertEquals(.8f, PersonalItemMatcher(templates).score(floatArrayOf(1f, 0f)), 1e-6f)
        assertEquals(.8f, PersonalItemMatcher(templates.reversed()).score(floatArrayOf(1f, 0f)), 1e-6f)
    }

    @Test
    fun overlappingHitsLockAndSingleMissIsOnlyAVisualHold() {
        val engine = PersonalSearchEngine(.72f, 2, 1, .30f)
        val left = match(.10f, .84f)
        val near = match(.12f, .72f)
        assertNull(engine.update(left))
        assertEquals(PersonalLock(near, true), engine.update(near))
        assertEquals(PersonalLock(near, false), engine.update(match(.13f, .719f)))
        assertNull(engine.update(null))
        assertNull(engine.update(left))
        assertTrue(engine.update(near)!!.fresh)
        engine.reset()
        assertNull(engine.update(null))
    }

    @Test
    fun displacedOrInvalidCandidatesDoNotAcquireOnOneFrame() {
        val engine = PersonalSearchEngine(.72f, 2, 1, .30f)
        val right = match(.65f, .95f)
        assertNull(engine.update(match(.10f, .90f)))
        assertNull(engine.update(right))
        assertNull(engine.update(match(.64f, Float.NaN)))
        assertNull(engine.update(right))
        assertTrue(engine.update(right)!!.fresh)
        assertNull(engine.update(match(.10f, .90f)))
    }

    @Test
    fun budgetUsesFullWindowAndRecoversWithHysteresis() {
        val budget = PersonalFrameBudget(7, 3, 5, 140f, 105f)
        repeat(4) { budget.record(150f) }
        budget.record(Float.NaN)
        assertEquals(7, budget.limit)
        budget.record(150f)
        assertEquals(3, budget.limit)
        repeat(5) { budget.record(112f) }
        assertEquals(3, budget.limit)
        repeat(5) { budget.record(85f) }
        assertEquals(7, budget.limit)
    }

    @Test
    fun switchingModesInvalidatesLateResultsInBothDirections() {
        val gate = AssistModeGate()
        val oldObstacle = gate.current
        val search = gate.enter(AssistMode.PERSONAL_ITEM_SEARCH)
        assertFalse(gate.isCurrent(oldObstacle))
        assertTrue(gate.isCurrent(search))
        val enrollment = gate.enter(AssistMode.PERSONAL_ITEM_SEARCH)
        assertFalse(gate.isCurrent(search))
        val newObstacle = gate.enter(AssistMode.OBSTACLE_ASSIST)
        assertFalse(gate.isCurrent(enrollment))
        assertFalse(gate.isCurrent(oldObstacle))
        assertTrue(gate.isCurrent(newObstacle))
    }

    @Test
    fun poseHintsHandleMissingSensorsAndPrioritizeFastRotation() {
        val evaluator = PersonalPoseEvaluator(.95f, 52f)
        assertNull(evaluator.hint(null, Float.NaN))
        assertNull(evaluator.hint(.4f, 25f))
        assertEquals(PersonalPoseHint.LEVEL_PHONE, evaluator.hint(.4f, -63f))
        assertEquals(PersonalPoseHint.MOVE_SLOWER, evaluator.hint(1.1f, -63f))
    }

    private fun match(x: Float, score: Float) = PersonalMatch(BoundingBox(x, .2f, x + .2f, .64f), score)
}
