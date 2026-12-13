package io.github.joanrra2.pocketwake.mqtt

import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.datatypes.MqttQos
import io.github.joanrra2.pocketwake.core.BoardResult
import io.github.joanrra2.pocketwake.core.HostBook
import io.github.joanrra2.pocketwake.core.Presence
import io.github.joanrra2.pocketwake.core.Profile
import io.github.joanrra2.pocketwake.core.BoardStats
import io.github.joanrra2.pocketwake.core.NewDevice
import io.github.joanrra2.pocketwake.core.Topics
import io.github.joanrra2.pocketwake.core.WakeStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end test of the real MQTT code (HiveMQ client, TLS, topics, wake flow) against a
 * public test broker, with a second client playing the board. Opt-in, because it needs
 * the internet:  POCKETWAKE_IT=1 ./gradlew testDebugUnitTest --tests '*BrokerIntegrationTest*'
 *
 * Uses a random prefix and made-up host names; retained messages are cleared afterwards.
 */
class BrokerIntegrationTest {
    private val host = System.getenv("POCKETWAKE_IT_HOST") ?: "broker.emqx.io"
    private val prefix = "pocketwake-it-" + UUID.randomUUID().toString().take(8)
    private val pc = "DESKTOP-Test"

    @Before fun optIn() = assumeTrue(System.getenv("POCKETWAKE_IT") == "1")

    private fun profile(port: Int = 8883, h: String = host) =
        Profile(host = h, port = port, prefix = prefix)

    @Test fun `wake flow against a fake board over TLS`() = runBlocking {
        // Fake board: status online, PC offline, and wakes the PC 2 s after a set message.
        val board = MqttClient.builder().useMqttVersion3().identifier("$prefix-board")
            .serverHost(host).serverPort(8883).sslWithDefaultConfig().buildAsync()
        board.connect().await()
        suspend fun retain(topic: String, payload: String) = board.publishWith().topic(topic)
            .payload(payload.toByteArray()).qos(MqttQos.AT_LEAST_ONCE).retain(true).send().await()
        retain(Topics.statusTopic(prefix), "online")
        retain(Topics.stateTopic(prefix, pc), "offline")
        val setPayload = AtomicReference<String?>(null)
        board.subscribeWith().topicFilter("$prefix/wol/+/set").callback { m ->
            setPayload.set(String(m.payloadAsBytes))
            Thread {
                Thread.sleep(2000)
                board.publishWith().topic(Topics.stateTopic(prefix, pc)).payload("online".toByteArray())
                    .qos(MqttQos.AT_LEAST_ONCE).retain(true).send()
            }.start()
        }.send().await()

        try {
            // Connection test sees the board and the PC.
            val report = ConnectionTest.run(profile(), "$prefix-app", listenMillis = 2000)
            assertNull(report.error)
            assertEquals(Presence.ONLINE, report.board)
            assertEquals(mapOf(pc to Presence.OFFLINE), report.hosts)

            // Long-lived session drives the HostBook the way the ViewModel does.
            val book = AtomicReference(HostBook())
            val boardSeen = AtomicReference<Presence?>(null)
            val session = BrokerSession(
                profile = profile(),
                clientId = "$prefix-app",
                filters = listOf(Topics.statusTopic(prefix), Topics.stateFilter(prefix)),
                onMessage = { m ->
                    val p = Topics.parsePresence(m.payload) ?: return@BrokerSession
                    if (m.topic == Topics.statusTopic(prefix)) boardSeen.set(p)
                    Topics.hostFromStateTopic(prefix, m.topic)?.let { n ->
                        book.updateAndGet { it.onState(n, p, System.currentTimeMillis(), live = !m.retained) }
                    }
                },
            )
            session.start()
            withTimeout(20_000) { session.state.first { it is Connection.Connected } }
            withTimeout(10_000) { while (book.get()[pc] == null || boardSeen.get() == null) kotlinx.coroutines.delay(50) }
            assertEquals(Presence.OFFLINE, book.get()[pc]!!.presence)
            assertNull("retained state has no since", book.get()[pc]!!.presenceSince)

            book.updateAndGet { it.onWakeRequested(pc, System.currentTimeMillis()) }
            session.publish(Topics.setTopic(prefix, pc), "1")
            book.updateAndGet { it.onWakePublished(pc, System.currentTimeMillis()) }
            assertTrue(book.get()[pc]!!.wake is WakeStatus.Waiting)

            withTimeout(15_000) { while (book.get()[pc]!!.wake !is WakeStatus.Succeeded) kotlinx.coroutines.delay(50) }
            val ok = book.get()[pc]!!.wake as WakeStatus.Succeeded
            assertTrue("online after ${ok.seconds} s", ok.seconds in 1..10)
            assertEquals("1", setPayload.get())
            assertNotNull("live change has a since", book.get()[pc]!!.presenceSince)
            session.stop()
        } finally {
            // Clear retained messages so nothing is left on the public broker.
            retain(Topics.statusTopic(prefix), "")
            retain(Topics.stateTopic(prefix, pc), "")
            board.disconnect().await()
        }
    }

