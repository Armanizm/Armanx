package com.ayar.agent.goals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.5: a short goal that finishes in one session ends its cycle at once: sessions go back to 0 and the working
 * checkpoint is cleared. The self-test read only those and said "sessions 0 · checkpoint ✗" for a goal that was done.
 */
class GoalTally35Test {
    @Test fun oneSessionGoalStillShowsItsSessionAndCheckpoint() {
        val dir = createTempDir("goals35")
        try {
            val st = GoalStore(dir)
            val g = Goal("g1", "t", "d", state = GoalState.RUNNING, sessions = 0, cycle = 1)
            st.save(g)
            val ck = Checkpoint("g1", cycle = 1, session = 1, status = CheckpointStatus.DONE, progress = "OK written")
            // what GoalRunner.finish does when the cycle ends
            st.saveLastCheckpoint(ck); st.clearCheckpoint("g1")
            st.addResult("g1", GoalResult(1, 1000, 2000, GoalState.DONE, ck.progress, emptyList(), listOf("run-1"), g.sessions + 1))
            val done = g.copy(state = GoalState.DONE, sessions = 0)
            st.save(done)
            assertNull(st.checkpoint("g1"))
            val last = st.lastCheckpoint("g1")
            assertNotNull(last); assertEquals(CheckpointStatus.DONE, last!!.status); assertEquals("OK written", last.progress)
            val results = st.results("g1")
            assertEquals(1, GoalTally.sessions(done, results))
            assertNotNull(GoalTally.checkpoint(st.checkpoint("g1"), st.lastCheckpoint("g1")))
            assertTrue(GoalTally.ran(done, results, null, last))
            // a goal in the middle of a cycle reads its own counter
            assertEquals(2, GoalTally.sessions(done.copy(sessions = 2), results))
            // nothing ran yet
            assertEquals(0, GoalTally.sessions(Goal("g2", "t", "d"), emptyList()))
            st.delete("g1")
            assertNull(st.lastCheckpoint("g1"))
        } finally { dir.deleteRecursively() }
    }
}
