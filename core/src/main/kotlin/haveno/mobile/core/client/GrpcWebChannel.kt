package haveno.mobile.core.client

import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientCall
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.Status
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URLDecoder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource

/**
 * Speaks gRPC-Web (binary) over HTTP/1.1, which is what the desktop client publishes as an onion service for phones.
 * Supports unary and server-streaming calls; the daemon API has no client streams.
 */
class GrpcWebChannel(
    private val baseUrl: HttpUrl,
    private val http: OkHttpClient,
    private val maxMessageBytes: Int = HavenoClient.MAX_MESSAGE_BYTES,
) : Channel() {

    override fun authority(): String = baseUrl.host

    override fun <Req : Any, Res : Any> newCall(method: MethodDescriptor<Req, Res>, options: CallOptions): ClientCall<Req, Res> =
        WebCall(method, options)

    private inner class WebCall<Req : Any, Res : Any>(
        private val method: MethodDescriptor<Req, Res>,
        private val options: CallOptions,
    ) : ClientCall<Req, Res>() {
        private lateinit var listener: Listener<Res>
        private lateinit var headers: Metadata
        private val body = Buffer()
        private val permits = Semaphore(0)
        private val closed = AtomicBoolean(false)
        @Volatile private var cancelStatus: Status? = null
        @Volatile private var call: Call? = null

        override fun start(responseListener: Listener<Res>, headers: Metadata) {
            listener = responseListener
            this.headers = headers
        }

        override fun request(numMessages: Int) {
            permits.release(numMessages)
        }

        override fun sendMessage(message: Req) {
            val bytes = method.streamRequest(message).use { it.readBytes() }
            body.writeByte(0).writeInt(bytes.size).write(bytes)
        }

        override fun cancel(message: String?, cause: Throwable?) {
            cancelStatus = Status.CANCELLED.withDescription(message).withCause(cause)
            permits.release(1) // wakes a reader waiting to deliver
            call?.cancel() ?: close(cancelStatus!!, Metadata())
        }

        override fun halfClose() {
            val request = Request.Builder()
                .url(baseUrl.newBuilder().addPathSegments(method.fullMethodName).build())
                .post(body.readByteArray().toRequestBody(CONTENT_TYPE))
                .header("accept", "application/grpc-web+proto")
                .header("x-grpc-web", "1")
            for (key in headers.keys()) {
                if (key.endsWith(Metadata.BINARY_HEADER_SUFFIX)) continue
                headers.getAll(Metadata.Key.of(key, Metadata.ASCII_STRING_MARSHALLER))?.forEach { request.header(key, it) }
            }
            val newCall = http.newCall(request.build())
            options.deadline?.let {
                val left = it.timeRemaining(TimeUnit.MILLISECONDS)
                if (left <= 0) return close(Status.DEADLINE_EXCEEDED, Metadata())
                newCall.timeout().timeout(left, TimeUnit.MILLISECONDS)
            }
            call = newCall
            if (cancelStatus != null) return close(cancelStatus!!, Metadata())
            newCall.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = close(statusOf(e), Metadata())
                override fun onResponse(call: Call, response: Response) = response.use {
                    try {
                        read(it)
                    } catch (e: IOException) {
                        close(statusOf(e), Metadata())
                    } catch (e: RuntimeException) {
                        close(Status.INTERNAL.withDescription("Malformed reply from node").withCause(e), Metadata())
                    }
                }
            })
        }

        private fun read(response: Response) {
            val trailersOnly = response.header("grpc-status")
            if (trailersOnly != null) return close(status(trailersOnly, response.header("grpc-message")), Metadata())
            if (!response.isSuccessful) {
                val status = if (response.code == 401 || response.code == 403) Status.UNAUTHENTICATED else Status.UNAVAILABLE
                return close(status.withDescription("Node replied with HTTP ${response.code}"), Metadata())
            }
            listener.onHeaders(Metadata())
            val source = response.body.source()
            while (true) {
                if (source.exhausted()) return close(Status.UNAVAILABLE.withDescription("Connection to node closed early"), Metadata())
                val flags = source.readByte().toInt() and 0xff
                val length = source.readInt()
                if (length < 0 || length > maxMessageBytes) {
                    return close(Status.INTERNAL.withDescription("Reply of $length bytes is too large"), Metadata())
                }
                if (flags and TRAILER_FLAG != 0) return close(readTrailers(source, length.toLong()), Metadata())
                val message = method.parseResponse(ByteArrayInputStream(source.readByteArray(length.toLong())))
                permits.acquire()
                cancelStatus?.let { return close(it, Metadata()) }
                listener.onMessage(message)
            }
        }

        private fun readTrailers(source: BufferedSource, length: Long): Status {
            val fields = source.readUtf8(length).split("\r\n").filter { ':' in it }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            return status(fields["grpc-status"] ?: "2", fields["grpc-message"])
        }

        private fun status(code: String, message: String?): Status {
            val status = Status.fromCodeValue(code.toIntOrNull() ?: 2)
            // grpc-message is percent-encoded; '+' is literal there, unlike in form encoding
            return if (message.isNullOrEmpty()) status
            else status.withDescription(runCatching { URLDecoder.decode(message.replace("+", "%2B"), "UTF-8") }.getOrDefault(message))
        }

        private fun statusOf(e: IOException): Status = cancelStatus
            ?: if (e is InterruptedIOException) Status.DEADLINE_EXCEEDED.withDescription("Node did not answer in time").withCause(e)
            else Status.UNAVAILABLE.withDescription(e.message ?: "Could not reach node").withCause(e)

        private fun close(status: Status, trailers: Metadata) {
            if (closed.compareAndSet(false, true)) listener.onClose(status, trailers)
        }
    }

    private companion object {
        const val TRAILER_FLAG = 0x80
        val CONTENT_TYPE = "application/grpc-web+proto".toMediaType()
    }
}
