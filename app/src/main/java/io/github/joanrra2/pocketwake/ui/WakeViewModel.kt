package io.github.joanrra2.pocketwake.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import io.github.joanrra2.pocketwake.core.BoardStats
import io.github.joanrra2.pocketwake.core.Blocking
import io.github.joanrra2.pocketwake.core.BoardResult
import io.github.joanrra2.pocketwake.core.HostBook
import io.github.joanrra2.pocketwake.core.LastWake
import io.github.joanrra2.pocketwake.core.NewDevice
import io.github.joanrra2.pocketwake.core.Presence
import io.github.joanrra2.pocketwake.core.Profile
import io.github.joanrra2.pocketwake.core.AgentCommand
import io.github.joanrra2.pocketwake.core.AgentInfo
import io.github.joanrra2.pocketwake.core.AgentTopics
import io.github.joanrra2.pocketwake.core.RemoteAccess
import io.github.joanrra2.pocketwake.core.RemoteService
import io.github.joanrra2.pocketwake.core.Topics
import io.github.joanrra2.pocketwake.core.WakeHistory
import io.github.joanrra2.pocketwake.core.WakeStatus
import io.github.joanrra2.pocketwake.data.SettingsRepository
import io.github.joanrra2.pocketwake.mqtt.BrokerSession
import io.github.joanrra2.pocketwake.mqtt.Connection
import io.github.joanrra2.pocketwake.mqtt.ConnectionTest
import io.github.joanrra2.pocketwake.mqtt.Message
import io.github.joanrra2.pocketwake.mqtt.TestReport
import io.github.joanrra2.pocketwake.shortcut.WakeShortcuts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Retained `<prefix>/status` of the board. */
data class BoardState(val presence: Presence = Presence.UNKNOWN, val since: Long? = null)

data class UiState(
    val profile: Profile = Profile(),
    val passwordLost: Boolean = false,
    /** Saved by an older version with TLS off; see [SettingsRepository.savedWithoutTls]. */
    val savedWithoutTls: Boolean = false,
    val connection: Connection = Connection.Idle,
    val board: BoardState = BoardState(),
    val book: HostBook = HostBook(),
    val lastMessageAt: Long? = null,
    val now: Long = System.currentTimeMillis(),
    val testing: Boolean = false,
    val testReport: TestReport? = null,
    /** `<prefix>/blocking`, unknown until the board's retained state arrives. */
    val blocking: Blocking = Blocking(),
    /** Last `<prefix>/stats` (every 60 s). */
    val stats: BoardStats? = null,
    /** A PC to wake as soon as the broker connects (from a shortcut or another app). */
    val queuedWake: String? = null,
    /** Remote-desktop access per PC name, saved on this phone only. */
    val remote: Map<String, RemoteAccess> = emptyMap(),
    /** What each PC's agent last said, by PC name (only PCs running the agent). */
    val agents: Map<String, AgentInfo> = emptyMap(),
    /** Devices the board saw join the network while the app was open, newest first (firmware 0.8+). */
    val newDevices: List<NewDevice> = emptyList(),
    /** Last wakes per PC name, newest first, kept on this phone (see [WakeHistory]). */
    val history: Map<String, List<LastWake>> = emptyMap(),
)

/**
 * Owns the MQTT session. Connects when the app comes to the foreground and disconnects
 * when it leaves (ProcessLifecycleOwner, so rotation doesn't reconnect). No background work.
 */
class WakeViewModel(app: Application) : AndroidViewModel(app), DefaultLifecycleObserver {

    private val repo = SettingsRepository(app)
    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private var session: BrokerSession? = null
    private var sessionJob: Job? = null
    private var tickJob: Job? = null
    private var queuedJob: Job? = null
    private var sweepJob: Job? = null
    private var foreground = false
    val shortcutToken: String get() = repo.shortcutToken()

