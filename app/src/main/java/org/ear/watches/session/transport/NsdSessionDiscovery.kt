package org.ear.watches.session.transport

import org.ear.watches.session.protocol.SessionSecret
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import org.ear.watches.util.bestEffort

/**
 * Makes a hosted session findable on the local network with DNS-SD (mDNS), and finds it from
 * clients. The service instance name contains the session ID, so a client looks for exactly the
 * session from the QR code even if several coaches host sessions on the same Wi-Fi.
 */
class NsdSessionDiscovery(context: Context) {

    private val nsdManager = context.applicationContext.getSystemService(NsdManager::class.java)

    /** Registered advertisement; [close] removes it from the network. */
    inner class Advertisement internal constructor(private val listener: NsdManager.RegistrationListener) : AutoCloseable {
        override fun close() {
            bestEffort { nsdManager.unregisterService(listener) }
        }
    }

    /** Advertises [sessionId] on [port]. @throws IOException if registration fails. */
    suspend fun advertise(sessionId: String, port: Int): Advertisement {
        val info = NsdServiceInfo().apply {
            serviceName = serviceNameFor(sessionId)
            serviceType = SERVICE_TYPE
            setPort(port)
        }
        val registered = CompletableDeferred<Result<Unit>>()
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                registered.complete(Result.success(Unit))
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                registered.complete(Result.failure(IOException("NSD registration failed: $errorCode")))
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        try {
            // Some NSD implementations never call back; do not hang (the caller holds a lock).
            val result = withTimeoutOrNull(REGISTRATION_TIMEOUT) { registered.await() }
                ?: throw IOException("NSD registration timed out")
            result.getOrThrow()
        } catch (e: Throwable) {
            bestEffort { nsdManager.unregisterService(listener) }
            throw e
        }
        return Advertisement(listener)
    }

    /** Finds the host of [sessionId]; null if it was not found within [timeout]. */
    suspend fun find(sessionId: String, timeout: Duration): HostEndpoint.Wifi? {
        val wanted = serviceNameFor(sessionId)
        return withTimeoutOrNull(timeout) {
            discoveredServices()
                // NSD may append " (2)" etc. on a name conflict.
                .mapNotNull { found -> if (found.serviceName.startsWith(wanted)) resolve(found) else null }
                .firstOrNull()
        }
    }

    private fun discoveredServices() = callbackFlow {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                trySend(serviceInfo)
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close(IOException("NSD discovery failed: $errorCode"))
            }

            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { bestEffort { nsdManager.stopServiceDiscovery(listener) } }
    }

    /** Resolves a found service to an IPv4 endpoint; null if it cannot be resolved. */
    private suspend fun resolve(service: NsdServiceInfo): HostEndpoint.Wifi? {
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            resolveApi34(service)
        } else {
            resolveLegacy(service)
        } ?: return null
        val address = resolved.addresses.firstOrNull(WifiLanMonitor::isLanAddress) ?: return null
        val host = address.hostAddress ?: return null
        return HostEndpoint.Wifi(host, resolved.port)
    }

    private class Resolved(val addresses: List<InetAddress>, val port: Int)

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun resolveApi34(service: NsdServiceInfo): Resolved? =
        suspendCancellableCoroutine { continuation ->
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    if (serviceInfo.hostAddresses.isEmpty() || !continuation.isActive) return
                    bestEffort { nsdManager.unregisterServiceInfoCallback(this) }
                    continuation.resume(Resolved(serviceInfo.hostAddresses, serviceInfo.port))
                }

                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    if (continuation.isActive) {
                        continuation.resume(null)
                    }
                }

                override fun onServiceLost() = Unit
                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            nsdManager.registerServiceInfoCallback(service, DirectExecutor, callback)
            continuation.invokeOnCancellation { bestEffort { nsdManager.unregisterServiceInfoCallback(callback) } }
        }

    @Suppress("DEPRECATION") // resolveService and NsdServiceInfo.host: the only option before API 34
    private suspend fun resolveLegacy(service: NsdServiceInfo): Resolved? =
        suspendCancellableCoroutine { continuation ->
            nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    if (continuation.isActive) {
                        continuation.resume(Resolved(listOfNotNull(serviceInfo.host), serviceInfo.port))
                    }
                }

                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    if (continuation.isActive) {
                        continuation.resume(null)
                    }
                }
            })
        }

    private object DirectExecutor : Executor {
        override fun execute(command: Runnable) = command.run()
    }

    companion object {
        const val SERVICE_TYPE = "_coachwatch._tcp"
        val REGISTRATION_TIMEOUT = 10.seconds

        /**
         * The advertised name holds only a hash of the code (see [SessionSecret.discoveryTag]),
         * never the code itself. DNS-SD instance names are limited to 63 bytes.
         */
        fun serviceNameFor(sessionId: String): String = "cw-${SessionSecret(sessionId).discoveryTag}".take(63)
    }
}
