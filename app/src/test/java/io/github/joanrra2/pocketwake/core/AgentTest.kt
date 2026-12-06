package io.github.joanrra2.pocketwake.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTest {
    @Test fun `topics sit next to the board's and keep the name's case`() {
        assertEquals("sinkhole/pc/OFFICE-PC/set", AgentTopics.setTopic("sinkhole", "OFFICE-PC"))
        assertEquals("sinkhole/pc/+/agent", AgentTopics.agentFilter("sinkhole"))
        assertEquals("OFFICE-PC", AgentTopics.nameFromAgentTopic("sinkhole", "sinkhole/pc/OFFICE-PC/agent"))
        assertEquals("nas", AgentTopics.nameFromRemoteTopic("home/sinkhole", "home/sinkhole/pc/nas/remote"))
        assertNull(AgentTopics.nameFromAgentTopic("sinkhole", "sinkhole/pc/PC/remote"))
        assertNull(AgentTopics.nameFromAgentTopic("sinkhole", "sinkhole/pc//agent"))
        assertNull(AgentTopics.nameFromAgentTopic("sinkhole", "sinkhole/pc/a/b/agent"))
        assertNull(AgentTopics.nameFromAgentTopic("sinkhole", "sinkhole/wol/PC/agent"))
    }

    @Test fun `payloads`() {
        assertEquals(AgentPresence.SHUTTING_DOWN, AgentTopics.parsePresence(" Shutting Down "))
        assertNull(AgentTopics.parsePresence(""))
        assertNull(AgentTopics.parsePresence("rebooting"))
        assertEquals(RemoteService.STOPPED, AgentTopics.parseRemote("stopped"))
        assertNull(AgentTopics.parseRemote("1"))
        assertEquals("remote on", AgentCommand.REMOTE_ON.payload)
    }

    @Test fun `open asks the agent first only when the service is off on demand`() {
        assertTrue(AgentInfo(AgentPresence.ONLINE, RemoteService.STOPPED).needsRemoteOn)
        assertFalse(AgentInfo(AgentPresence.ONLINE, RemoteService.RUNNING).needsRemoteOn)
        assertFalse(AgentInfo(AgentPresence.SLEEPING, RemoteService.STOPPED).needsRemoteOn)
        assertFalse(AgentInfo(AgentPresence.ONLINE, RemoteService.MISSING).needsRemoteOn)
        assertFalse(AgentInfo().needsRemoteOn)
    }

    @Test fun `card line`() {
        assertEquals("Agent online · RustDesk running", AgentTopics.describe(AgentInfo(AgentPresence.ONLINE, RemoteService.RUNNING), "RustDesk"))
        assertEquals("Agent online · AnyDesk off until you open it", AgentTopics.describe(AgentInfo(AgentPresence.ONLINE, RemoteService.STOPPED), "AnyDesk"))
        assertEquals("Asleep (agent)", AgentTopics.describe(AgentInfo(AgentPresence.SLEEPING, RemoteService.RUNNING), "RustDesk"))
        assertEquals("Agent offline", AgentTopics.describe(AgentInfo(AgentPresence.OFFLINE), "RustDesk"))
    }
}
