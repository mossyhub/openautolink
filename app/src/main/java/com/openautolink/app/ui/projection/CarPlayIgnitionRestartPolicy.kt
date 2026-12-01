package com.openautolink.app.ui.projection

/** Exact wake tickets for one retained ProjectionViewModel, not a global reconnect timer. */
internal class CarPlayIgnitionRestartPolicy {

    sealed interface Action {
        data object None : Action
        data object Stop : Action
        class Restart internal constructor() : Action
    }

    private var off = false
    private var suppressed = false
    private var restartOnNextOn = false
    private var active: Action.Restart? = null
    private var startup: Action.Restart? = null

    @Synchronized fun ignite(
        raw: Int?,
        wirelessCarPlayOwned: Boolean,
        wirelessCarPlayConfigured: Boolean = false,
    ): Action = when (raw) {
        1, 2 -> {
            if (off) Action.None else {
                off = true
                restartOnNextOn = !suppressed && (wirelessCarPlayOwned || active != null)
                active = null
                startup = null
                Action.Stop
            }
        }
        4, 5 -> {
            if (!off) Action.None else {
                off = false
                // A cold start may have waited through OFF without ever owning projection.
                val armed = !suppressed && (restartOnNextOn || wirelessCarPlayConfigured)
                restartOnNextOn = false
                if (armed) Action.Restart().also { active = it; startup = it } else Action.None
            }
        }
        else -> Action.None // ACC/unknown are neither an acknowledged power-off nor a new start.
    }

    @Synchronized fun isCurrent(ticket: Action.Restart): Boolean = !off && active === ticket

    /** A typed failure can finish the outcome observer before the adopted runtime retires. */
    @Synchronized fun isStartupCurrent(ticket: Action.Restart): Boolean = !off && startup === ticket

    @Synchronized fun finish(ticket: Action.Restart, keepStartup: Boolean = false): Boolean {
        if (active !== ticket) return false
        active = null
        if (!keepStartup) startup = null
        return true
    }

    @Synchronized fun cancelForCurrentDrive() {
        restartOnNextOn = false
        active = null
        startup = null
    }

    @Synchronized fun cancel(suppressUntilRequested: Boolean = true) {
        suppressed = suppressUntilRequested
        cancelForCurrentDrive()
    }
}
