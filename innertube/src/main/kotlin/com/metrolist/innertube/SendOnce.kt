package com.metrolist.innertube

import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/**
 * Keeps OkHttp from sending again what must not happen twice.
 *
 * It repeats a request of its own accord when the connection goes while the
 * answer is awaited, and says nothing of it: a playlist whose making was cut
 * off that way was made once by the request that had arrived, and once more by
 * the one after it. A body that can only be written once is not sent again; a
 * request that never got as far as that still finds its way round.
 */
class SendOnce : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val body = request.body
        if (body == null || PATHS.none { request.url.encodedPath.endsWith(it) }) return chain.proceed(request)
        return chain.proceed(request.newBuilder().method(request.method, Once(body)).build())
    }

    private class Once(private val body: RequestBody) : RequestBody() {
        override fun contentType(): MediaType? = body.contentType()
        override fun contentLength(): Long = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot(): Boolean = true
    }

    private companion object {
        /** Making a playlist, and putting songs into one. */
        val PATHS = listOf("/playlist/create", "/browse/edit_playlist")
    }
}
