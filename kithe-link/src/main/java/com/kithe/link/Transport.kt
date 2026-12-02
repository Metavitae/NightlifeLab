package com.kithe.link

/** One kind of link. Transports never decide anything: they move frames and report what they see. */
interface Transport {
    val kind: LinkKind
    /** Plain-words state for screens and logs, e.g. "listening", "linked to 1", "Bluetooth is off". */
    val state: String
    fun start()
    fun stop()
    /** [to] = this transport's own address for one peer; null = everyone it can reach (broadcast). */
    fun send(to: String?, frame: ByteArray)
    /** Called about twice a second by the manager (re-open sockets when the network changed, rescan...). */
    fun tick() {}
}

/** Where transports deliver what they hear. Called from transport threads. */
interface TransportSink {
    fun onFrame(kind: LinkKind, addr: String, bytes: ByteArray, len: Int)
    fun onState(kind: LinkKind, text: String)
}
