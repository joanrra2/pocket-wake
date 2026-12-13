package io.github.joanrra2.pocketwake.core

/** How long the switch waits for the board to confirm a blocking change. */
const val BLOCKING_CONFIRM_MS = 10_000L

/**
 * `<prefix>/stats` from the board's MQTT bridge, published every 60 s.
 * Counters run since the board last restarted. Firmware 0.6 adds [uptime] and [restart],
 * firmware 0.8 [internet] and [latency].
 */
data class BoardStats(
    val blocked: Long,
    val allowed: Long,
    /** Share of queries blocked, 0..100. */
    val percent: Double,
    /** Domains in the active blocklist. */
    val domains: Long,
    /** Devices that used the board's DNS recently. */
    val clients: Long,
    /** When this phone received it. */
    val at: Long,
    /** Seconds since the board booted, when [at] was received; null on older firmware. */
    val uptime: Long? = null,
    /** Why the board last restarted ("power on", "crash", "watchdog"…); null on older firmware. */
    val restart: String? = null,
    /** The board's Internet monitor (firmware 0.8+); null on older firmware or before its first check. */
    val internet: Internet? = null,
    /** Round trip of the monitor's last check in ms, when [internet] is [Internet.ONLINE]. */
    val latency: Long? = null,
) {
    enum class Internet { ONLINE, OFFLINE }

    val total: Long get() = blocked + allowed

    /** Uptime now, counting the time since the message arrived. */
    fun uptimeAt(now: Long): Long? = uptime?.let { it + ((now - at) / 1000).coerceAtLeast(0) }

    /** The last restart wasn't asked for: a crash, the watchdog or a power dip. */
    val unexpectedRestart: Boolean
        get() = restart?.lowercase()?.let { r -> UNEXPECTED.any { it in r } } ?: false

    companion object {
        private val UNEXPECTED = listOf("crash", "watchdog", "brownout", "panic")

        private fun str(json: String, key: String): String? =
            Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)
                ?.replace(Regex("\\\\(.)"), "$1")
                ?.trim()
                ?.take(60)
                ?.takeIf { it.isNotEmpty() }

        private fun num(json: String, key: String): String? =
            Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").find(json)?.groupValues?.get(1)

        /**
         * Parses `{"blocked":1,"allowed":2,"percent":33.3,"domains":4,"clients":5,"uptime":60,"restart":"power on",
         * "internet":"online","latency":18}`; null if blocked/allowed are missing. The rest is optional
         * ("internet" is "unknown" and "latency" a bare null until the board's first check).
         */
        fun parse(json: String, at: Long): BoardStats? {
            val blocked = num(json, "blocked")?.toDoubleOrNull()?.toLong() ?: return null
            val allowed = num(json, "allowed")?.toDoubleOrNull()?.toLong() ?: return null
            val total = blocked + allowed
            return BoardStats(
                blocked = blocked,
                allowed = allowed,
                percent = num(json, "percent")?.toDoubleOrNull() ?: if (total > 0) blocked * 100.0 / total else 0.0,
                domains = num(json, "domains")?.toDoubleOrNull()?.toLong() ?: 0,
                clients = num(json, "clients")?.toDoubleOrNull()?.toLong() ?: 0,
                at = at,
                uptime = num(json, "uptime")?.toDoubleOrNull()?.toLong()?.takeIf { it >= 0 },
                restart = str(json, "restart"),
                internet = when (str(json, "internet")?.lowercase()) {
                    "online" -> Internet.ONLINE
                    "offline" -> Internet.OFFLINE
                    else -> null
                },
                latency = num(json, "latency")?.toDoubleOrNull()?.toLong()?.takeIf { it >= 0 },
            )
        }
    }
}

/**
 * The board's ad-blocking switch: `<prefix>/blocking` (retained ON/OFF) and
 * `<prefix>/blocking/set`. Unknown until the board's retained state arrives, which also
 * needs the phone's broker login to be allowed to read that topic.
 */
data class Blocking(
    /** Last state the board reported; null = never seen. */
    val on: Boolean? = null,
    /** Value asked for from this phone, until the board confirms it. */
    val requested: Boolean? = null,
    val requestedAt: Long = 0,
    /** Why the last change didn't go through, until the next change. */
    val problem: String? = null,
) {
    val known: Boolean get() = on != null
    val pending: Boolean get() = requested != null

    /** What the switch shows: the requested value while waiting, else the board's. */
    val shown: Boolean? get() = requested ?: on

    fun onReported(value: Boolean): Blocking =
        if (requested == value) copy(on = value, requested = null, problem = null) else copy(on = value)

    fun onRequested(value: Boolean, now: Long): Blocking = copy(requested = value, requestedAt = now, problem = null)

    fun onFailed(reason: String): Blocking = copy(requested = null, problem = reason)

    /** Gives up waiting after [BLOCKING_CONFIRM_MS]. Returns this same instance when nothing changed. */
    fun onTick(now: Long, setTopic: String): Blocking =
        if (requested != null && now - requestedAt >= BLOCKING_CONFIRM_MS) {
            onFailed("The board didn't confirm. The broker login may not be allowed to publish $setTopic.")
        } else {
            this
        }

    companion object {
        /** "ON"/"OFF" as the board publishes them; null for anything else (ignored). */
        fun parse(payload: String): Boolean? = when (payload.trim().uppercase()) {
            "ON", "1", "TRUE" -> true
            "OFF", "0", "FALSE" -> false
            else -> null
        }
    }
}

/**
 * `<prefix>/new_device` (firmware 0.8+, not retained): a device the board had never seen
 * joined the network. `{"ip":"192.168.1.77","mac":"aa:bb:cc:00:11:22","name":"phone"}`;
 * [name] is the DHCP host name when the board hands out the addresses, else empty.
 */
data class NewDevice(val ip: String, val mac: String, val name: String?, val at: Long) {
    /** "phone (192.168.1.77)" or just the address. */
    val label: String get() = name?.let { "$it ($ip)" } ?: ip

    companion object {
        /** At most this many are kept, newest first. */
        const val KEEP = 5

        private fun str(json: String, key: String): String? =
            Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"([^\"\\\\]*)\"").find(json)?.groupValues?.get(1)?.trim()

        /** Null unless it has an IPv4 address; the board only sends plain characters. */
        fun parse(json: String, at: Long): NewDevice? {
            val ip = str(json, "ip")?.takeIf { IPV4.matches(it) } ?: return null
            val mac = str(json, "mac")?.takeIf { MAC.matches(it) }?.lowercase() ?: ""
            val name = str(json, "name")?.take(32)?.takeIf { it.isNotEmpty() && NAME.matches(it) }
            return NewDevice(ip, mac, name, at)
        }

        /** Adds [d] in front, replacing an earlier alert for the same device, and keeps [KEEP]. */
        fun add(list: List<NewDevice>, d: NewDevice): List<NewDevice> =
            (listOf(d) + list.filterNot { it.ip == d.ip && it.mac == d.mac }).take(KEEP)

        private val IPV4 = Regex("""(\d{1,3})(\.\d{1,3}){3}""")
        private val MAC = Regex("""[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}""")
        private val NAME = Regex("""[A-Za-z0-9._-]+""")
    }
}
