package dev.hyperears.runtime

import dev.hyperears.diagnostics.SessionEvent
import dev.hyperears.diagnostics.SessionEventKind
import dev.hyperears.integration.NoiseMode

/** Owned by one session. It observes decisions and never participates in protocol scheduling. */
internal class SessionEventHistory(private val clock: () -> Long = System::currentTimeMillis) {
    private val events = ArrayDeque<SessionEvent>()
    private var sequence = 0L
    private var lastReportedMode: NoiseMode? = null

    @Synchronized
    fun record(kind: SessionEventKind, subject: String? = null, previous: String? = null) {
        if (kind == SessionEventKind.MODE_REQUESTED || kind == SessionEventKind.PROBE_STARTED) {
            lastReportedMode = null
        }
        // Re-probing an occupied channel repeats the same probe/recovery
        // events for as long as the other device owns it; coalesce repeats
        // into the latest timestamp instead of flooding the history.
        val last = events.lastOrNull()
        if (last != null && kind in COALESCED_KINDS &&
            last.kind == kind && last.subject == subject?.take(SessionEvent.MAX_TEXT_LENGTH)
        ) {
            events[events.lastIndex] = last.copy(occurredAtMillis = clock())
            return
        }
        if (events.size == SessionEvent.MAX_EVENTS) events.removeFirst()
        events.addLast(SessionEvent(
            sequence = ++sequence,
            occurredAtMillis = clock(),
            kind = kind,
            subject = subject?.take(SessionEvent.MAX_TEXT_LENGTH),
            previous = previous?.take(SessionEvent.MAX_TEXT_LENGTH),
        ))
    }

    /** Repeated refreshes do not crowd out key events; the first report after a control is retained. */
    @Synchronized
    fun observeMode(mode: NoiseMode) {
        if (mode == lastReportedMode) return
        record(SessionEventKind.MODE_REPORTED, mode.name)
        lastReportedMode = mode
    }

    @Synchronized
    fun snapshot(): List<SessionEvent> = events.toList()

    private companion object {
        val COALESCED_KINDS = setOf(
            SessionEventKind.PROBE_STARTED,
            SessionEventKind.PROBE_FAILED,
            SessionEventKind.CONTROL_RECOVERING,
            SessionEventKind.CONTROL_OCCUPIED,
        )
    }
}
