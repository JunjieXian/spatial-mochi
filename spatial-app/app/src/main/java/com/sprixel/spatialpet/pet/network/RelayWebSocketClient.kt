package com.sprixel.spatialpet.pet.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

enum class RelayConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
}

interface RelayTransport {
    fun connect(
        url: String,
        pingIntervalMs: Long,
        listener: RelayTransportListener,
    ): RelaySocketHandle

    fun shutdown() {}
}

interface RelayTransportListener {
    fun onOpen()

    fun onMessage(text: String)

    fun onClosed(code: Int, reason: String)

    fun onFailure(error: Throwable?)
}

interface RelaySocketHandle {
    fun send(text: String): Boolean

    fun close(code: Int = NORMAL_CLOSE_CODE, reason: String = "client_close")

    companion object {
        const val NORMAL_CLOSE_CODE: Int = 1000
    }
}

/**
 * Default [RelayTransport] backed by OkHttp WebSocket with protocol-level `pingInterval`.
 */
class OkHttpRelayTransport(
    private val baseClient: OkHttpClient = OkHttpClient(),
) : RelayTransport {
    override fun connect(
        url: String,
        pingIntervalMs: Long,
        listener: RelayTransportListener,
    ): RelaySocketHandle {
        val client =
            baseClient.newBuilder()
                .pingInterval(pingIntervalMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                .build()
        val request = Request.Builder().url(url).build()
        val webSocket =
            client.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        listener.onOpen()
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        listener.onMessage(text)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        val replyCode = if (code == 1005) RelaySocketHandle.NORMAL_CLOSE_CODE else code
                        webSocket.close(replyCode, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        listener.onClosed(code, reason)
                    }

                    override fun onFailure(
                        webSocket: WebSocket,
                        t: Throwable,
                        response: Response?,
                    ) {
                        listener.onFailure(t)
                    }
                },
            )
        return object : RelaySocketHandle {
            override fun send(text: String): Boolean = webSocket.send(text)

            override fun close(code: Int, reason: String) {
                // Page disposal must also release upgraded sockets whose peer never replies.
                webSocket.cancel()
            }
        }
    }

    override fun shutdown() {
        runCatching { baseClient.dispatcher.cancelAll() }
        runCatching { baseClient.dispatcher.executorService.shutdown() }
        runCatching { baseClient.connectionPool.evictAll() }
    }
}

/**
 * WebSocket client with exponential backoff reconnect and clean lifecycle shutdown.
 */
