package com.hoplink.network

import android.content.Context
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.hoplink.domain.model.HopLinkConstants

/**
 * Thin wrapper around Google Play Services Nearby Connections (`Strategy.P2P_CLUSTER`,
 * `SERVICE_ID = "com.hoplink"`).
 *
 * Security & privacy note:
 * Never logs payload contents (`Payload.asBytes()`). Only `Payload.Type.BYTES` frames
 * are accepted; unexpected `FILE` or `STREAM` payloads are ignored.
 */
class NearbyConnectionsTransport(
    context: Context,
    private val listener: Listener
) {

    interface Listener {
        fun onAdvertisingStarted()
        fun onAdvertisingFailed(statusCode: Int, message: String)
        fun onDiscoveryStarted()
        fun onDiscoveryFailed(statusCode: Int, message: String)
        fun onEndpointFound(endpointId: String, endpointName: String, serviceId: String)
        fun onEndpointLost(endpointId: String)
        fun onConnectionInitiated(
            endpointId: String,
            endpointName: String,
            authenticationDigits: String,
            isIncomingConnection: Boolean
        )
        fun onConnectionResult(endpointId: String, statusCode: Int, statusMessage: String)
        fun onDisconnected(endpointId: String)
        fun onBytesReceived(endpointId: String, bytes: ByteArray)
        fun onPayloadTransferSuccess(endpointId: String)
        fun onPayloadTransferFailure(endpointId: String)
    }

    private val client: ConnectionsClient =
        Nearby.getConnectionsClient(context.applicationContext)

    private val strategy: Strategy = Strategy.P2P_CLUSTER

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            listener.onBytesReceived(endpointId, bytes)
        }

        override fun onPayloadTransferUpdate(
            endpointId: String,
            update: PayloadTransferUpdate
        ) {
            when (update.status) {
                PayloadTransferUpdate.Status.SUCCESS ->
                    listener.onPayloadTransferSuccess(endpointId)
                PayloadTransferUpdate.Status.FAILURE ->
                    listener.onPayloadTransferFailure(endpointId)
                else -> Unit
            }
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, connectionInfo: ConnectionInfo) {
            listener.onConnectionInitiated(
                endpointId = endpointId,
                endpointName = connectionInfo.endpointName,
                authenticationDigits = connectionInfo.authenticationDigits,
                isIncomingConnection = connectionInfo.isIncomingConnection
            )
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            val code = result.status.statusCode
            val msg = ConnectionsStatusCodes.getStatusCodeString(code)
            listener.onConnectionResult(endpointId, code, msg)
        }

        override fun onDisconnected(endpointId: String) {
            listener.onDisconnected(endpointId)
        }
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            listener.onEndpointFound(
                endpointId = endpointId,
                endpointName = info.endpointName,
                serviceId = info.serviceId
            )
        }

        override fun onEndpointLost(endpointId: String) {
            listener.onEndpointLost(endpointId)
        }
    }

    fun startAdvertising(localEndpointName: String) {
        val options = AdvertisingOptions.Builder()
            .setStrategy(strategy)
            .build()

        client.startAdvertising(
            localEndpointName,
            HopLinkConstants.SERVICE_ID,
            connectionLifecycleCallback,
            options
        ).addOnSuccessListener {
            listener.onAdvertisingStarted()
        }.addOnFailureListener { error ->
            val (code, msg) = extractStatusError(error)
            if (code == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) {
                listener.onAdvertisingStarted()
            } else {
                listener.onAdvertisingFailed(code, msg)
            }
        }
    }

    fun stopAdvertising() {
        client.stopAdvertising()
    }

    fun startDiscovery() {
        val options = DiscoveryOptions.Builder()
            .setStrategy(strategy)
            .build()

        client.startDiscovery(
            HopLinkConstants.SERVICE_ID,
            endpointDiscoveryCallback,
            options
        ).addOnSuccessListener {
            listener.onDiscoveryStarted()
        }.addOnFailureListener { error ->
            val (code, msg) = extractStatusError(error)
            if (code == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) {
                listener.onDiscoveryStarted()
            } else {
                listener.onDiscoveryFailed(code, msg)
            }
        }
    }

    fun stopDiscovery() {
        client.stopDiscovery()
    }

    fun requestConnection(
        localEndpointName: String,
        endpointId: String,
        onFailure: (Int, String) -> Unit
    ) {
        client.requestConnection(
            localEndpointName,
            endpointId,
            connectionLifecycleCallback
        ).addOnFailureListener { error ->
            val (code, msg) = extractStatusError(error)
            onFailure(code, msg)
        }
    }

    fun acceptConnection(
        endpointId: String,
        onFailure: (Int, String) -> Unit
    ) {
        client.acceptConnection(endpointId, payloadCallback)
            .addOnFailureListener { error ->
                val (code, msg) = extractStatusError(error)
                onFailure(code, msg)
            }
    }

    fun rejectConnection(
        endpointId: String,
        onFailure: (Int, String) -> Unit
    ) {
        client.rejectConnection(endpointId)
            .addOnFailureListener { error ->
                val (code, msg) = extractStatusError(error)
                onFailure(code, msg)
            }
    }

    fun sendBytes(
        endpointId: String,
        bytes: ByteArray,
        onSuccess: () -> Unit = {},
        onFailure: (Int, String) -> Unit = { _, _ -> }
    ) {
        val payload = Payload.fromBytes(bytes)
        client.sendPayload(endpointId, payload)
            .addOnSuccessListener {
                onSuccess()
            }
            .addOnFailureListener { error ->
                val (code, msg) = extractStatusError(error)
                onFailure(code, msg)
            }
    }

    fun disconnect(endpointId: String) {
        client.disconnectFromEndpoint(endpointId)
    }

    fun stopAll() {
        client.stopAdvertising()
        client.stopDiscovery()
        client.stopAllEndpoints()
    }

    companion object {
        fun extractStatusError(error: Exception): Pair<Int, String> {
            val apiEx = error as? ApiException
            return if (apiEx != null) {
                val code = apiEx.statusCode
                code to "${ConnectionsStatusCodes.getStatusCodeString(code)} ($code)"
            } else {
                ConnectionsStatusCodes.STATUS_ERROR to (error.message ?: "Unknown Nearby error")
            }
        }
    }
}
