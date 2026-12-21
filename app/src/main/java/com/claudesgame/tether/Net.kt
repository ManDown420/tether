package com.claudesgame.tether

import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL

/** Tiny client for the Supabase REST API that backs the community leaderboard. */
object Net {
    const val URL_BASE = "https://inwwycumadxxcfrblfgw.supabase.co/rest/v1/"
    const val KEY = "sb_publishable__mQwX03JiDDI4IJvzOXUEA_aGGrjVfy"
    private val main = Handler(Looper.getMainLooper())

    /** Runs the request on a background thread; calls back on the main thread with (body, error). */
    fun request(path: String, body: String?, done: (String?, String?) -> Unit) {
        Thread {
            var result: String? = null
            var error: String? = null
            try {
                val c = URL(URL_BASE + path).openConnection() as HttpURLConnection
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.setRequestProperty("apikey", KEY)
                c.setRequestProperty("Content-Type", "application/json")
                if (body != null) {
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = c.responseCode
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                if (code in 200..299) {
                    result = text
                } else {
                    error = try {
                        val o = org.json.JSONObject(text)
                        o.optString("message").ifEmpty { "HTTP $code" }
                    } catch (e: Exception) {
                        "HTTP $code"
                    }
                }
                c.disconnect()
            } catch (e: Exception) {
                error = e.message ?: "network error"
            }
            main.post { done(result, error) }
        }.start()
    }
}