class RelayWebSocketClient(
    config: RelayConfig,
    private val scope: CoroutineScope,
    private val transport: RelayTransport = OkHttpRelayTransport(),
    private val onOpen: () -> Unit = {},
    private val onDisconnected: () -> Unit = {},
    private val onTextMessage: (String) -> Unit = {},
    private val logger: (String) -> Unit = {},
) {
    private val lock = Any()

    @Volatile
    private var currentConfig: RelayConfig = config

    private val _connectionState = MutableStateFlow(RelayConnectionState.DISCONNECTED)
    val connectionState: StateFlow<RelayConnectionState> = _connectionState.asStateFlow()

    private val _currentServerUrl = MutableStateFlow(config.serverUrl)
    val currentServerUrl: StateFlow<String> = _currentServerUrl.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var activeHandle: RelaySocketHandle? = null
    private var reconnectJob: Job? = null
    private var generation: Long = 0L
    private var reconnectAttempt: Int = 0
    private var manuallyDisconnected: Boolean = false
    private var closed: Boolean = false

    fun connect() {
        val configSnapshot = currentConfig
        if (!configSnapshot.enabled) {
            logger("Relay client disabled by config.")
            return
        }
        synchronized(lock) {
            if (closed || !scope.isActive) return
            if (_connectionState.value != RelayConnectionState.DISCONNECTED) return
            manuallyDisconnected = false
            reconnectJob?.cancel()
            reconnectJob = null
            openSocketLocked()
        }
    }

    /**
     * Replaces the active [RelayConfig] at runtime, cleanly tearing down any existing socket and
     * either reconnecting immediately to the new endpoint or staying disconnected when disabled.
     */
    fun updateConfig(newConfig: RelayConfig) {
        val handleToClose: RelaySocketHandle?
        synchronized(lock) {
            currentConfig = newConfig
            _currentServerUrl.value = newConfig.serverUrl
            _lastError.value = null
            if (closed) return

            generation++
            reconnectAttempt = 0
            reconnectJob?.cancel()
            reconnectJob = null
            handleToClose = activeHandle
            activeHandle = null

            val wasConnectedOrConnecting = _connectionState.value != RelayConnectionState.DISCONNECTED
            if (newConfig.enabled && scope.isActive) {
                manuallyDisconnected = false
                if (wasConnectedOrConnecting) {
                    _connectionState.value = RelayConnectionState.DISCONNECTED
                    onDisconnected()
                }
                openSocketLocked()
            } else {
                manuallyDisconnected = true
                _connectionState.value = RelayConnectionState.DISCONNECTED
                if (wasConnectedOrConnecting) onDisconnected()
            }
        }
        runCatching { handleToClose?.close() }
    }

    fun sendText(text: String): Boolean {
        val handle =
            synchronized(lock) {
                if (closed || _connectionState.value != RelayConnectionState.CONNECTED) {
                    return false
                }
                activeHandle
            } ?: return false
        return runCatching { handle.send(text) }.getOrDefault(false)
    }

    fun disconnect() {
        val handleToClose: RelaySocketHandle?
        synchronized(lock) {
            manuallyDisconnected = true
            generation++
            reconnectAttempt = 0
            reconnectJob?.cancel()
            reconnectJob = null
            handleToClose = activeHandle
            activeHandle = null
            _lastError.value = null
            val wasConnectedOrConnecting = _connectionState.value != RelayConnectionState.DISCONNECTED
            _connectionState.value = RelayConnectionState.DISCONNECTED
            if (wasConnectedOrConnecting) onDisconnected()
        }
        runCatching { handleToClose?.close() }
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        try {
            disconnect()
        } finally {
            runCatching { transport.shutdown() }
        }
    }

    private fun openSocketLocked() {
        val configSnapshot = currentConfig
        val socketGen = ++generation
        _connectionState.value = RelayConnectionState.CONNECTING
        var opened = false
        fun notifyOpen() {
            if (!opened || activeHandle == null ||
                _connectionState.value != RelayConnectionState.CONNECTING) return
            reconnectAttempt = 0
            _lastError.value = null
            _connectionState.value = RelayConnectionState.CONNECTED
            onOpen()
        }
        val listener =
            object : RelayTransportListener {
                override fun onOpen() {
                    synchronized(lock) {
                        if (socketGen != generation || closed || !scope.isActive) return
                        opened = true
                        notifyOpen()
                    }
                }

                override fun onMessage(text: String) {
                    synchronized(lock) {
                        if (socketGen == generation && !closed && scope.isActive &&
                            _connectionState.value == RelayConnectionState.CONNECTED) {
                            onTextMessage(text)
                        }
                    }
                }

                override fun onClosed(code: Int, reason: String) {
                    handleDisconnect(socketGen, "closed ($code: $reason)")
                }

                override fun onFailure(error: Throwable?) {
                    handleDisconnect(socketGen, "failure (${error?.message ?: "unknown"})")
                }
            }

        val handle =
            runCatching {
                transport.connect(configSnapshot.serverUrl, configSnapshot.pingIntervalMs, listener)
            }.getOrElse { error ->
                handleDisconnect(socketGen, "connect error (${error.message})")
                return
            }

        if (socketGen == generation && !closed && !manuallyDisconnected) {
            activeHandle = handle
            notifyOpen()
        } else {
            runCatching { handle.close() }
        }
    }

    private fun handleDisconnect(
        socketGen: Long,
        reason: String,
    ) {
        synchronized(lock) {
            if (socketGen != generation || closed) return
            generation++
            activeHandle = null
            _lastError.value = reason
            _connectionState.value = RelayConnectionState.DISCONNECTED
            logger("Relay disconnected: $reason")
            onDisconnected()
            if (_connectionState.value == RelayConnectionState.DISCONNECTED) {
                scheduleReconnectLocked()
            }
        }
    }

    private fun scheduleReconnectLocked() {
        val configSnapshot = currentConfig
        if (closed || manuallyDisconnected || !configSnapshot.enabled || !scope.isActive) return
        reconnectJob?.cancel()
        val exponent = reconnectAttempt.coerceAtMost(MAX_BACKOFF_SHIFT)
        val multiplier = 1L shl exponent
        val delayMs = if (configSnapshot.reconnectMinMs > configSnapshot.reconnectMaxMs / multiplier) {
            configSnapshot.reconnectMaxMs
        } else {
            configSnapshot.reconnectMinMs * multiplier
        }
        reconnectAttempt++
        val scheduledGen = generation
        reconnectJob =
            scope.launch {
                delay(delayMs)
                synchronized(lock) {
                    if (scheduledGen != generation || closed || manuallyDisconnected || !scope.isActive) {
                        return@launch
                    }
                    if (_connectionState.value == RelayConnectionState.DISCONNECTED && currentConfig.enabled) {
                        openSocketLocked()
                    }
                }
            }
    }

    private companion object {
        private const val MAX_BACKOFF_SHIFT: Int = 20
    }
}