    @Test fun `forget deletes the retained state and result of a removed PC`() = runBlocking {
        // A PC removed on the board leaves its retained state and result behind.
        val gone = "zz-Gone"
        val board = MqttClient.builder().useMqttVersion3().identifier("$prefix-board2")
            .serverHost(host).serverPort(8883).sslWithDefaultConfig().buildAsync()
        board.connect().await()
        suspend fun retain(topic: String, payload: String) = board.publishWith().topic(topic)
            .payload(payload.toByteArray()).qos(MqttQos.AT_LEAST_ONCE).retain(true).send().await()
        retain(Topics.stateTopic(prefix, gone), "online")
        retain(Topics.resultTopic(prefix, gone), "watch only")
        board.disconnect().await()

        val book = AtomicReference(HostBook())
        val messageBeforeConnected = AtomicReference(false)
        val connectedCalls = java.util.concurrent.atomic.AtomicInteger()
        val session = BrokerSession(
            profile = profile(),
            clientId = "$prefix-forget",
            filters = listOf(Topics.stateFilter(prefix), Topics.resultFilter(prefix)),
            onConnected = { connectedCalls.incrementAndGet() },
            onMessage = { m ->
                if (connectedCalls.get() == 0) messageBeforeConnected.set(true)
                val now = System.currentTimeMillis()
                Topics.hostFromResultTopic(prefix, m.topic)?.let { n ->
                    val r = BoardResult.parse(m.payload)
                    book.updateAndGet { if (r == null) it.onResultCleared(n) else it.onResult(n, r, now, live = !m.retained) }
                    return@BrokerSession
                }
                val p = Topics.parsePresence(m.payload) ?: return@BrokerSession
                Topics.hostFromStateTopic(prefix, m.topic)?.let { n -> book.updateAndGet { it.onState(n, p, now, live = !m.retained) } }
            },
        )
        try {
            session.start()
            withTimeout(20_000) { session.state.first { it is Connection.Connected } }
            withTimeout(10_000) { while (book.get()[gone]?.let { it.reportsState && it.watchOnly } != true) kotlinx.coroutines.delay(50) }
            assertEquals(1, connectedCalls.get())
            assertTrue("onConnected runs before the retained messages", !messageBeforeConnected.get())

            // What WakeViewModel.forgetHost does: result first, then state, then wait for the echo.
            session.clearRetained(Topics.resultTopic(prefix, gone))
            session.clearRetained(Topics.stateTopic(prefix, gone))
            withTimeout(10_000) { while (book.get().fromBoard(gone)) kotlinx.coroutines.delay(50) }
            assertNull(book.get()[gone])
            session.stop()

            // A fresh connection gets nothing for it any more.
            val report = ConnectionTest.run(profile(), "$prefix-after", listenMillis = 2000)
            assertNull(report.error)
            assertEquals(emptyMap<String, Presence>(), report.hosts)
        } finally {
            session.stop()
        }
    }