    init {
        val profile = repo.loadProfile()
        val lastWakes = repo.loadLastWakes()
        val book = HostBook().withManual(repo.loadManualHosts()).withLastWakes(lastWakes)
        // Also brings in the last wake saved by versions without a history.
        val history = WakeHistory.record(repo.loadWakeHistory(), lastWakes)
        _ui.value = UiState(
            history = history,
            profile = profile,
            passwordLost = repo.passwordLost(),
            savedWithoutTls = repo.savedWithoutTls(),
            book = book,
            remote = repo.loadRemote(),
        )
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        foreground = true
        connect()
        startTicker()
    }

    override fun onStop(owner: LifecycleOwner) {
        foreground = false
        disconnect()
        tickJob?.cancel()
        persistLastWakes()
    }

    override fun onCleared() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(this)
        disconnect()
    }

    // --- connection -------------------------------------------------------------------

    private fun connect() {
        disconnect()
        val profile = _ui.value.profile
        if (!profile.isConfigured) return
        val prefix = profile.prefix
        val s = BrokerSession(
            profile = profile,
            clientId = repo.clientId(),
            filters = Topics.filters(prefix),
            onMessage = { onMessage(prefix, it) },
            onConnected = { onBrokerConnected() },
        )
        session = s
        sessionJob = viewModelScope.launch {
            s.state.collect { c -> _ui.update { it.copy(connection = c) } }
        }
        s.start()
    }

    /**
     * Runs on the client's thread on every (re)connect, before subscribing. PCs deleted on
     * the broker while the app was away send nothing, so after [SWEEP_AFTER_CONNECT_MS] the
     * ones the retained messages didn't bring back are dropped.
     */
    private fun onBrokerConnected() {
        _ui.update { it.copy(book = it.book.onConnected()) }
        val s = session
        sweepJob?.cancel()
        sweepJob = viewModelScope.launch {
            delay(SWEEP_AFTER_CONNECT_MS)
            // Lost the connection meanwhile: the next connect starts over.
            if (s != null && s === session && s.state.value is Connection.Connected) {
                _ui.update { it.copy(book = it.book.dropUnseen()) }
            }
        }
    }

    private fun disconnect() {
        sweepJob?.cancel()
        sweepJob = null
        sessionJob?.cancel()
        sessionJob = null
        session?.let { s -> viewModelScope.launch(Dispatchers.IO) { runCatching { s.stop() } } }
        session = null
        _ui.update { it.copy(connection = Connection.Idle) }
    }

    /** Manual retry after a fatal error (e.g. the password was fixed on the broker side). */
    fun retry() {
        if (foreground) connect()
    }

    private fun onMessage(prefix: String, m: Message) {
        val now = System.currentTimeMillis()
        when (m.topic) {
            Topics.blockingTopic(prefix) -> {
                val on = Blocking.parse(m.payload) ?: return
                _ui.update { it.copy(blocking = it.blocking.onReported(on), lastMessageAt = now) }
                return
            }
            Topics.statsTopic(prefix) -> {
                val stats = BoardStats.parse(m.payload, now) ?: return
                _ui.update { it.copy(stats = stats, lastMessageAt = now) }
                return
            }
            Topics.newDeviceTopic(prefix) -> {
                // Not retained, so only devices that join while the app is connected.
                val d = NewDevice.parse(m.payload, now) ?: return
                _ui.update { it.copy(newDevices = NewDevice.add(it.newDevices, d), lastMessageAt = now) }
                return
            }
        }
        AgentTopics.nameFromAgentTopic(prefix, m.topic)?.let { name ->
            val presence = AgentTopics.parsePresence(m.payload)
            _ui.update { s ->
                val agents = if (presence == null) s.agents - name
                else s.agents + (name to (s.agents[name] ?: AgentInfo()).copy(presence = presence))
                s.copy(agents = agents, lastMessageAt = now)
            }
            return
        }
        AgentTopics.nameFromRemoteTopic(prefix, m.topic)?.let { name ->
            val service = AgentTopics.parseRemote(m.payload)
            _ui.update { s -> s.copy(agents = s.agents + (name to (s.agents[name] ?: AgentInfo()).copy(remote = service)), lastMessageAt = now) }
            return
        }
        Topics.hostFromResultTopic(prefix, m.topic)?.let { name ->
            val result = BoardResult.parse(m.payload)
            if (result == null) {
                _ui.update { it.copy(book = it.book.onResultCleared(name), lastMessageAt = now) }
                return
            }
            _ui.update { it.copy(book = it.book.onResult(name, result, now, live = !m.retained).seen(name), lastMessageAt = now) }
            if (result != BoardResult.Waking) persistLastWakes()
            return
        }
        val presence = Topics.parsePresence(m.payload) ?: return
        if (m.topic == Topics.statusTopic(prefix)) {
            _ui.update { s ->
                val p = if (presence == Presence.CLEARED) Presence.UNKNOWN else presence
                val since = when {
                    s.board.presence == p -> s.board.since
                    !m.retained -> now
                    else -> null
                }
                s.copy(board = BoardState(p, since), lastMessageAt = now)
            }
            return
        }
        val name = Topics.hostFromStateTopic(prefix, m.topic) ?: return
        _ui.update {
            val book = it.book.onState(name, presence, now, live = !m.retained)
            it.copy(book = if (presence == Presence.CLEARED) book else book.seen(name), lastMessageAt = now)
        }
    }

    // --- wake -------------------------------------------------------------------------

    fun wake(name: String) {
        val s = session ?: return
        val prefix = _ui.value.profile.prefix
        _ui.update { it.copy(book = it.book.onWakeRequested(name, System.currentTimeMillis())) }
        // The board only watches this PC: publishing would do nothing.
        if (_ui.value.book[name]?.wake is WakeStatus.WatchOnly) return
        WakeShortcuts.onWoken(getApplication(), name, repo.shortcutToken())
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { s.publish(Topics.setTopic(prefix, name), "1") }
                _ui.update { it.copy(book = it.book.onWakePublished(name, System.currentTimeMillis())) }
            } catch (t: Throwable) {
                val reason = if (t is IllegalStateException) t.message ?: "Not connected" else "The broker didn't accept the request"
                _ui.update { it.copy(book = it.book.onWakeFailed(name, reason, System.currentTimeMillis())) }
            }
            persistLastWakes()
        }
    }

    fun dismissWake(name: String) = _ui.update { it.copy(book = it.book.dismissWake(name)) }

    /**
     * Stops the board waiting for [name]. Only offered once the board said "waking": older
     * firmware treats any payload on the set topic, "cancel" included, as another wake.
     */
    fun cancelWake(name: String) {
        val s = session ?: return
        val w = _ui.value.book[name]?.wake as? WakeStatus.Waiting ?: return
        if (!w.canCancel) return
        val prefix = _ui.value.profile.prefix
        _ui.update { it.copy(book = it.book.onCancelRequested(name, System.currentTimeMillis())) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { s.publish(Topics.setTopic(prefix, name), "cancel") }
            } catch (_: Throwable) {
                _ui.update { it.copy(book = it.book.onCancelFailed(name)) }
            }
        }
    }

    /**
     * Wakes [name] once connected (the app was just opened from a shortcut). Waits briefly
     * for the retained PC states, so a PC the board reports isn't mistaken for an unknown one.
     */
    fun wakeWhenReady(name: String) {
        queuedJob?.cancel()
        _ui.update { it.copy(queuedWake = name) }
        queuedJob = viewModelScope.launch {
            val c = withTimeoutOrNull(QUEUE_TIMEOUT_MS) {
                ui.first { it.connection is Connection.Connected || it.connection is Connection.Failed }.connection
            }
            if (c !is Connection.Connected) {
                val now = System.currentTimeMillis()
                val reason = (c as? Connection.Failed)?.reason ?: "Couldn't connect to the broker in time"
                _ui.update { it.copy(queuedWake = null, book = it.book.onWakeRequested(name, now).onWakeFailed(name, reason, now)) }
                return@launch
            }
            withTimeoutOrNull(STATES_WAIT_MS) { ui.first { it.book[name]?.reportsState == true } }
            _ui.update { it.copy(queuedWake = null) }
            wake(name)
        }
    }

    fun cancelQueuedWake() {
        queuedJob?.cancel()
        _ui.update { it.copy(queuedWake = null) }
    }

    /** Asks the launcher for a "Wake <name>" home-screen icon. False when it can't. */
    fun pinShortcut(name: String): Boolean = WakeShortcuts.pin(getApplication(), name, repo.shortcutToken())

    // --- ad blocking ------------------------------------------------------------------

    fun setBlocking(on: Boolean) {
        val s = session ?: return
        val topic = Topics.blockingSetTopic(_ui.value.profile.prefix)
        _ui.update { it.copy(blocking = it.blocking.onRequested(on, System.currentTimeMillis())) }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { s.publish(topic, if (on) "ON" else "OFF") }
            } catch (t: Throwable) {
                val reason = if (t is IllegalStateException) t.message ?: "Not connected" else "The broker didn't accept the request"
                _ui.update { it.copy(blocking = it.blocking.onFailed(reason)) }
            }
        }
    }

    private fun startTicker() {
        tickJob?.cancel()
        tickJob = viewModelScope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                var timedOut = false
                _ui.update { s ->
                    val book = s.book.onTick(now)
                    timedOut = book !== s.book
                    s.copy(book = book, now = now, blocking = s.blocking.onTick(now, Topics.blockingSetTopic(s.profile.prefix)))
                }
                if (timedOut) persistLastWakes()
                val busy = _ui.value.book.anyBusy || _ui.value.blocking.pending
                delay(if (busy) 1_000 else 15_000)
            }
        }
    }

    private fun persistLastWakes() {
        val map = _ui.value.book.lastWakes()
        val before = _ui.value.history
        val history = WakeHistory.record(before, map)
        if (history !== before) _ui.update { it.copy(history = WakeHistory.record(it.history, map)) }
        viewModelScope.launch(Dispatchers.IO) {
            repo.saveLastWakes(map)
            if (history !== before) repo.saveWakeHistory(history)
        }
    }

    /** Hides the new-device alerts until the next one arrives. */
    fun clearNewDevices() = _ui.update { it.copy(newDevices = emptyList()) }

    // --- hosts ------------------------------------------------------------------------

    fun addHost(name: String) {
        _ui.update { it.copy(book = it.book.addManual(name)) }
        saveManual()
    }

    fun removeHost(name: String) {
        _ui.update { it.copy(book = it.book.removeManual(name)) }
        saveManual()
    }

    /**
     * Forgets a PC the board no longer has: deletes the retained state and result the board
     * left for [name] on the broker, so it
     * stops appearing here and everywhere else. Boards from firmware 0.6.1 delete them when a
     * PC is removed; older ones, or a board that was off the broker then, leave them behind.
     * A PC the board still has comes back the next time the board reports it.
     *
     * Confirmed by the empty state coming back from the broker, since a refused publish is
     * still acknowledged (see [BrokerSession.clearRetained]). Returns the message to show.
     */
    suspend fun forgetHost(name: String): String {
        val s = session ?: return "Not connected to the broker"
        val prefix = _ui.value.profile.prefix
        try {
            withContext(Dispatchers.IO) {
                // Result first: a "watch only" result left behind on its own would bring the
                // card back on the next connect.
                s.clearRetained(Topics.resultTopic(prefix, name))
                s.clearRetained(Topics.stateTopic(prefix, name))
            }
        } catch (t: Throwable) {
            return if (t is IllegalStateException) t.message ?: "Not connected" else "The broker didn't accept the request"
        }
        val gone = withTimeoutOrNull(FORGET_CONFIRM_MS) { ui.first { !it.book.fromBoard(name) } }
        return if (gone != null) {
            "Forgot $name"
        } else {
            "The broker kept $name. The phone login may not be allowed to publish to " +
                "${Topics.stateTopic(prefix, "+")} (see the setup guide, step 2.5)."
        }
    }

    /** Saves (null: removes) how to open a remote session to [name]. */
    fun setRemote(name: String, access: RemoteAccess?) {
        _ui.update { it.copy(remote = if (access == null) it.remote - name else it.remote + (name to access)) }
        val map = _ui.value.remote
        viewModelScope.launch(Dispatchers.IO) { repo.saveRemote(map) }
    }

    // --- PC agent ---------------------------------------------------------------------

    /** Sends [cmd] to [name]'s agent. Returns the message to show. */
    suspend fun sendToAgent(name: String, cmd: AgentCommand): String {
        val s = session ?: return "Not connected to the broker"
        return try {
            withContext(Dispatchers.IO) { s.publish(AgentTopics.setTopic(_ui.value.profile.prefix, name), cmd.payload) }
            when (cmd) {
                AgentCommand.SLEEP -> "Asked $name to sleep"
                AgentCommand.SHUTDOWN -> "Asked $name to shut down"
                AgentCommand.REMOTE_ON -> "Starting remote desktop on $name"
                AgentCommand.REMOTE_OFF -> "Stopping remote desktop on $name"
            }
        } catch (t: Throwable) {
            if (t is IllegalStateException) t.message ?: "Not connected" else "The broker didn't accept the request"
        }
    }

    /**
     * Before opening a remote session: when [name]'s agent keeps the remote-desktop service
     * off until asked ("on demand"), asks for it and waits until it runs. Returns null when
     * the session can be opened, or the message to show.
     */
    suspend fun prepareRemote(name: String): String? {
        if (_ui.value.agents[name]?.needsRemoteOn != true) return null
        val s = session ?: return "Not connected to the broker"
        try {
            withContext(Dispatchers.IO) { s.publish(AgentTopics.setTopic(_ui.value.profile.prefix, name), AgentCommand.REMOTE_ON.payload) }
        } catch (t: Throwable) {
            return if (t is IllegalStateException) t.message ?: "Not connected" else "The broker didn't accept the request"
        }
        val running = withTimeoutOrNull(REMOTE_ON_WAIT_MS) { ui.first { it.agents[name]?.remote == RemoteService.RUNNING } }
        return if (running != null) null else "$name didn't start its remote-desktop service. Check the agent's log on the PC."
    }

    private fun saveManual() {
        val names = _ui.value.book.hosts.values.filter { it.manual }.map { it.name }
        viewModelScope.launch(Dispatchers.IO) { repo.saveManualHosts(names) }
    }

    // --- settings ---------------------------------------------------------------------

    fun saveProfile(p: Profile) {
        val n = p.normalized()
        val old = _ui.value.profile
        repo.saveProfile(n)
        val brokerChanged = old.host != n.host || old.port != n.port || old.prefix != n.prefix
        if (brokerChanged) WakeShortcuts.clearRecent(getApplication())
        _ui.update {
            it.copy(
                profile = n,
                passwordLost = false,
                savedWithoutTls = false,
                book = if (brokerChanged) it.book.forgetDiscovered() else it.book,
                board = if (brokerChanged) BoardState() else it.board,
                agents = if (brokerChanged) emptyMap() else it.agents,
                blocking = if (brokerChanged) Blocking() else it.blocking,
                stats = if (brokerChanged) null else it.stats,
                newDevices = if (brokerChanged) emptyList() else it.newDevices,
                testReport = null,
            )
        }
        if (foreground) connect()
    }

    fun testConnection(p: Profile) {
        if (_ui.value.testing) return
        _ui.update { it.copy(testing = true, testReport = null) }
        viewModelScope.launch {
            val report = ConnectionTest.run(p, repo.clientId())
            _ui.update { it.copy(testing = false, testReport = report) }
        }
    }

    fun clearTestReport() = _ui.update { it.copy(testReport = null) }

    private companion object {
        const val QUEUE_TIMEOUT_MS = 30_000L
        const val STATES_WAIT_MS = 2_500L
        const val FORGET_CONFIRM_MS = 5_000L
        const val REMOTE_ON_WAIT_MS = 40_000L
        const val SWEEP_AFTER_CONNECT_MS = 5_000L
    }
}
