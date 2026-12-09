package com.curseyoubuild.sdk.internal

import android.util.Log
import com.curseyoubuild.protocol.CybProtocol
import com.curseyoubuild.sdk.internal.http.HttpParseException
import com.curseyoubuild.sdk.internal.http.HttpRequestParser
import com.curseyoubuild.sdk.internal.http.HttpResponse
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Loopback HTTP server hosting the MCP endpointplus the REST alias.
 *
 * Binds to 127.0.0.1 only, so the debug surface is not reachable from the network — an attacker on
 * the same Wi-Fi cannot reach it, and only processes on the device can (which the token then gates).
 */
internal class CybHttpServer(
    private val installation: CybInstallation,
    private val dispatcher: CybToolDispatcher,
) {

    private companion object {
        const val TAG = "CurseYouBuild"
        const val WORKER_THREADS = 4
        const val ACCEPT_TIMEOUT_MS = 1000
        const val READ_TIMEOUT_MS = 15000
    }

    private val router = CybRouter(installation, dispatcher)
    private val threadCounter = AtomicInteger()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    private var executor: ExecutorService? = null

    val isRunning: Boolean
        get() = serverSocket?.isClosed == false

    /** Binds and starts accepting. Returns the bound port. */
    fun start(): Int {
        val candidates = if (installation.config.allowPortFallback) {
            val preferred = installation.config.port
            listOf(preferred) + CybProtocol.PORTS.filter { it != preferred }
        } else {
            listOf(installation.config.port)
        }

        var lastError: IOException? = null
        for (port in candidates) {
            try {
                val socket = ServerSocket()
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(InetAddress.getByName(CybProtocol.LOOPBACK_HOST), port), 16)
                socket.soTimeout = ACCEPT_TIMEOUT_MS
                serverSocket = socket
                startAcceptLoop(socket)
                return port
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw IOException("no free port in ${CybProtocol.PORTS}", lastError)
    }

    fun stop() {
        val socket = serverSocket
        serverSocket = null
        runCatching { socket?.close() }
        acceptThread?.interrupt()
        acceptThread = null
        executor?.shutdownNow()
        executor = null
    }

    private fun startAcceptLoop(socket: ServerSocket) {
        val pool = Executors.newFixedThreadPool(WORKER_THREADS) { runnable ->
            Thread(runnable, "cyb-http-${threadCounter.incrementAndGet()}").apply { isDaemon = true }
        }
        executor = pool

        val thread = Thread({
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    break
                }
                runCatching { pool.execute { serve(client) } }
                    .onFailure { runCatching { client.close() } }
            }
        }, "cyb-http-accept")
        thread.isDaemon = true
        acceptThread = thread
        thread.start()
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = READ_TIMEOUT_MS
            client.tcpNoDelay = true
            val input = BufferedInputStream(client.getInputStream(), 8192)
            val output = BufferedOutputStream(client.getOutputStream(), 8192)

            val response = try {
                val request = HttpRequestParser.read(input) ?: return
                router.handle(request)
            } catch (e: HttpParseException) {
                HttpResponse.error(e.status, e.code, e.message ?: "malformed request")
            } catch (e: IOException) {
                return
            }

            output.write(HttpRequestParser.encodeResponse(response))
            output.flush()
        } catch (e: IOException) {
            Log.w(TAG, "connection failed: ${e.message}")
        } finally {
            runCatching { client.close() }
        }
    }
}
