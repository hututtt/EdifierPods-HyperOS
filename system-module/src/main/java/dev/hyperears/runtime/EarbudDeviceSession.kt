package dev.hyperears.runtime

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import dev.hyperears.R
import dev.hyperears.localization.localizedText
import dev.hyperears.diagnostics.SessionEvent
import dev.hyperears.diagnostics.SessionEventKind
import dev.hyperears.integration.EdifierProtocolDiagnostics
import dev.hyperears.integration.NoiseModeFeatureState
import dev.hyperears.integration.DeviceFeatureState
import dev.hyperears.integration.EdifierControlRequest
import dev.hyperears.integration.EdifierEqFeatureState
import dev.hyperears.integration.EdifierGameModeFeatureState
import dev.hyperears.integration.EdifierLdacFeatureState
import dev.hyperears.integration.EdifierSpatialAudioFeatureState
import dev.hyperears.hook.ModuleLog
import dev.hyperears.settings.ModuleSettingsRuntime
import dev.hyperears.hook.maskBluetoothAddress
import dev.hyperears.integration.ControlRequest
import dev.hyperears.integration.StandardControlRequest
import dev.hyperears.integration.ControlAppSpec
import dev.hyperears.integration.ControlAppCatalog
import dev.hyperears.integration.ControlOwnership
import dev.hyperears.integration.BatterySource
import dev.hyperears.integration.BatteryFeatureState
import dev.hyperears.integration.AdapterActivation
import dev.hyperears.integration.AdapterEffect
import dev.hyperears.integration.AdapterIoResult
import dev.hyperears.integration.AdapterRuntimeState
import dev.hyperears.integration.AdapterSnapshot
import dev.hyperears.integration.DeviceLifecycle
import dev.hyperears.integration.DeviceFeatureSnapshot
import dev.hyperears.integration.EarbudAdapter
import dev.hyperears.integration.EarbudBattery
import dev.hyperears.integration.HandshakeResult
import dev.hyperears.integration.InitialProtocolFailureResolution
import dev.hyperears.integration.PrivateTransportState
import dev.hyperears.integration.ProtocolEvent
import dev.hyperears.integration.ProtocolHandshakeState
import dev.hyperears.integration.SystemProfileState
import dev.hyperears.integration.TransportReadiness
import dev.hyperears.integration.standardIntegrationProjection
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One device-scoped private-protocol session.
 *
 * The object is created when the system profile connects and destroyed when that profile
 * disconnects. A channel loss only restarts the transport loop; it never creates a second
 * logical device session.
 */
