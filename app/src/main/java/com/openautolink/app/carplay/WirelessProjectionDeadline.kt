package com.openautolink.app.carplay

import java.util.concurrent.TimeUnit

/** Connection-worker-owned; only the receiver can supply an authenticated rendered owner. */
internal class WirelessProjectionDeadline(private val startedNs: Long) {
    enum class Decision { WAIT, TIMEOUT, RETAIN, END }

    private var retainedOwner: Any? = null
    val retaining: Boolean get() = retainedOwner != null

    fun retains(current: Any?): Boolean = current != null && retainedOwner === current

    fun poll(nowNs: Long, renderedOwner: () -> Any?): Decision {
        if (retaining) return if (retains(renderedOwner())) Decision.WAIT else Decision.END
        if (nowNs - startedNs < TimeUnit.SECONDS.toNanos(120)) return Decision.WAIT
        retainedOwner = renderedOwner() ?: return Decision.TIMEOUT
        return Decision.RETAIN
    }
}
