package io.github.joanrra2.pocketwake.core

/**
 * The optional Pocket Wake agent on a PC (`agent/` in this repository), named after the
 * PC on the board:
 *
 *   <prefix>/pc/<name>/set      app → agent: sleep, shutdown, remote on, remote off
 *   <prefix>/pc/<name>/agent    online / sleeping / shutting down / offline (retained, last will)
 *   <prefix>/pc/<name>/remote   running / stopped / missing (retained): the remote-desktop service
 */
enum class AgentPresence { ONLINE, SLEEPING, SHUTTING_DOWN, OFFLINE }

enum class RemoteService { RUNNING, STOPPED, MISSING }

enum class AgentCommand(val payload: String) {
    SLEEP("sleep"), SHUTDOWN("shutdown"), REMOTE_ON("remote on"), REMOTE_OFF("remote off"),
}

/** What the agent last said; either part is null until its retained message arrives. */
data class AgentInfo(val presence: AgentPresence? = null, val remote: RemoteService? = null) {
    val online: Boolean get() = presence == AgentPresence.ONLINE

    /** "On demand": the service is off until asked for, so Open asks the agent first. */
    val needsRemoteOn: Boolean get() = online && remote == RemoteService.STOPPED
}

object AgentTopics {
    fun setTopic(prefix: String, name: String) = "$prefix/pc/$name/set"
    fun agentFilter(prefix: String) = "$prefix/pc/+/agent"
    fun remoteFilter(prefix: String) = "$prefix/pc/+/remote"
    fun agentTopic(prefix: String, name: String) = "$prefix/pc/$name/agent"
    fun remoteTopic(prefix: String, name: String) = "$prefix/pc/$name/remote"

    fun nameFromAgentTopic(prefix: String, topic: String): String? = nameFrom(prefix, topic, "/agent")
    fun nameFromRemoteTopic(prefix: String, topic: String): String? = nameFrom(prefix, topic, "/remote")

    private fun nameFrom(prefix: String, topic: String, tail: String): String? {
        val head = "$prefix/pc/"
        if (!topic.startsWith(head) || !topic.endsWith(tail) || topic.length <= head.length + tail.length) return null
        return topic.substring(head.length, topic.length - tail.length).takeIf { '/' !in it }
    }

    /** Null for an empty (cleared) or unknown payload. */
    fun parsePresence(payload: String): AgentPresence? = when (payload.trim().lowercase()) {
        "online" -> AgentPresence.ONLINE
        "sleeping" -> AgentPresence.SLEEPING
        "shutting down" -> AgentPresence.SHUTTING_DOWN
        "offline" -> AgentPresence.OFFLINE
        else -> null
    }

    fun parseRemote(payload: String): RemoteService? = when (payload.trim().lowercase()) {
        "running" -> RemoteService.RUNNING
        "stopped" -> RemoteService.STOPPED
        "missing" -> RemoteService.MISSING
        else -> null
    }

    /** "Agent online · RustDesk running", for the PC's card. */
    fun describe(info: AgentInfo, app: String): String {
        val agent = when (info.presence) {
            AgentPresence.ONLINE -> "Agent online"
            AgentPresence.SLEEPING -> "Asleep (agent)"
            AgentPresence.SHUTTING_DOWN -> "Shut down (agent)"
            AgentPresence.OFFLINE, null -> "Agent offline"
        }
        if (!info.online) return agent
        val service = when (info.remote) {
            RemoteService.RUNNING -> " · $app running"
            RemoteService.STOPPED -> " · $app off until you open it"
            RemoteService.MISSING -> " · $app service not found"
            null -> ""
        }
        return agent + service
    }
}