internal class EarbudDeviceSession(
    private val context: Context,
    val device: BluetoothDevice,
    val deviceName: String,
    val address: String,
    initialAdapter: EarbudAdapter,
    private val connectionCoordinator: ConnectionAttemptCoordinator,
    private val listener: Listener,
    private val channelFactory: EarbudChannelFactory = AndroidEarbudChannelFactory,
    initialActiveControlApps: Set<String> = emptySet(),
    initialExternalControlEnabled: Boolean = true,
) : Closeable {
    fun interface Listener {
        fun onSnapshotChanged(
            session: EarbudDeviceSession,
            snapshot: Snapshot,
            batteryObservations: List<EarbudBattery>,
        )
    }

    data class Snapshot(
        val adapter: AdapterSnapshot,
        val runtime: AdapterRuntimeState,
        val lifecycle: DeviceLifecycle,
        val takeoverInProgress: Boolean = false,
        val takeoverStartedAtMillis: Long? = null,
    )

    private val sessionJob = SupervisorJob()
    private val scope = CoroutineScope(sessionJob + Dispatchers.IO)
    private val closed = AtomicBoolean()
    private val connectionJobLock = Any()
    private val transportLock = Any()
    private val transactionMutex = Mutex()
    private val unknownFrames = UnknownFrameLimiter()
    private val controlPacingLock = Any()
    private val refreshRequestGate = RefreshRequestGate(REFRESH_COALESCE_MS)
    private val stateRequests = StateRequestDispatcher(scope)
    private val eventHistory = SessionEventHistory()
    private var lastControlAt = Long.MIN_VALUE

    // Dual-device coexistence (single-owner vendor channel): cached evidence
    // for rendering, occupied/yielded ownership, one queued user intent, and
    // a wake signal so user action or local playback retakes immediately
    // instead of waiting out the restrained re-probe backoff.
    private val evidenceCache by lazy { DeviceEvidenceCache(context) }
    @Volatile private var cachedEvidence: CachedDeviceEvidence? = null
    @Volatile private var channelOccupied = false
    @Volatile private var yieldedIdle = false
    @Volatile private var queuedIntent: Pair<ControlRequest, Long>? = null
    // A manual intent is retained until the headset confirms it (matching
    // feature report), not until it is merely written: the peer's armed
    // reclaim can retake the channel between takeover and execution, and
    // a write into the then-stale socket succeeds silently. Losing the
    // channel with an unconfirmed intent re-enters force-takeover until
    // the intent confirms or its TTL expires.
    @Volatile private var queuedIntentDispatchedAtMs = 0L
    @Volatile private var intentNeedsFeedback = false
    @Volatile private var takeoverInProgress = false
    @Volatile private var takeoverStartedAtMs = 0L
    @Volatile private var takeoverStartedAtMillis: Long? = null
    @Volatile private var lastFrameAtMs = 0L
    @Volatile private var frameCounter = 0L
    private val queuedExecutionActive = AtomicBoolean()
    // Manual-tap-highest-priority lease (v0.7.2): holder opens a periodic
    // yield-window, tapper force-probes to catch it, manual override
    // force-reclaims once, inferred peer manual takeover suppresses
    // local playback takeover. See CoexistencePolicy.
    @Volatile private var yieldWindowOpen = false
    @Volatile private var reclaimPending = false
    @Volatile private var windowBaseAtMs = SystemClock.elapsedRealtime()
    @Volatile private var forceTakeoverUntilMs = 0L
    @Volatile private var playbackSuppressedUntilMs = 0L
    @Volatile private var manualReclaimArmed = false
    private val coexistenceLogLock = Any()
    private val coexistenceLogAtMs = mutableMapOf<String, Long>()
    @Volatile private var lastManualControlAtMs = SystemClock.elapsedRealtime()
    @Volatile private var lastPlaybackActiveAtMs = SystemClock.elapsedRealtime()
    @Volatile private var playbackWasActive = false
    @Volatile private var wakeSignal = CompletableDeferred<Unit>()
    @Volatile private var monitorJob: Job? = null

    private val coexistence: Boolean get() = adapter.occupiedChannelCoexistence

    @Volatile
    private var connectionJob: Job? = null

    @Volatile
    private var channel: EarbudChannel? = null

    @Volatile
    var adapter: EarbudAdapter = initialAdapter
        private set

    @Volatile
    private var activeControlAppPackages: Set<String> = initialActiveControlApps.toSet()

    @Volatile
    private var externalControlEnabled = initialExternalControlEnabled

    @Volatile
    private var externalControlApp: ControlAppSpec? =
        ControlAppCatalog.activeOwner(initialAdapter.controlApps, activeControlAppPackages)
            ?.takeIf { initialExternalControlEnabled }

    @Volatile
    private var systemBatteryPercent: Int? = null

    @Volatile
    private var privateProtocolEverConfirmed = false

    @Volatile
    private var lifecycle = DeviceLifecycle(
        systemProfile = SystemProfileState.CONNECTED,
        privateTransport = if (externalControlApp != null) {
            PrivateTransportState.NOT_REQUIRED
        } else if (initialAdapter.privateProtocolRequired) {
            PrivateTransportState.IDLE
        } else {
            PrivateTransportState.NOT_REQUIRED
        },
        protocolHandshake = if (externalControlApp != null) {
            ProtocolHandshakeState.NOT_REQUIRED
        } else {
            initialAdapter.initialHandshakeState()
        },
        controlOwnership = if (externalControlApp != null) {
            ControlOwnership.EXTERNAL_APP
        } else {
            ControlOwnership.MODULE
        },
        externalControlApp = externalControlApp,
    )

    fun snapshot(): Snapshot {
        val currentAdapter = adapter
        val owner = externalControlApp
        return Snapshot(
            adapter = if (owner == null) {
                currentAdapter.snapshot()
            } else {
                currentAdapter.snapshot().standardIntegrationProjection()
            },
            runtime = if (owner == null) {
                val runtime = currentAdapter.runtimeState()
                val aggregate = systemBatteryPercent
                val battery = runtime.features.get<BatteryFeatureState>()
                if (coexistence && !lifecycle.protocolReady &&
                    aggregate != null && battery != null &&
                    (battery.battery.left.available || battery.battery.right.available)
                ) {
                    // Cached per-ear levels stay; the fresh system aggregate
                    // only refreshes the overall reading.
                    runtime.copy(
                        features = runtime.features.update(
                            BatteryFeatureState(
                                battery.battery.copy(
                                    overall = dev.hyperears.integration.BatteryReading(
                                        aggregate, charging = false,
                                    ),
                                ),
                            ),
                        ),
                    )
                } else {
                    runtime
                }
            } else {
                AdapterRuntimeState(
                    features = DeviceFeatureSnapshot(
                        values = listOf(
                            BatteryFeatureState(
                                dev.hyperears.integration.EarbudBattery
                                    .fromSystemAggregate(systemBatteryPercent),
                            ),
                        ),
                    ),
                )
            },
            lifecycle = lifecycle,
            takeoverInProgress = takeoverInProgress,
            takeoverStartedAtMillis = takeoverStartedAtMillis,
        )
    }

    /** Single transition point so the waited-seconds clock always matches the flag. */
    private fun setTakeoverInProgress(active: Boolean) {
        if (active && !takeoverInProgress) {
            takeoverStartedAtMs = SystemClock.elapsedRealtime()
            takeoverStartedAtMillis = System.currentTimeMillis()
        } else if (!active) {
            takeoverStartedAtMillis = null
        }
        takeoverInProgress = active
    }

    fun start() {
        // Route the bounded Edifier 0xD8/scene diagnostic trace into the module log
        // (tag HyperEars/Edifier). Always on: the trace is rate-limited in the
        // protocol session, and a useful log must not depend on a settings toggle.
        EdifierProtocolDiagnostics.sink = { message -> ModuleLog.info("Edifier", message) }
        if (coexistence) {
            cachedEvidence = evidenceCache.load(address, adapter.id)?.also { cached ->
                adapter.restoreCachedEvidence(cached.capabilities, cached.noiseModes, cached.features)
                ModuleLog.info(
                    COMPONENT,
                    "cached evidence restored address=${maskBluetoothAddress(address)} " +
                        "modes=${cached.noiseModes} savedAt=${cached.savedAtMillis}",
                )
            }
            startCoexistenceMonitor()
        }
        eventHistory.record(SessionEventKind.ADAPTER_SELECTED, adapter.displayName)
        externalControlApp?.let { eventHistory.record(SessionEventKind.CONTROL_YIELDED, it.displayName) }
        publishCachedSystemBattery()
        if (externalControlApp != null) {
            publishSnapshot()
        } else if (adapter.privateProtocolRequired) {
            requestConnection()
        } else {
            publishSnapshot()
        }
    }

    fun history(): List<SessionEvent> = eventHistory.snapshot()

    fun onSystemBatteryChanged(percent: Int?) {
        if (closed.get()) return
        val normalized = percent?.takeIf { it in 0..100 }
        val aggregateChanged = systemBatteryPercent != normalized
        systemBatteryPercent = normalized
        if (externalControlApp != null) {
            if (aggregateChanged) publishSnapshot()
            return
        }
        if (coexistence && !lifecycle.protocolReady &&
            adapter.runtimeState().features.get<BatteryFeatureState>()
                ?.battery?.let { it.left.available || it.right.available } == true
        ) {
            if (aggregateChanged) publishSnapshot()
            return
        }
        if (adapter.effectiveBatterySource() != BatterySource.SYSTEM_AGGREGATE) return
        val changed = adapter.onSystemBatteryChanged(percent)
        if (normalized != null) {
            publishSnapshot(listOf(EarbudBattery.fromSystemAggregate(normalized)))
        } else if (changed) {
            publishSnapshot()
        }
    }

    /** Applies one process-wide control-app presence snapshot to this device session. */
    fun updateControlAppPresence(activePackages: Set<String>) {
        if (closed.get()) return
        activeControlAppPackages = activePackages.toSet()
        ModuleLog.debug(
            COMPONENT,
            "controller presence address=${maskBluetoothAddress(address)} active=$activeControlAppPackages " +
                "candidates=${adapter.controlApps.map(ControlAppSpec::packageName)}",
        )
        reconcileExternalControlOwner()
    }

    fun updateExternalControlEnabled(enabled: Boolean) {
        if (closed.get() || externalControlEnabled == enabled) return
        externalControlEnabled = enabled
        reconcileExternalControlOwner()
    }

    /** Updates policy used by family Adapters for protocol-identified replacements. */
    fun updateDisabledAdapterIds(adapterIds: Set<String>) {
        if (closed.get()) return
        adapter.configureDisabledAdapterIds(adapterIds)
    }

    private fun reconcileExternalControlOwner() {
        val nextOwner = if (externalControlEnabled) {
            ControlAppCatalog.activeOwner(adapter.controlApps, activeControlAppPackages)
        } else {
            null
        }
        val previousOwner = externalControlApp
        if (nextOwner == previousOwner) return
        if (nextOwner != null) {
            yieldToControlApp(nextOwner)
        } else {
            resumeModuleControl(previousOwner)
        }
    }

    /**
     * Starts one bounded connection cycle.
     *
     * Re-register and explicit refresh events may wake a dormant session, but duplicate
     * requests never create concurrent socket attempts for the same device.
     */
    fun requestConnection(): Boolean {
        if (closed.get()) {
            ModuleLog.debug(COMPONENT, "ignored connection request; session closed")
            return false
        }
        if (externalControlApp != null) {
            ModuleLog.debug(COMPONENT, "ignored connection request; external owner=${externalControlApp?.packageName}")
            return true
        }
        if (!adapter.privateProtocolRequired) {
            ModuleLog.debug(COMPONENT, "ignored connection request; adapter=${adapter.id} uses no private protocol")
            return true
        }
        if (coexistence && (yieldedIdle || channelOccupied)) {
            yieldedIdle = false
            wakeUp()
        }
        val job = synchronized(connectionJobLock) {
            if (closed.get()) return false
            if (externalControlApp != null || channel != null || connectionJob?.isCompleted == false) return true
            scope.launch(start = CoroutineStart.LAZY) {
                runConnectionCycle()
            }.also { created ->
                connectionJob = created
                created.invokeOnCompletion {
                    synchronized(connectionJobLock) {
                        if (connectionJob === created) connectionJob = null
                    }
                }
            }
        }
        ModuleLog.debug(COMPONENT) {
            "connection cycle requested address=${maskBluetoothAddress(address)} adapter=${adapter.id}"
        }
        job.start()
        return true
    }

    fun execute(request: ControlRequest): Boolean = executeInternal(request, queuedRetry = false)

    private fun channelUnavailable(): Boolean =
        channel == null || channelOccupied || yieldedIdle || yieldWindowOpen || reclaimPending

    private fun executeInternal(request: ControlRequest, queuedRetry: Boolean): Boolean {
        if (closed.get()) return false
        val mode = (request as? StandardControlRequest.SetNoiseMode)?.mode
        mode?.let { eventHistory.record(SessionEventKind.MODE_REQUESTED, it.name) }
        fun reject(): Boolean {
            mode?.let { eventHistory.record(SessionEventKind.MODE_REJECTED, it.name) }
            return false
        }
        if (request === StandardControlRequest.Refresh && !refreshRequestGate.tryAcquire()) {
            ModuleLog.debug(
                COMPONENT,
                "coalesced duplicate state refresh address=${maskBluetoothAddress(address)}",
            )
            return true
        }
        if (externalControlApp != null) {
            if (request === StandardControlRequest.Refresh) publishSnapshot()
            return request === StandardControlRequest.Refresh || reject()
        }
        if (!adapter.privateProtocolRequired) {
            return request === StandardControlRequest.Refresh || reject()
        }
        if (!adapter.supportsControl(request) &&
            !(coexistence && request !== StandardControlRequest.Refresh && channelUnavailable())
        ) {
            // While the other device owns the channel the cached capability
            // snapshot may be stale or blank; a manual tap must still queue
            // and force-take-over instead of being silently rejected here.
            // The request is validated again when it dispatches after
            // takeover, and a still-unsupported intent fails with feedback.
            return reject()
        }
        if (request !== StandardControlRequest.Refresh) {
            // Manual tap = highest priority: arm the one-shot window-loss
            // reclaim and break any playback suppression immediately.
            lastManualControlAtMs = SystemClock.elapsedRealtime()
            manualReclaimArmed = true
            playbackSuppressedUntilMs = 0L
        }
        val selected = adapter
        val policy = selected.controlPolicy(request)
        val activeChannel = channel
        if (activeChannel == null || channelUnavailable()) {
            if (!coexistence) return reject()
            if (request === StandardControlRequest.Refresh) {
                requestTakeover("refresh")
                return true
            }
            // Whoever operates takes control: queue the latest intent and
            // actively retake the channel now instead of waiting for the
            // restrained re-probe. Feedback is explicit, never silent.
            if (!queuedRetry) {
                queuedIntent = request to SystemClock.elapsedRealtime()
                queuedIntentDispatchedAtMs = 0L
                intentNeedsFeedback = true
                setTakeoverInProgress(true)
                eventHistory.record(SessionEventKind.CONTROL_QUEUED, request.description())
                ModuleLog.info(
                    COMPONENT,
                    "control queued while channel " +
                        "${if (yieldWindowOpen) "yield-window" else if (yieldedIdle) "yielded" else "occupied"} " +
                        "request=${request.description()} address=${maskBluetoothAddress(address)}",
                )
                showToast(R.string.control_taking_over)
            }
            requestTakeover("user-control")
            publishSnapshot()
            return true
        }
        if (!isControlPacingReady(policy.cooldownMs)) return reject()
        if (coexistence && request !== StandardControlRequest.Refresh && !queuedRetry) {
            // Track even an apparently-owned tap until the headset confirms
            // it: if the peer retook the channel under a stale socket, the
            // write below succeeds silently and only the missing
            // confirmation reveals the loss (monitor watchdog).
            queuedIntent = request to SystemClock.elapsedRealtime()
            queuedIntentDispatchedAtMs = 0L
            intentNeedsFeedback = false
        }
        val queuedAt = SystemClock.elapsedRealtime()
        scope.launch {
            var written = false
            runCatching {
                transactionMutex.withLock {
                    if (!owns(activeChannel) || selected !== adapter) throw CancellationException("control superseded")
                    val result = selected.executeControl(request)
                    if (!result.accepted) {
                        reject()
                        if (coexistence && queuedIntent?.first === request) {
                            // e.g. ANC dialect not yet re-learned after a
                            // fast takeover: retry dispatch instead of
                            // consuming the intent silently.
                            scheduleQueuedIntentExecution()
                        }
                        return@withLock
                    }
                    val writeStartedAt = SystemClock.elapsedRealtime()
                    sendCommands(
                        activeChannel = activeChannel,
                        commands = result.commands,
                        gapMs = policy.commandGapMs,
                        description = request.description(),
                    )
                    written = true
                    if (queuedIntent?.first === request) {
                        queuedIntentDispatchedAtMs = SystemClock.elapsedRealtime()
                    }
                    if (!owns(activeChannel) || selected !== adapter) throw CancellationException("control superseded")
                    mode?.let { eventHistory.record(SessionEventKind.MODE_SENT, it.name) }
                    ModuleLog.debug(COMPONENT) {
                        "${request.description()} dispatched frames=${result.commands.size} " +
                            "queueMs=${writeStartedAt - queuedAt} " +
                            "writeMs=${SystemClock.elapsedRealtime() - writeStartedAt} " +
                            "gapMs=${policy.commandGapMs}"
                    }
                    applyAdapterEffects(
                        activeChannel = activeChannel,
                        expectedAdapter = selected,
                        effects = selected.controlWritten(request),
                    )
                    if (result.stateChanged) publishSnapshot()
                    val readback = result.readback
                    if (readback.isNotEmpty()) {
                        delay(policy.readbackDelayMs)
                        sendCommands(
                            activeChannel = activeChannel,
                            commands = readback,
                            gapMs = COMMAND_GAP_MS,
                            description = "${request.description()} readback",
                        )
                    }
                }
            }.onFailure {
                if (mode != null && !closed.get()) {
                    eventHistory.record(when {
                        it is CancellationException -> SessionEventKind.MODE_CANCELLED
                        written -> SessionEventKind.MODE_READBACK_FAILED
                        else -> SessionEventKind.MODE_FAILED
                    }, mode.name)
                }
                if (it !is CancellationException) {
                    ModuleLog.warn(
                        COMPONENT,
                        "control write failed: ${request.javaClass.simpleName}",
                        it,
                    )
                    activeChannel.close()
                }
            }
        }
        return true
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        yieldWindowOpen = false
        reclaimPending = false
        forceTakeoverUntilMs = 0L
        playbackSuppressedUntilMs = 0L
        queuedIntent = null
        queuedIntentDispatchedAtMs = 0L
        setTakeoverInProgress(false)
        monitorJob?.cancel()
        stateRequests.cancelAll("device session closed")
        val activeChannel = synchronized(transportLock) {
            channel.also {
                channel = null
                adapter.resetProtocolSession()
            }
        }
        activeChannel?.close()
        synchronized(connectionJobLock) {
            connectionJob.also { connectionJob = null }
        }?.cancel()
        scope.cancel()
        lifecycle = lifecycle.copy(
            systemProfile = SystemProfileState.DISCONNECTED,
            privateTransport = if (adapter.privateProtocolRequired) {
                PrivateTransportState.IDLE
            } else {
                PrivateTransportState.NOT_REQUIRED
            },
            protocolHandshake = if (adapter.privateProtocolRequired) {
                adapter.initialHandshakeState()
            } else {
                ProtocolHandshakeState.NOT_REQUIRED
            },
            controlOwnership = ControlOwnership.MODULE,
            externalControlApp = null,
        )
        ModuleLog.debug(COMPONENT, "closed ${maskBluetoothAddress(address)}")
    }

    @SuppressLint("MissingPermission")
    private suspend fun runConnectionCycle() {
        val recovery = ConnectionRecovery()
        var occupiedFailures = 0
        // While occupied/yielded/taking over, keep the published
        // lifecycle (OTHER_DEVICE + 接管中) untouched: flipping to
        // CONNECTING here and CONNECTED per probe attempt made the
        // card flicker every attempt. Only a confirmed handshake
        // flips ownership back to MODULE (onChannelTakenOver).
        if (!coexistence || !(channelOccupied || yieldedIdle ||
                yieldWindowOpen || reclaimPending || takeoverInProgress)
        ) {
            updateLifecycle(
                privateTransport = PrivateTransportState.CONNECTING,
                protocolHandshake = adapter.initialHandshakeState(),
            )
        }
        cancelDiscoveryOnce()

        while (
            currentCoroutineContext().isActive &&
            !closed.get() &&
            externalControlApp == null
        ) {
            if (coexistence && channelOccupied &&
                CoexistencePolicy.shouldParkWhileSuppressed(
                    nowMs = SystemClock.elapsedRealtime(),
                    suppressedUntilMs = playbackSuppressedUntilMs,
                    forceTakeoverUntilMs = forceTakeoverUntilMs,
                    hasPendingIntent = queuedIntent != null,
                )
            ) {
                // Peer took over manually and local playback is suppressed:
                // do not re-probe into the holder's yield-window (that
                // steals unintentionally and the holder's armed reclaim
                // steals straight back). A local tap wakes this instantly
                // with force-takeover; suppression expiry resumes probing.
                val remainingMs = playbackSuppressedUntilMs -
                    SystemClock.elapsedRealtime()
                awaitWakeOrDelay(minOf(remainingMs, 5_000L).coerceAtLeast(1L))
                continue
            }
            if (coexistence && yieldedIdle) {
                // Deliberately released while idle: park without re-probing
                // so the other device keeps control until local playback or
                // a user control wakes this session.
                updateLifecycle(
                    privateTransport = PrivateTransportState.IDLE,
                    protocolHandshake = adapter.initialHandshakeState(),
                    controlOwnership = ControlOwnership.YIELDED_IDLE,
                )
                ModuleLog.info(
                    COMPONENT,
                    "control yielded while idle address=${maskBluetoothAddress(address)}",
                )
                awaitWake()
                if (closed.get() || externalControlApp != null) return
                yieldedIdle = false
                occupiedFailures = 0
                continue
            }
            var connectedAt = 0L
            val attemptStartedAtMs = SystemClock.elapsedRealtime()
            try {
                val connectedTransport = connectFirstTransport()
                val activeChannel = connectedTransport.channel
                currentCoroutineContext().ensureActive()
                if (!owns(activeChannel)) {
                    activeChannel.close()
                    return
                }
                connectedAt = SystemClock.elapsedRealtime()
                occupiedFailures = 0
                ModuleLog.debug(
                    COMPONENT,
                    "channel connected endpoint=${activeChannel.endpointId} " +
                        "address=${maskBluetoothAddress(address)}",
                )
                updateLifecycle(
                    privateTransport = PrivateTransportState.CONNECTED,
                    protocolHandshake = adapter.readyHandshakeState(),
                    controlOwnership = ControlOwnership.MODULE,
                )
                readFrames(activeChannel)
                throw IOException("vendor channel stream ended")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
                clearTransport()
                if (
                    closed.get() ||
                    externalControlApp != null ||
                    !currentCoroutineContext().isActive
                ) return
                if (coexistence && yieldedIdle) continue
                if (coexistence && yieldWindowOpen) {
                    // Our own voluntary release: keep lifecycle/ownership
                    // untouched so cached rendering does not flicker, wait
                    // out the window (a local tap/playback wakes us to
                    // reclaim immediately), then reclaim. No occupied
                    // event, no error surface.
                    awaitWakeOrDelay(CoexistencePolicy.YIELD_WINDOW_MS)
                    yieldWindowOpen = false
                    logCoexistence(
                        "yield-window",
                        "yield-window close, reclaiming " +
                            "address=${maskBluetoothAddress(address)}",
                        // Window open/close always log: a holder whose
                        // cycle died is otherwise indistinguishable
                        // from rate-limited silence.
                        minIntervalMs = 0L,
                    )
                    if (closed.get() || externalControlApp != null) return
                    if (yieldedIdle) continue
                    reclaimPending = true
                    continue
                }
                if (coexistence) {
                    // Audio is connected but the private channel stays
                    // silent: the other paired device owns it. Render from
                    // cache and mark occupied. With a pending manual
                    // intent (or another force claim) probe continuously
                    // at the force cadence until it confirms or expires;
                    // without one, re-probe on the restrained backoff
                    // (15s/30s/60s) so a peer disconnect is still noticed
                    // without stealing its yield-windows.
                    occupiedFailures++
                    val firstOccupied = !channelOccupied
                    channelOccupied = true
                    if (firstOccupied) {
                        eventHistory.record(SessionEventKind.CONTROL_OCCUPIED, adapter.displayName)
                    }
                    if (reclaimPending) {
                        // Reclaim after our yield-window failed: the peer
                        // took the channel inside the window.
                        reclaimPending = false
                        onYieldWindowLost()
                    }
                    val nowMs = SystemClock.elapsedRealtime()
                    if (CoexistencePolicy.intentKeepsForcing(
                            nowMs, queuedIntent?.second,
                        )
                    ) {
                        // Channel lost (again) with an unconfirmed manual
                        // intent: keep force-taking-over until it executes
                        // or expires, never park on the occupied label.
                        forceTakeoverUntilMs = (queuedIntent?.second ?: nowMs) +
                            CoexistencePolicy.QUEUED_INTENT_TTL_MS
                        queuedIntentDispatchedAtMs = 0L
                        setTakeoverInProgress(true)
                        logCoexistence(
                            "force-takeover",
                            "force-takeover renewed for pending intent " +
                                "request=${queuedIntent?.first?.description()} " +
                                "address=${maskBluetoothAddress(address)}",
                            minIntervalMs = 10_000L,
                        )
                    }
                    val waitMs = if (CoexistencePolicy.forceTakeoverActive(
                            nowMs, forceTakeoverUntilMs,
                        )
                    ) {
                        // Immediate next round after a normal attempt
                        // (long-lived socket, see policy); the wait is
                        // only an instant-failure spin floor.
                        CoexistencePolicy.forceProbeWaitMs(attemptStartedAtMs, nowMs)
                    } else {
                        CoexistencePolicy.reprobeDelayMs(occupiedFailures - 1)
                    }
                    updateLifecycle(
                        privateTransport = PrivateTransportState.RECOVERING,
                        protocolHandshake = adapter.initialHandshakeState(),
                        controlOwnership = ControlOwnership.OTHER_DEVICE,
                    )
                    logCoexistence(
                        "occupied",
                        "channel occupied by other device failures=$occupiedFailures " +
                            "reprobeIn=${waitMs}ms " +
                            "forceTakeover=${CoexistencePolicy.forceTakeoverActive(nowMs, forceTakeoverUntilMs)} " +
                            "error=${error.javaClass.simpleName}:${error.message}",
                        minIntervalMs = 15_000L,
                    )
                    awaitWakeOrDelay(waitMs)
                    continue
                }
                val connectedFor = if (connectedAt == 0L) 0L else SystemClock.elapsedRealtime() - connectedAt
                val waitMs = recovery.nextDelay(connectedFor)
                if (waitMs == null) {
                    if (applyInitialProtocolFallback()) return
                    updateLifecycle(
                        privateTransport = PrivateTransportState.DORMANT,
                        protocolHandshake = adapter.initialHandshakeState(),
                    )
                    ModuleLog.warn(
                        COMPONENT,
                        "channel dormant after bounded recovery failures=${recovery.failures} " +
                            "error=${error.javaClass.simpleName}:${error.message}",
                    )
                    return
                }
                updateLifecycle(
                    privateTransport = PrivateTransportState.RECOVERING,
                    protocolHandshake = adapter.initialHandshakeState(),
                )
                ModuleLog.warn(
                    COMPONENT,
                    "channel unavailable failures=${recovery.failures} retryIn=${waitMs}ms " +
                        "error=${error.javaClass.simpleName}:${error.message}",
                )
                delay(waitMs)
            }
        }
    }

    private fun wakeUp() {
        wakeSignal.complete(Unit)
    }

    private suspend fun awaitWake() {
        val signal = wakeSignal
        signal.await()
        if (wakeSignal === signal) wakeSignal = CompletableDeferred()
    }

    private suspend fun awaitWakeOrDelay(waitMs: Long) {
        val signal = wakeSignal
        withTimeoutOrNull(waitMs) { signal.await() }
        if (wakeSignal === signal) wakeSignal = CompletableDeferred()
    }

    /**
     * Force-takeover: whoever operates (manual tap = highest priority, or
     * unsuppressed local playback) gets control. Wakes the re-probe
     * immediately; each primary-endpoint SPP probe socket then stays
     * alive across the holder's release instant (query re-sent inside
     * the attempt) and the next attempt starts as soon as one ends,
     * continuously until the intent confirms or its TTL expires — no
     * sparse fallback while an intent is pending.
     */
    private fun requestTakeover(reason: String) {
        forceTakeoverUntilMs = SystemClock.elapsedRealtime() +
            CoexistencePolicy.FORCE_TAKEOVER_WINDOW_MS
        if (channelOccupied || yieldedIdle || yieldWindowOpen) {
            setTakeoverInProgress(true)
        }
        logCoexistence(
            "force-takeover",
            "force-takeover reason=$reason occupied=$channelOccupied " +
                "yielded=$yieldedIdle yieldWindow=$yieldWindowOpen " +
                "address=${maskBluetoothAddress(address)}",
            minIntervalMs = 10_000L,
        )
        val wasYielded = yieldedIdle
        yieldedIdle = false
        wakeUp()
        if (wasYielded || channel == null) requestConnection()
    }

    /**
     * The peer took the channel inside our yield-window (reclaim failed).
     * Manual override still armed: force-reclaim once, so the other
     * side's playback cannot steal from a recent tap. Otherwise this was
     * a peer manual takeover: suppress local playback takeover so the
     * two sides do not ping-pong; a local tap breaks the suppression.
     */
    private fun onYieldWindowLost() {
        val nowMs = SystemClock.elapsedRealtime()
        if (CoexistencePolicy.intentKeepsForcing(nowMs, queuedIntent?.second)) {
            // Our own unconfirmed manual intent is still pending: the peer
            // reclaiming must not suppress or strand it.
            forceTakeoverUntilMs = (queuedIntent?.second ?: nowMs) +
                CoexistencePolicy.QUEUED_INTENT_TTL_MS
            queuedIntentDispatchedAtMs = 0L
            setTakeoverInProgress(true)
            logCoexistence(
                "force-takeover",
                "force-takeover reason=pending-intent-window-lost " +
                    "address=${maskBluetoothAddress(address)}",
                minIntervalMs = 10_000L,
            )
        } else if (CoexistencePolicy.shouldForceReclaim(
                nowMs, lastManualControlAtMs, manualReclaimArmed,
            )
        ) {
            manualReclaimArmed = false
            forceTakeoverUntilMs = nowMs + CoexistencePolicy.FORCE_TAKEOVER_WINDOW_MS
            logCoexistence(
                "force-takeover",
                "force-takeover reason=manual-override-reclaim " +
                    "address=${maskBluetoothAddress(address)}",
                minIntervalMs = 10_000L,
            )
        } else if (CoexistencePolicy.inferPeerManualTakeover(
                nowMs, lastManualControlAtMs, manualReclaimArmed,
            )
        ) {
            playbackSuppressedUntilMs = nowMs +
                CoexistencePolicy.PLAYBACK_SUPPRESSION_MS
            logCoexistence(
                "suppressed",
                "suppressed playback takeover ${CoexistencePolicy.PLAYBACK_SUPPRESSION_MS}ms " +
                    "after peer manual takeover address=${maskBluetoothAddress(address)}",
            )
        }
    }

    /** Rate-limited coexistence log: window/reclaim cycles must not flood. */
    private fun logCoexistence(tag: String, message: String, minIntervalMs: Long = 30_000L) {
        val nowMs = SystemClock.elapsedRealtime()
        val shouldLog = synchronized(coexistenceLogLock) {
            if (CoexistencePolicy.shouldLogCoexistence(
                    nowMs, coexistenceLogAtMs[tag], minIntervalMs,
                )
            ) {
                coexistenceLogAtMs[tag] = nowMs
                true
            } else {
                false
            }
        }
        if (shouldLog) ModuleLog.info(COMPONENT, message)
    }

    private fun startCoexistenceMonitor() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            while (isActive && !closed.get()) {
                delay(CoexistencePolicy.MONITOR_INTERVAL_MS)
                if (closed.get() || externalControlApp != null) continue
                val playback = isLocalPlaybackActive()
                val now = SystemClock.elapsedRealtime()
                if (playback) lastPlaybackActiveAtMs = now
                val suppressed = CoexistencePolicy.playbackSuppressed(
                    now, playbackSuppressedUntilMs,
                )
                when {
                    // Pending manual intent expired unconfirmed: explicit
                    // failure feedback instead of a silent occupied label.
                    // Just-expired intents get the takeover grace while
                    // the channel is ours / being taken over, so a
                    // takeover landing seconds after the TTL still
                    // executes instead of expiring at dispatch.
                    queuedIntent != null &&
                        CoexistencePolicy.queuedIntentExpired(
                            now, queuedIntent!!.second,
                        ) &&
                        (channelOccupied || yieldedIdle || yieldWindowOpen ||
                            CoexistencePolicy.queuedIntentExpiredBeyondGrace(
                                now, queuedIntent!!.second,
                            )) -> failQueuedIntent("expired")
                    // Force window lapsed while an intent is still pending
                    // (holder windows missed): renew until it executes.
                    (channelOccupied || yieldedIdle) && queuedIntent != null &&
                        !CoexistencePolicy.forceTakeoverActive(
                            now, forceTakeoverUntilMs,
                        ) -> requestTakeover("queued-intent-renew")
                    // Dispatched intent, then silence: peer retook under a
                    // stale socket. Close it; the occupied path renews
                    // force-takeover for the retained intent.
                    !channelOccupied && !yieldedIdle && !yieldWindowOpen &&
                        !reclaimPending && lifecycle.protocolReady &&
                        CoexistencePolicy.intentConfirmTimedOut(
                            now, queuedIntentDispatchedAtMs, lastFrameAtMs,
                        ) -> {
                        ModuleLog.info(
                            COMPONENT,
                            "intent confirm timeout; channel presumed retaken " +
                                "request=${queuedIntent?.first?.description()} " +
                                "address=${maskBluetoothAddress(address)}",
                        )
                        queuedIntentDispatchedAtMs = 0L
                        setTakeoverInProgress(true)
                        requestTakeover("intent-confirm-timeout")
                        channel?.close()
                        publishSnapshot()
                    }
                    // High-frequency confirmation while an intent is
                    // dispatched but unconfirmed and frames have stopped:
                    // query state so a matching report can confirm it.
                    !channelOccupied && !yieldedIdle && !yieldWindowOpen &&
                        !reclaimPending && lifecycle.protocolReady &&
                        queuedIntent != null &&
                        queuedIntentDispatchedAtMs != 0L &&
                        now - queuedIntentDispatchedAtMs >= 1_000L &&
                        now - lastFrameAtMs >= 1_000L ->
                        execute(StandardControlRequest.Refresh)
                    // Playback takeover gave up (force lapsed, no intent):
                    // status falls back to the occupied label.
                    takeoverInProgress && queuedIntent == null &&
                        channelOccupied &&
                        !CoexistencePolicy.forceTakeoverActive(
                            now, forceTakeoverUntilMs,
                        ) -> {
                        setTakeoverInProgress(false)
                        publishSnapshot()
                    }
                    // Playback starting inside our own yield-window is a
                    // local claim: reclaim immediately instead of waiting
                    // out the window. Playback already running does not
                    // cancel the window — the peer's tap must get its
                    // chance; reclaim after the window handles it.
                    yieldWindowOpen && playback && !playbackWasActive -> wakeUp()
                    yieldedIdle && playback && !suppressed -> {
                        ModuleLog.info(COMPONENT, "local playback started; retaking control")
                        requestTakeover("playback")
                    }
                    channelOccupied && playback && !playbackWasActive && !suppressed -> {
                        ModuleLog.info(COMPONENT, "local playback started while occupied; takeover")
                        requestTakeover("playback")
                    }
                    // Suppression expired while playback continues: playback
                    // priority resumes without waiting for a new rising edge.
                    channelOccupied && playback && !suppressed &&
                        playbackSuppressedUntilMs != 0L -> {
                        playbackSuppressedUntilMs = 0L
                        ModuleLog.info(
                            COMPONENT,
                            "playback suppression expired; retaking control",
                        )
                        requestTakeover("playback")
                    }
                    (channelOccupied || yieldedIdle) && playback &&
                        !playbackWasActive && suppressed -> {
                        logCoexistence(
                            "suppressed",
                            "suppressed playback takeover: peer manual control " +
                                "address=${maskBluetoothAddress(address)}",
                        )
                    }
                    !channelOccupied && !yieldedIdle && !yieldWindowOpen &&
                        !reclaimPending && lifecycle.protocolReady &&
                        CoexistencePolicy.shouldYield(
                            nowMs = now,
                            lastPlaybackActiveAtMs = lastPlaybackActiveAtMs,
                            lastManualControlAtMs = lastManualControlAtMs,
                            playbackActive = playback,
                        ) -> {
                        // Idle with no local playback: release the channel
                        // instead of holding it against the other device.
                        yieldedIdle = true
                        eventHistory.record(SessionEventKind.CONTROL_YIELDED_IDLE)
                        updateLifecycle(
                            privateTransport = PrivateTransportState.IDLE,
                            protocolHandshake = adapter.initialHandshakeState(),
                            controlOwnership = ControlOwnership.YIELDED_IDLE,
                        )
                        ModuleLog.info(
                            COMPONENT,
                            "yielding control: idle without local playback " +
                                "address=${maskBluetoothAddress(address)}",
                        )
                        channel?.close()
                        publishSnapshot()
                    }
                    // Holder yield-window: even during local playback and
                    // manual override, briefly release so a peer tap can
                    // force-take-over; reclaim if nobody does.
                    !channelOccupied && !yieldedIdle && !yieldWindowOpen &&
                        !reclaimPending && lifecycle.protocolReady &&
                        channel != null &&
                        CoexistencePolicy.yieldWindowDue(
                            nowMs = now,
                            windowBaseAtMs = windowBaseAtMs,
                            lastManualControlAtMs = lastManualControlAtMs,
                        ) -> {
                        yieldWindowOpen = true
                        windowBaseAtMs = now
                        logCoexistence(
                            "yield-window",
                            "yield-window open ${CoexistencePolicy.YIELD_WINDOW_MS}ms " +
                                "after ${CoexistencePolicy.YIELD_WINDOW_HOLD_MS}ms hold " +
                                "playback=$playback " +
                                "address=${maskBluetoothAddress(address)}",
                            // Always log (see window-close): silence
                            // must mean the cycle is dead.
                            minIntervalMs = 0L,
                        )
                        channel?.close()
                    }
                }
                playbackWasActive = playback
            }
        }
    }

    private fun isLocalPlaybackActive(): Boolean = runCatching {
        context.getSystemService(AudioManager::class.java)?.isMusicActive == true
    }.getOrDefault(false)

    private fun showToast(textRes: Int) {
        runCatching {
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    Toast.makeText(
                        context,
                        localizedText(textRes),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    /** Intent could not execute: clear it with explicit failure feedback. */
    private fun failQueuedIntent(reason: String) {
        val queued = queuedIntent ?: return
        queuedIntent = null
        queuedIntentDispatchedAtMs = 0L
        // Stop force probing with the intent: probing on without one
        // would steal the holder's window unintentionally.
        forceTakeoverUntilMs = 0L
        setTakeoverInProgress(false)
        ModuleLog.info(
            COMPONENT,
            "queued intent failed reason=$reason " +
                "request=${queued.first.description()} " +
                "ageMs=${SystemClock.elapsedRealtime() - queued.second} " +
                "address=${maskBluetoothAddress(address)}",
        )
        if (intentNeedsFeedback) showToast(R.string.control_takeover_failed)
        intentNeedsFeedback = false
        publishSnapshot()
    }

    /** Headset confirmed the pending manual intent. */
    private fun confirmQueuedIntent(report: DeviceFeatureState) {
        val queued = queuedIntent ?: return
        val confirmed = when (val request = queued.first) {
            is StandardControlRequest.SetNoiseMode ->
                report is NoiseModeFeatureState && report.mode == request.mode
            is EdifierControlRequest.SetSpatialAudio ->
                report is EdifierSpatialAudioFeatureState &&
                    report.enabled == request.enabled
            is EdifierControlRequest.SetGameMode ->
                report is EdifierGameModeFeatureState &&
                    report.enabled == request.enabled
            is EdifierControlRequest.SetEqPreset ->
                report is EdifierEqFeatureState &&
                    report.currentWireIndex == request.wireIndex
            is EdifierControlRequest.SetLdacMode ->
                report is EdifierLdacFeatureState && report.mode == request.mode
            else -> false
        }
        if (!confirmed) return
        queuedIntent = null
        queuedIntentDispatchedAtMs = 0L
        setTakeoverInProgress(false)
        ModuleLog.info(
            COMPONENT,
            "queued intent confirmed request=${queued.first.description()} " +
                "ageMs=${SystemClock.elapsedRealtime() - queued.second} " +
                "address=${maskBluetoothAddress(address)}",
        )
        if (intentNeedsFeedback) showToast(R.string.control_takeover_done)
        intentNeedsFeedback = false
        publishSnapshot()
    }

    /**
     * Dispatch the retained intent shortly after takeover, retrying while
     * the encode evidence (ANC dialect / scene group) is still landing.
     * The intent itself is cleared only by headset confirmation, expiry,
     * or exhausted dispatch while verifiably owned.
     */
    private fun scheduleQueuedIntentExecution() {
        if (!queuedExecutionActive.compareAndSet(false, true)) return
        scope.launch {
            try {
                delay(CoexistencePolicy.QUEUED_INTENT_SETTLE_MS)
                var attempts = 0
                while (!closed.get()) {
                    val queued = queuedIntent ?: break
                    // Dispatch grace: takeover just succeeded, so an
                    // intent that crossed its TTL during the final
                    // probe still executes (see policy).
                    if (CoexistencePolicy.queuedIntentExpiredBeyondGrace(
                            SystemClock.elapsedRealtime(), queued.second,
                        )
                    ) {
                        failQueuedIntent("expired")
                        break
                    }
                    if (queuedIntentDispatchedAtMs != 0L) break
                    if (channelUnavailable()) break
                    attempts++
                    ModuleLog.info(
                        COMPONENT,
                        "executing queued intent attempt=$attempts " +
                            "request=${queued.first.description()}",
                    )
                    executeInternal(queued.first, queuedRetry = true)
                    delay(CoexistencePolicy.QUEUED_INTENT_RETRY_MS)
                    if (queuedIntentDispatchedAtMs != 0L) break
                    if (attempts >=
                        CoexistencePolicy.QUEUED_INTENT_MAX_DISPATCH_ATTEMPTS
                    ) {
                        if (!channelUnavailable()) {
                            failQueuedIntent("dispatch-rejected")
                        }
                        break
                    }
                }
            } finally {
                queuedExecutionActive.set(false)
            }
        }
    }

    /** Takeover/reclaim confirmed: dispatch the retained intent promptly. */
    private fun onChannelTakenOver() {
        windowBaseAtMs = SystemClock.elapsedRealtime()
        if (reclaimPending) {
            // Nobody took our yield-window (or a local tap woke us early):
            // silent reclaim, no takeover event, no rendering flicker.
            reclaimPending = false
            forceTakeoverUntilMs = 0L
            logCoexistence(
                "reclaim",
                "reclaim after yield-window address=${maskBluetoothAddress(address)}",
                minIntervalMs = 0L,
            )
        } else if (!channelOccupied && !yieldedIdle) {
            if (queuedIntent == null) return
        } else {
            channelOccupied = false
            yieldedIdle = false
            forceTakeoverUntilMs = 0L
            playbackSuppressedUntilMs = 0L
            // Handshake just confirmed: this is the first moment the
            // published lifecycle may leave OTHER_DEVICE/接管中.
            updateLifecycle(
                privateTransport = PrivateTransportState.CONNECTED,
                protocolHandshake = adapter.readyHandshakeState(),
                controlOwnership = ControlOwnership.MODULE,
            )
            eventHistory.record(SessionEventKind.CONTROL_TAKEOVER, adapter.displayName)
            ModuleLog.info(
                COMPONENT,
                "control taken over waitedMs=" +
                    "${takeoverStartedAtMs.takeIf { it != 0L }?.let { SystemClock.elapsedRealtime() - it }} " +
                    "intentAgeMs=${queuedIntent?.let { SystemClock.elapsedRealtime() - it.second }} " +
                    "address=${maskBluetoothAddress(address)}",
            )
        }
        if (queuedIntent == null) {
            if (takeoverInProgress) {
                setTakeoverInProgress(false)
                publishSnapshot()
            }
            return
        }
        // Execute ~300ms after confirmation (not 1.5s: the holder's armed
        // reclaim races this), retrying dispatch while fresh evidence
        // lands; the intent clears only on headset confirmation.
        queuedIntentDispatchedAtMs = 0L
        scheduleQueuedIntentExecution()
    }

    @SuppressLint("MissingPermission")
    private fun cancelDiscoveryOnce() {
        runCatching {
            context.getSystemService(BluetoothManager::class.java)
                ?.adapter
                ?.takeIf { it.isDiscovering }
                ?.cancelDiscovery()
        }
    }

    private fun publishCachedSystemBattery() {
        val percent = BluetoothSystemBattery.cachedLevel(device)
        systemBatteryPercent = percent?.takeIf { it in 0..100 }
        if (externalControlApp == null &&
            adapter.effectiveBatterySource() == BatterySource.SYSTEM_AGGREGATE
        ) {
            adapter.onSystemBatteryChanged(percent)
        }
    }

    private suspend fun connectFirstTransport(): ConnectedTransport {
        return connectionCoordinator.run {
            connectFirstTransportSerially()
        }
    }

    private suspend fun connectFirstTransportSerially(): ConnectedTransport {
        var lastError: Throwable? = null
        // Probing a single-owner channel (force-takeover, reclaim after
        // our yield-window, or occupied re-probe) uses ONLY the primary
        // endpoint and a repeated minimal query. Trying the fallback
        // endpoint too, at the normal 150ms query pacing, stretched
        // each attempt to ~4.5s and phase-missed the holder's window
        // repeatedly (real-device log 2026-12-28 01:16, stale v0.7.2
        // Bluetooth process). The force-probe socket is long-lived
        // (2.5s handshake wait, query re-sent every 250ms) so it spans
        // the holder's release instant; the old ~1s connect/timeout
        // churn got zero frames for minutes (2026-12-28 02:02-02:05).
        // Each new attempt is still a fresh socket, in case only a new
        // connection can become owner.
        val probing = coexistence && (
            reclaimPending || channelOccupied ||
                CoexistencePolicy.forceTakeoverActive(
                    SystemClock.elapsedRealtime(), forceTakeoverUntilMs,
                )
            )
        val transports = if (probing) adapter.transports.take(1) else adapter.transports
        transports.forEach { transport ->
            currentCoroutineContext().ensureActive()
            if (externalControlApp != null) {
                throw CancellationException("vendor control owned by external app")
            }
            val candidate = try {
                channelFactory.create(context, device, transport)
            } catch (error: Throwable) {
                lastError = error
                return@forEach
            }
            var probeStarted = false
            val attemptStartedAtMs = SystemClock.elapsedRealtime()
            val framesAtStart = frameCounter
            var connectMs = -1L
            try {
                val job = currentCoroutineContext()
                synchronized(transportLock) {
                    job.ensureActive()
                    if (closed.get() || externalControlApp != null) throw CancellationException("session ended")
                    adapter.resetProtocolSession()
                    if (coexistence) {
                        // Keep cached rendering stable while probing:
                        // a snapshot published mid-attempt (tap,
                        // battery) must not show blanked features.
                        cachedEvidence?.let { cached ->
                            adapter.restoreCachedEvidence(
                                cached.capabilities, cached.noiseModes,
                                cached.features,
                            )
                        }
                    }
                    channel = candidate
                }
                // withIoDeadline closes the socket when it wins, which
                // is what unblocks a stuck BluetoothSocket.connect();
                // withTimeout + thread interrupt alone can leave the
                // connection cycle (and coordinator mutex) parked.
                candidate.withIoDeadline(
                    timeoutMs = if (probing) {
                        CoexistencePolicy.FORCE_CONNECT_TIMEOUT_MS
                    } else {
                        CONNECT_TIMEOUT_MS
                    },
                    operation = "vendor channel connect",
                ) { connect() }
                connectMs = SystemClock.elapsedRealtime() - attemptStartedAtMs
                if (!owns(candidate)) throw CancellationException("superseded connection")
                if (probing) {
                    // Do not publish CONNECTED before the handshake:
                    // every probe attempt flipped the lifecycle
                    // RECOVERING->CONNECTED->RECOVERING and the card
                    // flickered while OTHER_DEVICE/接管中 should render
                    // stably from cache. Reset only the internal
                    // handshake state (unpublished) so the await/repeat
                    // logic still requires fresh evidence; ownership
                    // flips to MODULE in onChannelTakenOver once the
                    // handshake confirms.
                    setLifecycle(
                        protocolHandshake = adapter.initialHandshakeState(),
                    )
                } else {
                    updateLifecycle(
                        privateTransport = PrivateTransportState.CONNECTED,
                        protocolHandshake = adapter.initialHandshakeState(),
                    )
                }
                probeStarted = true
                val initial = beginHandshake()
                val probeCommands = if (probing) {
                    adapter.coexistenceProbeCommands()
                } else {
                    emptyList()
                }
                sendCommands(
                    activeChannel = candidate,
                    commands = probeCommands.ifEmpty { initial.commands },
                    gapMs = if (probing) {
                        CoexistencePolicy.FORCE_INITIAL_COMMAND_GAP_MS
                    } else {
                        INITIAL_COMMAND_GAP_MS
                    },
                    description = if (probeCommands.isEmpty()) {
                        "adapter handshake"
                    } else {
                        "coexistence probe"
                    },
                )
                when (val handshake = initial.handshake) {
                    HandshakeResult.Ready, null -> return ConnectedTransport(candidate)
                    HandshakeResult.AwaitingEvidence -> {
                        awaitAcceptedHandshake(
                            candidate,
                            repeatCommands = if (probing) {
                                probeCommands.ifEmpty { initial.commands }
                            } else {
                                emptyList()
                            },
                        )
                        if (probeCommands.isNotEmpty()) {
                            // Probe reply confirmed ownership; now fetch
                            // the full initial state the probe skipped.
                            sendCommands(
                                activeChannel = candidate,
                                commands = initial.commands,
                                gapMs = CoexistencePolicy.FORCE_INITIAL_COMMAND_GAP_MS,
                                description = "adapter handshake",
                            )
                        }
                    }
                    is HandshakeResult.Replace -> applyReplacement(handshake, candidate)
                    HandshakeResult.Rejected -> {
                        eventHistory.record(SessionEventKind.PROTOCOL_REJECTED, adapter.displayName)
                        throw IOException("adapter handshake rejected")
                    }
                }
                if (probing) {
                    logCoexistence(
                        "force-probe",
                        "force probe result=ok endpoint=${transport.id} " +
                            "connectMs=$connectMs " +
                            "totalMs=${SystemClock.elapsedRealtime() - attemptStartedAtMs} " +
                            "frames=${frameCounter - framesAtStart} " +
                            "address=${maskBluetoothAddress(address)}",
                        minIntervalMs = 0L,
                    )
                }
                return ConnectedTransport(candidate)
            } catch (error: Throwable) {
                candidate.close()
                synchronized(transportLock) {
                    if (channel === candidate) {
                        channel = null
                        adapter.resetProtocolSession()
                    }
                }
                if (error is CancellationException &&
                    (!currentCoroutineContext().isActive || closed.get())
                ) {
                    throw error
                }
                lastError = error
                if (probeStarted && externalControlApp == null) {
                    eventHistory.record(SessionEventKind.PROBE_FAILED, adapter.displayName)
                }
                if (probing) {
                    logCoexistence(
                        "force-probe",
                        "force probe result=fail endpoint=${transport.id} " +
                            "connectMs=$connectMs " +
                            "totalMs=${SystemClock.elapsedRealtime() - attemptStartedAtMs} " +
                            "frames=${frameCounter - framesAtStart} " +
                            "error=${error.javaClass.simpleName}:${error.message} " +
                            "address=${maskBluetoothAddress(address)}",
                        minIntervalMs = 10_000L,
                    )
                }
                ModuleLog.debug(
                    COMPONENT,
                    "transport ${transport.id} failed: " +
                        "${error.javaClass.simpleName}:${error.message ?: "<no-message>"}",
                )
            }
        }
        throw IOException("all vendor-channel endpoints failed", lastError)
    }

    private suspend fun awaitAcceptedHandshake(
        candidate: EarbudChannel,
        repeatCommands: List<ByteArray> = emptyList(),
    ) = candidate.withIoDeadline(
        timeoutMs = when {
            coexistence && reclaimPending ->
                CoexistencePolicy.RECLAIM_HANDSHAKE_TIMEOUT_MS
            coexistence && (channelOccupied ||
                CoexistencePolicy.forceTakeoverActive(
                    SystemClock.elapsedRealtime(), forceTakeoverUntilMs,
                )) -> CoexistencePolicy.FORCE_HANDSHAKE_TIMEOUT_MS
            else -> PROTOCOL_HANDSHAKE_TIMEOUT_MS
        },
        operation = "protocol handshake",
    ) {
        // Re-send the probe query inside the wait: the first query may
        // have landed while the peer still held the channel and been
        // silently ignored; a window opening mid-attempt must still
        // see a fresh query on this socket. Writes are frame-atomic,
        // so interleaving with adapter responses is protocol-safe.
        val repeater = if (repeatCommands.isEmpty()) {
            null
        } else {
            scope.launch {
                while (isActive && !lifecycle.protocolReady && owns(candidate)) {
                    delay(CoexistencePolicy.PROBE_QUERY_REPEAT_MS)
                    if (lifecycle.protocolReady || !owns(candidate)) break
                    runCatching {
                        sendCommands(
                            activeChannel = candidate,
                            commands = repeatCommands,
                            gapMs = CoexistencePolicy.FORCE_INITIAL_COMMAND_GAP_MS,
                            description = "coexistence probe repeat",
                        )
                    }
                }
            }
        }
        try {
            val buffer = ByteArray(READ_BUFFER_SIZE)
            while (true) {
                val packet = read(buffer) ?: throw IOException("vendor channel ended before protocol handshake")
                offerAdapterBytes(candidate, packet.bytes, packet.route)
                if (lifecycle.protocolReady) return@withIoDeadline
            }
        } finally {
            repeater?.cancel()
        }
    }

    private suspend fun readFrames(
        activeChannel: EarbudChannel,
    ) {
        val buffer = ByteArray(READ_BUFFER_SIZE)
        while (currentCoroutineContext().isActive && !closed.get()) {
            val packet = activeChannel.read(buffer) ?: return
            offerAdapterBytes(activeChannel, packet.bytes, packet.route)
        }
    }

    private fun owns(activeChannel: EarbudChannel): Boolean =
        channel === activeChannel && !closed.get() && externalControlApp == null

    private suspend fun offerAdapterBytes(
        activeChannel: EarbudChannel,
        bytes: ByteArray,
        route: String? = null,
    ): AdapterIoResult = transactionMutex.withLock {
        if (!owns(activeChannel)) throw CancellationException("stale vendor frame")
        lastFrameAtMs = SystemClock.elapsedRealtime()
        frameCounter++
        ModuleLog.debug(COMPONENT) {
            "received endpoint=${activeChannel.endpointId} route=${route ?: "primary"} bytes=${bytes.toHex()}"
        }
        val receivingAdapter = adapter
        val result = receivingAdapter.receive(bytes, route)
        if (result.commands.isNotEmpty()) {
            sendCommands(
                activeChannel = activeChannel,
                commands = result.commands,
                gapMs = 0L,
                description = "adapter response",
            )
        }
        result.unknownFrames.forEach(::logUnknownFrame)
        var publishRequired = result.stateChanged
        when (val handshake = result.handshake) {
            HandshakeResult.Ready -> {
                markPrivateProtocolConfirmed()
                publishRequired = setLifecycle(
                    protocolHandshake = adapter.readyHandshakeState(),
                ) || publishRequired
            }

            HandshakeResult.Rejected -> {
                setLifecycle(protocolHandshake = ProtocolHandshakeState.REJECTED)
                publishSnapshot()
                throw IOException("protocol rejected active adapter")
            }

            is HandshakeResult.Replace -> {
                applyReplacement(handshake, activeChannel)
                privateProtocolEverConfirmed = true
                publishRequired = true
                when (handshake.activation) {
                    AdapterActivation.KEEP_CHANNEL_READY -> {
                        publishRequired = setLifecycle(
                            protocolHandshake = adapter.readyHandshakeState(),
                        ) || publishRequired
                    }

                    AdapterActivation.RESTART_ON_CURRENT_CHANNEL -> {
                        publishRequired = setLifecycle(
                            protocolHandshake = adapter.initialHandshakeState(),
                        ) || publishRequired
                        val restart = beginHandshake()
                        sendCommands(
                            activeChannel,
                            restart.commands,
                            INITIAL_COMMAND_GAP_MS,
                            "replacement handshake",
                        )
                        when (restart.handshake) {
                            HandshakeResult.Ready, null -> {
                                publishRequired = setLifecycle(
                                    protocolHandshake = adapter.readyHandshakeState(),
                                ) || publishRequired
                            }

                            HandshakeResult.AwaitingEvidence -> Unit
                            HandshakeResult.Rejected -> {
                                setLifecycle(protocolHandshake = ProtocolHandshakeState.REJECTED)
                                publishSnapshot()
                                throw IOException("replacement adapter handshake rejected")
                            }

                            is HandshakeResult.Replace ->
                                throw IOException("nested adapter replacement is not supported")
                        }
                    }

                    AdapterActivation.RECONNECT ->
                        throw IOException("adapter replacement requires reconnect")
                }
            }

            HandshakeResult.AwaitingEvidence, null -> Unit
        }
        if (adapter === receivingAdapter) {
            applyAdapterEffects(
                activeChannel = activeChannel,
                expectedAdapter = receivingAdapter,
                effects = result.effects,
            )
        }
        val observations = result.batteryObservations.takeIf {
            channel === activeChannel && lifecycle.protocolReady && externalControlApp == null
        }.orEmpty()
        if (channel === activeChannel && lifecycle.protocolReady && externalControlApp == null) {
            result.acceptedFeatureReports.forEach { report ->
                if (report is NoiseModeFeatureState) eventHistory.observeMode(report.mode)
                if (coexistence) confirmQueuedIntent(report)
            }
        }
        if (publishRequired || observations.isNotEmpty()) publishSnapshot(observations)
        result
    }

    private fun applyReplacement(
        replacement: HandshakeResult.Replace,
        activeChannel: EarbudChannel,
    ) {
        if (channel !== activeChannel) throw CancellationException("stale adapter replacement")
        stateRequests.cancelAll("adapter replaced")
        eventHistory.record(SessionEventKind.ADAPTER_CHANGED, replacement.adapter.displayName, adapter.displayName)
        adapter = replacement.adapter
        ControlAppCatalog.activeOwner(adapter.controlApps, activeControlAppPackages)
            ?.takeIf { externalControlEnabled }
            ?.let { owner ->
                yieldToControlApp(owner)
                throw CancellationException("replacement adapter yielded to external app")
            }
    }

    private fun markPrivateProtocolConfirmed() {
        if (adapter.transportReadiness == TransportReadiness.PROTOCOL_HANDSHAKE) {
            privateProtocolEverConfirmed = true
        }
    }

    private fun beginHandshake(): AdapterIoResult {
        eventHistory.record(SessionEventKind.PROBE_STARTED, adapter.displayName)
        return adapter.beginHandshake()
    }

    /** Executes an Adapter-owned fallback without embedding vendor knowledge in the session. */
    private fun applyInitialProtocolFallback(): Boolean {
        if (privateProtocolEverConfirmed) return false
        val previous = adapter
        val fallback = when (val resolution = previous.resolveInitialProtocolFailure()) {
            InitialProtocolFailureResolution.KeepDormant -> return false
            is InitialProtocolFailureResolution.FallbackTo -> resolution.adapter
        }
        require(!fallback.privateProtocolRequired) {
            "Initial protocol fallback must not require another private transport"
        }
        fallback.adoptRuntimeState(previous.runtimeState())
        adapter = fallback
        eventHistory.record(SessionEventKind.ADAPTER_FALLBACK, fallback.displayName, previous.displayName)
        publishCachedSystemBattery()
        updateLifecycle(
            privateTransport = PrivateTransportState.NOT_REQUIRED,
            protocolHandshake = ProtocolHandshakeState.NOT_REQUIRED,
        )
        ModuleLog.debug(
            COMPONENT,
            "adapter fallback ${previous.id} -> ${fallback.id} " +
                "address=${maskBluetoothAddress(address)}",
        )
        return true
    }

    private fun updateLifecycle(
        systemProfile: SystemProfileState = lifecycle.systemProfile,
        privateTransport: PrivateTransportState = lifecycle.privateTransport,
        protocolHandshake: ProtocolHandshakeState = lifecycle.protocolHandshake,
        controlOwnership: ControlOwnership = lifecycle.controlOwnership,
        externalControlApp: ControlAppSpec? = lifecycle.externalControlApp,
    ) {
        if (
            setLifecycle(
                systemProfile,
                privateTransport,
                protocolHandshake,
                controlOwnership,
                externalControlApp,
            )
        ) publishSnapshot()
    }

    private fun setLifecycle(
        systemProfile: SystemProfileState = lifecycle.systemProfile,
        privateTransport: PrivateTransportState = lifecycle.privateTransport,
        protocolHandshake: ProtocolHandshakeState = lifecycle.protocolHandshake,
        controlOwnership: ControlOwnership = lifecycle.controlOwnership,
        externalControlApp: ControlAppSpec? = lifecycle.externalControlApp,
    ): Boolean {
        val next = DeviceLifecycle(
            systemProfile = systemProfile,
            privateTransport = privateTransport,
            protocolHandshake = protocolHandshake,
            controlOwnership = controlOwnership,
            externalControlApp = externalControlApp,
        )
        if (next == lifecycle) return false
        val previous = lifecycle
        lifecycle = next
        if (next.controlOwnership != previous.controlOwnership || next.externalControlApp != previous.externalControlApp) {
            when (next.controlOwnership) {
                ControlOwnership.EXTERNAL_APP -> eventHistory.record(
                    SessionEventKind.CONTROL_YIELDED,
                    (next.externalControlApp ?: previous.externalControlApp)?.displayName,
                )
                ControlOwnership.MODULE -> if (
                    previous.controlOwnership == ControlOwnership.EXTERNAL_APP
                ) {
                    eventHistory.record(
                        SessionEventKind.CONTROL_RESUMED,
                        previous.externalControlApp?.displayName,
                    )
                }
                // Occupied/yielded/takeover events are recorded by the
                // coexistence paths themselves, with better context.
                ControlOwnership.OTHER_DEVICE, ControlOwnership.YIELDED_IDLE -> Unit
            }
        }
        if (next.protocolHandshake != previous.protocolHandshake) {
            when (next.protocolHandshake) {
                ProtocolHandshakeState.CONFIRMED -> {
                    eventHistory.record(SessionEventKind.PROTOCOL_CONFIRMED, adapter.displayName)
                    if (coexistence) onChannelTakenOver()
                }
                ProtocolHandshakeState.REJECTED -> eventHistory.record(SessionEventKind.PROTOCOL_REJECTED, adapter.displayName)
                else -> Unit
            }
        }
        if (next.privateTransport != previous.privateTransport) {
            when (next.privateTransport) {
                PrivateTransportState.RECOVERING -> eventHistory.record(SessionEventKind.CONTROL_RECOVERING)
                PrivateTransportState.DORMANT -> eventHistory.record(SessionEventKind.CONTROL_DORMANT)
                else -> Unit
            }
        }
        return true
    }

    private fun publishSnapshot(batteryObservations: List<EarbudBattery> = emptyList()) {
        if (coexistence && lifecycle.protocolReady &&
            adapter.effectiveCapabilities().noiseControl
        ) {
            val evidence = CachedDeviceEvidence(
                adapterId = adapter.id,
                capabilities = adapter.effectiveCapabilities(),
                noiseModes = adapter.effectiveSupportedNoiseModes(),
                features = adapter.runtimeState().features,
                savedAtMillis = System.currentTimeMillis(),
            )
            val previous = cachedEvidence
            if (previous == null ||
                previous.capabilities != evidence.capabilities ||
                previous.noiseModes != evidence.noiseModes ||
                previous.features != evidence.features
            ) {
                cachedEvidence = evidence
                evidenceCache.save(address, evidence)
            }
        }
        listener.onSnapshotChanged(this, snapshot(), batteryObservations)
    }

    private suspend fun sendCommands(
        activeChannel: EarbudChannel,
        commands: List<ByteArray>,
        gapMs: Long,
        description: String,
    ) {
        val writer = adapter
        val writes = writer.routeCommands(commands)
        writeCommandSequence(writes, gapMs, isCurrent = { owns(activeChannel) && adapter === writer }) { packet ->
            val unconfirmed = writeAdapterCommand(writer, activeChannel, packet)
            ModuleLog.debug(COMPONENT) {
                val outcome = if (unconfirmed == null) "wrote" else "unconfirmed GATT status=${unconfirmed.status}"
                "$description $outcome route=${packet.route ?: "primary"} bytes=${packet.bytes.toHex()}"
            }
        }
    }

    /** Executes ordered Adapter effects while retaining all timer and transport ownership. */
    private fun applyAdapterEffects(
        activeChannel: EarbudChannel,
        expectedAdapter: EarbudAdapter,
        effects: List<AdapterEffect>,
    ) {
        effects.forEach { effect ->
            when (effect) {
                is AdapterEffect.RequestState -> {
                    stateRequests.request(
                        featureId = effect.pendingKey,
                        delayMs = effect.delayMs,
                        task = {
                            transactionMutex.withLock {
                                currentCoroutineContext().ensureActive()
                                if (!owns(activeChannel) || adapter !== expectedAdapter) return@withLock
                                val commands = expectedAdapter.queryState(effect.featureId)
                                if (commands.isEmpty()) {
                                    ModuleLog.debug(
                                        COMPONENT,
                                        "state request produced no command feature=${effect.featureId}",
                                    )
                                    return@withLock
                                }
                                sendCommands(
                                    activeChannel = activeChannel,
                                    commands = commands,
                                    gapMs = COMMAND_GAP_MS,
                                    description = "state request ${effect.featureId}",
                                )
                            }
                        },
                        onFailure = { error ->
                            ModuleLog.warn(
                                COMPONENT,
                                "state request failed feature=${effect.featureId}",
                                error,
                            )
                            activeChannel.close()
                        },
                    )
                    ModuleLog.debug(
                        COMPONENT,
                        "state request scheduled feature=${effect.featureId} " +
                            "delay=${effect.delayMs}ms",
                    )
                }

                is AdapterEffect.ResendControl -> {
                    // Same pending-key timer slot as state requests: confirmation
                    // or a newer user request replaces/cancels this resend, and
                    // the adapter itself refuses a superseded request at fire time.
                    stateRequests.request(
                        featureId = effect.pendingKey,
                        delayMs = effect.delayMs,
                        task = {
                            transactionMutex.withLock {
                                currentCoroutineContext().ensureActive()
                                if (!owns(activeChannel) || adapter !== expectedAdapter) return@withLock
                                val result = expectedAdapter.encodeControlRetry(effect.request)
                                if (!result.accepted) {
                                    ModuleLog.debug(
                                        COMPONENT,
                                        "control resend skipped (superseded) " +
                                            "request=${effect.request.javaClass.simpleName}",
                                    )
                                    return@withLock
                                }
                                val policy = expectedAdapter.controlPolicy(effect.request)
                                sendCommands(
                                    activeChannel = activeChannel,
                                    commands = result.commands,
                                    gapMs = policy.commandGapMs,
                                    description = "control resend " +
                                        effect.request.javaClass.simpleName,
                                )
                                if (result.readback.isNotEmpty()) {
                                    delay(policy.readbackDelayMs)
                                    sendCommands(
                                        activeChannel = activeChannel,
                                        commands = result.readback,
                                        gapMs = COMMAND_GAP_MS,
                                        description = "control resend readback",
                                    )
                                }
                            }
                        },
                        onFailure = { error ->
                            ModuleLog.warn(
                                COMPONENT,
                                "control resend failed request=" +
                                    effect.request.javaClass.simpleName,
                                error,
                            )
                            activeChannel.close()
                        },
                    )
                    ModuleLog.debug(
                        COMPONENT,
                        "control resend scheduled key=${effect.pendingKey} " +
                            "request=${effect.request.javaClass.simpleName} " +
                            "delay=${effect.delayMs}ms",
                    )
                }

                is AdapterEffect.CancelStateRequest -> {
                    stateRequests.cancel(
                        featureId = effect.featureId,
                        reason = "adapter accepted state report",
                    )
                }
            }
        }
    }

    private fun clearTransport() {
        stateRequests.cancelAll("vendor channel cleared")
        val oldChannel = synchronized(transportLock) {
            channel.also {
                channel = null
                adapter.resetProtocolSession()
                cachedEvidence?.takeIf { coexistence }?.let { cached ->
                    adapter.restoreCachedEvidence(
                        cached.capabilities, cached.noiseModes, cached.features,
                    )
                }
                if (adapter.effectiveBatterySource() == BatterySource.SYSTEM_AGGREGATE &&
                    !coexistence
                ) {
                    adapter.onSystemBatteryChanged(systemBatteryPercent)
                }
            }
        }
        oldChannel?.close()
    }

    private fun yieldToControlApp(owner: ControlAppSpec) {
        if (closed.get()) return
        queuedIntent = null
        queuedIntentDispatchedAtMs = 0L
        setTakeoverInProgress(false)
        channelOccupied = false
        yieldedIdle = false
        yieldWindowOpen = false
        reclaimPending = false
        forceTakeoverUntilMs = 0L
        playbackSuppressedUntilMs = 0L
        wakeUp()
        externalControlApp = owner
        synchronized(connectionJobLock) {
            connectionJob.also { connectionJob = null }
        }?.cancel(CancellationException("vendor control yielded to ${owner.packageName}"))
        clearTransport()
        updateLifecycle(
            privateTransport = PrivateTransportState.NOT_REQUIRED,
            protocolHandshake = ProtocolHandshakeState.NOT_REQUIRED,
            controlOwnership = ControlOwnership.EXTERNAL_APP,
            externalControlApp = owner,
        )
        ModuleLog.debug(
            COMPONENT,
            "yielded vendor control to ${owner.packageName} " +
                "address=${maskBluetoothAddress(address)}",
        )
    }

    private fun resumeModuleControl(previousOwner: ControlAppSpec?) {
        if (closed.get() || externalControlApp == null) return
        externalControlApp = null
        updateLifecycle(
            privateTransport = if (adapter.privateProtocolRequired) {
                PrivateTransportState.IDLE
            } else {
                PrivateTransportState.NOT_REQUIRED
            },
            protocolHandshake = adapter.initialHandshakeState(),
            controlOwnership = ControlOwnership.MODULE,
            externalControlApp = null,
        )
        ModuleLog.debug(
            COMPONENT,
            "resuming vendor control after ${previousOwner?.packageName ?: "external app"} " +
                "address=${maskBluetoothAddress(address)}",
        )
        if (adapter.privateProtocolRequired) {
            requestConnection()
        } else {
            publishCachedSystemBattery()
            publishSnapshot()
        }
    }

    private fun logUnknownFrame(event: ProtocolEvent.UnknownFrame) {
        if (!ModuleSettingsRuntime.current.diagnosticLogging) return
        if (!unknownFrames.accept(event.vendor, event.command, SystemClock.elapsedRealtime(),
                ModuleSettingsRuntime.diagnosticSession)) return
        ModuleLog.debug(COMPONENT) {
            "unmapped frame vendor=%04X command=%04X bytes=%d".format(event.vendor, event.command, event.payloadSize)
        }
    }

    private fun ControlRequest.description(): String =
        javaClass.simpleName.ifBlank { "ControlRequest" }

    private fun isControlPacingReady(cooldownMs: Long): Boolean {
        if (cooldownMs <= 0L) return true
        val now = SystemClock.elapsedRealtime()
        return synchronized(controlPacingLock) {
            if (lastControlAt != Long.MIN_VALUE && now - lastControlAt < cooldownMs) {
                false
            } else {
                lastControlAt = now
                true
            }
        }
    }

    private fun ByteArray.toHex(): String =
        joinToString(separator = " ") { "%02X".format(it.toInt() and 0xFF) }

    private fun EarbudAdapter.initialHandshakeState(): ProtocolHandshakeState =
        if (privateProtocolRequired && transportReadiness == TransportReadiness.PROTOCOL_HANDSHAKE) {
            ProtocolHandshakeState.PENDING
        } else {
            ProtocolHandshakeState.NOT_REQUIRED
        }

    private fun EarbudAdapter.readyHandshakeState(): ProtocolHandshakeState =
        if (privateProtocolRequired && transportReadiness == TransportReadiness.PROTOCOL_HANDSHAKE) {
            ProtocolHandshakeState.CONFIRMED
        } else {
            ProtocolHandshakeState.NOT_REQUIRED
        }

    private companion object {
        data class ConnectedTransport(
            val channel: EarbudChannel,
        )

        const val COMPONENT = "DeviceSession"
        const val CONNECT_TIMEOUT_MS = 60_000L
        const val PROTOCOL_HANDSHAKE_TIMEOUT_MS = 2_500L
        const val INITIAL_COMMAND_GAP_MS = 150L
        const val COMMAND_GAP_MS = 120L
        const val REFRESH_COALESCE_MS = 1_500L
        const val READ_BUFFER_SIZE = 1_024
    }
}
