package com.curseyoubuild.sdk

import com.curseyoubuild.sdk.internal.CybRuntime

/**
 * Records outbound HTTP calls so the agent can see what the app actually talked to.
 *
 * Two options, both opt-in:
 * * [okHttpInterceptor] wraps an `okhttp3.Interceptor` via a dynamic proxy, so the SDK has no
 *   compile-time dependency on OkHttp and works with whatever version the app already ships.
 * * [record] reports a call from any other client.
 *
 * Nothing is recorded while the SDK is not installed, so these calls are safe to leave in place.
 */
object CybNetwork {

    private const val OKHTTP_INTERCEPTOR = "okhttp3.Interceptor"
    private const val OKHTTP_CHAIN = "okhttp3.Interceptor\$Chain"
    private const val OKHTTP_REQUEST = "okhttp3.Request"

    /** True when an OkHttp version is present in the process. */
    @JvmStatic
    fun isOkHttpAvailable(): Boolean = runCatching { Class.forName(OKHTTP_INTERCEPTOR) }.isSuccess

    /**
     * Returns an `okhttp3.Interceptor` that reports every call, or `null` when OkHttp is absent.
     *
     * ```kotlin
     * OkHttpClient.Builder()
     *     .addInterceptor(CybNetwork.okHttpInterceptor() as Interceptor)
     *     .build()
     * ```
     */
    @JvmStatic
    fun okHttpInterceptor(): Any? {
        val interceptorClass = runCatching { Class.forName(OKHTTP_INTERCEPTOR) }.getOrNull() ?: return null
        val chainClass = runCatching { Class.forName(OKHTTP_CHAIN) }.getOrNull() ?: return null

        val handler = java.lang.reflect.InvocationHandler { proxy, method, args ->
            when (method.name) {
                "intercept" -> intercept(chainClass, args?.firstOrNull())
                "toString" -> "CybNetworkInterceptor(installed=${CybRuntime.isInstalled()})"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> null
            }
        }
        return java.lang.reflect.Proxy.newProxyInstance(
            interceptorClass.classLoader,
            arrayOf(interceptorClass),
            handler,
        )
    }

    /** Reports an HTTP call manually. */
    @JvmStatic
    fun record(
        method: String,
        url: String,
        statusCode: Int?,
        durationMs: Long,
        requestBytes: Long? = null,
        responseBytes: Long? = null,
        error: String? = null,
    ) {
        CybRuntime.recordNetwork(method, url, statusCode, durationMs, requestBytes, responseBytes, error)
    }

    // ---- OkHttp proxy plumbing ------------------------------------------

    private fun intercept(chainClass: Class<*>, chain: Any?): Any? {
        if (chain == null) return null
        val request = invokeNoArg(chain, "request")
        val method = invokeNoArg(request, "method") as? String ?: "GET"
        val url = invokeNoArg(request, "url")?.toString() ?: "(unknown url)"

        val startedAt = System.nanoTime()
        return try {
            val requestClass = Class.forName(OKHTTP_REQUEST)
            val response = chainClass.getMethod("proceed", requestClass).invoke(chain, request)
            val durationMs = (System.nanoTime() - startedAt) / 1_000_000
            record(
                method = method,
                url = url,
                statusCode = invokeNoArg(response, "code") as? Int,
                durationMs = durationMs,
                requestBytes = invokeNoArg(request, "body").let { bodyLength(it) },
                responseBytes = invokeNoArg(response, "body").let { bodyLength(it) },
            )
            response
        } catch (e: java.lang.reflect.InvocationTargetException) {
            val cause = e.targetException ?: e
            record(
                method = method,
                url = url,
                statusCode = null,
                durationMs = (System.nanoTime() - startedAt) / 1_000_000,
                error = "${cause.javaClass.simpleName}: ${cause.message}",
            )
            throw cause
        }
    }

    private fun invokeNoArg(target: Any?, name: String): Any? {
        if (target == null) return null
        return runCatching { target.javaClass.getMethod(name).invoke(target) }.getOrNull()
    }

    private fun bodyLength(body: Any?): Long? {
        if (body == null) return null
        val length = invokeNoArg(body, "contentLength") as? Long ?: return null
        return length.takeIf { it >= 0 }
    }
}
