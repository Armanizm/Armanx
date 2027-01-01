package com.ayar.agent.agent

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCheckpointStoreTest {
    @Test fun startedCallIsRecoveredAsUnknownAndNeverMarkedSafeToReplay() {
        val dir = Files.createTempDirectory("nova-checkpoints").toFile()
        val store = AgentCheckpointStore(dir)
        store.record(AgentToolCheckpoint("run-1", "chat-1", 2, "call-1", "delete_path",
            """{"path":"[redacted]"}""", AgentToolCheckpoint.State.STARTED))

        val pending = store.unresolved().single()
        assertEquals(AgentToolCheckpoint.State.UNKNOWN, pending.state)
        assertEquals("delete_path", pending.tool)
    }

    @Test fun succeededCallIsNotReturnedAsUnresolved() {
        val dir = Files.createTempDirectory("nova-checkpoints").toFile()
        val store = AgentCheckpointStore(dir)
        store.record(AgentToolCheckpoint("run-1", "chat-1", 1, "call-1", "list_dir", "{}",
            AgentToolCheckpoint.State.STARTED))
        store.record(AgentToolCheckpoint("run-1", "chat-1", 1, "call-1", "list_dir", "{}",
            AgentToolCheckpoint.State.SUCCEEDED, result = "ok"))
        assertTrue(store.unresolved().isEmpty())
    }

    @Test fun failedCallRemainsVisibleForReconciliation() {
        val dir = Files.createTempDirectory("nova-checkpoints").toFile()
        val store = AgentCheckpointStore(dir)
        store.record(AgentToolCheckpoint("run-1", "chat-1", 3, "call-3", "write_file", "{}",
            AgentToolCheckpoint.State.FAILED, result = "partial write"))
        assertEquals(AgentToolCheckpoint.State.FAILED, store.unresolved().single().state)
    }
}