    @Test fun `a PC deleted while the app was away is dropped after reconnecting`() = runBlocking {
        val kept = "Kept-PC"
        val gone = "zz-Deleted"
        val board = MqttClient.builder().useMqttVersion3().identifier("$prefix-board3")
            .serverHost(host).serverPort(8883).sslWithDefaultConfig().buildAsync()
        board.connect().await()
        suspend fun retain(topic: String, payload: String) = board.publishWith().topic(topic)
            .payload(payload.toByteArray()).qos(MqttQos.AT_LEAST_ONCE).retain(true).send().await()
        retain(Topics.stateTopic(prefix, kept), "online")
        retain(Topics.stateTopic(prefix, gone), "offline")

        // The ViewModel's wiring: onConnected starts the check, messages mark PCs as seen.
        val book = AtomicReference(HostBook())
        fun session(id: String) = BrokerSession(
            profile = profile(),
            clientId = "$prefix-$id",
            filters = listOf(Topics.stateFilter(prefix)),
            onConnected = { book.updateAndGet { it.onConnected() } },
            onMessage = { m ->
                val p = Topics.parsePresence(m.payload) ?: return@BrokerSession
                Topics.hostFromStateTopic(prefix, m.topic)?.let { n ->
                    book.updateAndGet {
                        val b = it.onState(n, p, System.currentTimeMillis(), live = !m.retained)
                        if (p == Presence.CLEARED) b else b.seen(n)
                    }
                }
            },
        )
        try {
            val first = session("away1")
            first.start()
            withTimeout(20_000) { first.state.first { it is Connection.Connected } }
            withTimeout(10_000) { while (book.get()[kept] == null || book.get()[gone] == null) kotlinx.coroutines.delay(50) }
            book.updateAndGet { it.dropUnseen() }
            assertEquals(setOf(kept, gone), book.get().hosts.keys)
            first.stop() // the app goes to the background

            retain(Topics.stateTopic(prefix, gone), "") // deleted meanwhile (Forget elsewhere)

            val second = session("away2") // back in the foreground
            second.start()
            withTimeout(20_000) { second.state.first { it is Connection.Connected } }
            kotlinx.coroutines.delay(3_000)
            assertEquals("still shown until the check ends", setOf(kept, gone), book.get().hosts.keys)
            assertEquals(setOf(kept), book.get().seenSinceConnect)
            book.updateAndGet { it.dropUnseen() }
            assertEquals(setOf(kept), book.get().hosts.keys)
            second.stop()
        } finally {
            retain(Topics.stateTopic(prefix, kept), "")
            retain(Topics.stateTopic(prefix, gone), "")
            board.disconnect().await()
        }
    }

    @Test fun `Internet monitor and new-device alerts reach the app (firmware 0_8)`() = runBlocking {
        val board = MqttClient.builder().useMqttVersion3().identifier("$prefix-board4")
            .serverHost(host).serverPort(8883).sslWithDefaultConfig().buildAsync()
        board.connect().await()
        suspend fun send(topic: String, payload: String) = board.publishWith().topic(topic)
            .payload(payload.toByteArray()).qos(MqttQos.AT_LEAST_ONCE).send().await()

        // Every filter the app subscribes to, as the ViewModel does.
        val stats = AtomicReference<BoardStats?>(null)
        val device = AtomicReference<NewDevice?>(null)
        val session = BrokerSession(
            profile = profile(),
            clientId = "$prefix-extras",
            filters = Topics.filters(prefix),
            onMessage = { m ->
                val now = System.currentTimeMillis()
                when (m.topic) {
                    Topics.statsTopic(prefix) -> stats.set(BoardStats.parse(m.payload, now))
                    Topics.newDeviceTopic(prefix) -> device.set(NewDevice.parse(m.payload, now))
                }
            },
        )
        try {
            session.start()
            withTimeout(20_000) { session.state.first { it is Connection.Connected } }
            kotlinx.coroutines.delay(500) // let the subscriptions settle
            send(Topics.statsTopic(prefix), """{"blocked":1,"allowed":3,"percent":25.0,"domains":10,"clients":2,"uptime":60,"restart":"power on","internet":"online","latency":18}""")
            send(Topics.newDeviceTopic(prefix), """{"ip":"192.168.1.77","mac":"aa:bb:cc:00:11:22","name":"test-phone"}""")
            withTimeout(10_000) { while (stats.get() == null || device.get() == null) kotlinx.coroutines.delay(50) }
            assertEquals(BoardStats.Internet.ONLINE, stats.get()!!.internet)
            assertEquals(18L, stats.get()!!.latency)
            assertEquals("test-phone (192.168.1.77)", device.get()!!.label)
        } finally {
            session.stop()
            board.disconnect().await()
        }
    }

    @Test fun `certificate for another name is rejected`() = runBlocking {
        // Connect by IP address: the certificate is valid but doesn't name the IP.
        val ip = java.net.InetAddress.getByName(host).hostAddress!!
        val r = ConnectionTest.run(profile(h = ip), "$prefix-ip", listenMillis = 0)
        assertNotNull(r.error)
        assertTrue(r.error, r.error!!.contains("certificate", ignoreCase = true))
    }

    @Test fun `tls to a plain port explains the mismatch`(): Unit = runBlocking {
        val r = ConnectionTest.run(profile(port = 1883), "$prefix-plain", listenMillis = 0)
        assertTrue(r.error, r.error!!.contains("TLS port"))
    }

    @Test fun `unknown host is reported`() = runBlocking {
        val r = ConnectionTest.run(profile(h = "no-such-host.invalid"), "$prefix-dns", listenMillis = 0)
        assertTrue(r.error, r.error!!.startsWith("Can't find"))
    }
}
