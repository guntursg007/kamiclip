package com.kamiclip.kaminarich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Progress must be honest: each stage owns a slice of 0-100 according to its
 * real cost, and the number never moves backwards when a new stage starts.
 */
class ProgressPlanTest {

    private fun plan() = ProgressPlan(
        listOf(
            ProgressPlan.Stage("timeline", 8.0),
            ProgressPlan.Stage("chapters", 10.0),
            ProgressPlan.Stage("discovery", 34.0),
            ProgressPlan.Stage("boundaries", 30.0),
            ProgressPlan.Stage("qc", 14.0),
            ProgressPlan.Stage("select", 4.0)
        )
    )

    @Test
    fun stagesStartWhereThePreviousStageEnds() {
        val p = plan()
        assertEquals(0, p.stage("timeline"))
        assertEquals(8, p.stage("chapters"))
        assertEquals(18, p.stage("discovery"))
        assertEquals(52, p.stage("boundaries"))
        assertEquals(82, p.stage("qc"))
        assertEquals(96, p.stage("select"))
    }

    @Test
    fun fractionInsideAStageMapsIntoItsSlice() {
        val p = plan()
        p.stage("discovery")
        // discovery owns 18..52, so half of it is 18 + 17.
        assertEquals(35, p.at(0.5))
        assertEquals(52, p.at(1.0))
    }

    @Test
    fun progressNeverGoesBackwards() {
        val p = plan()
        p.stage("discovery")
        val high = p.at(0.9)
        val low = p.at(0.1)
        assertEquals(high, low)
    }

    @Test
    fun startingALaterStageDoesNotRewind() {
        val p = plan()
        p.stage("discovery")
        p.at(1.0)
        val afterStage = p.stage("boundaries")
        assertTrue(afterStage >= 52)
    }

    @Test
    fun doneIsAlwaysOneHundred() {
        val p = plan()
        assertEquals(100, p.done())
    }

    @Test
    fun outOfRangeFractionsAreClamped() {
        val p = plan()
        p.stage("timeline")
        assertEquals(0, p.at(-5.0))
        assertEquals(8, p.at(99.0))
    }
}
