package com.phind.androidtest.data

import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Performs GET requests off the UI thread; delivers results on the main thread. */
object NetworkClient {
    private val executor = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun get(url: String, onResult: (Result<String>) -> Unit) {
        executor.execute {
            val result = runCatching {
                val connection = URL(url).openConnection() as HttpURLConnection
                try {
                    connection.requestMethod = "GET"
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 15_000
                    val status = connection.responseCode
                    check(status in 200..299) { "HTTP $status" }
                    connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally {
                    connection.disconnect()
                }
            }
            main.post { onResult(result) }
        }
    }
}
