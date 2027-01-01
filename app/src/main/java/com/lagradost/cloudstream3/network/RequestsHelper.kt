package com.lagradost.cloudstream3.network

import android.content.Context
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.nicehttp.Requests
import com.lagradost.nicehttp.ignoreAllSSLErrors
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import org.conscrypt.Conscrypt
import java.io.File
import java.io.IOException
import java.security.Security
import java.util.concurrent.TimeUnit

// Backwards compatible constructor, mark as deprecated later
fun Requests.initClient(context: Context) {
    this.baseClient = buildDefaultClient(context)
}

/** Only use ignoreSSL if you know what you are doing*/
fun Requests.initClient(context: Context, ignoreSSL: Boolean = false) {
    this.baseClient = buildDefaultClient(context, ignoreSSL)
}


// Backwards compatible constructor, mark as deprecated later
fun buildDefaultClient(context: Context): OkHttpClient {
    return buildDefaultClient(context, false)
}

private object SharedHttpResources {
    @Volatile
    var conscryptInstalled = false

    val dispatcher: Dispatcher by lazy {
        Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 16
        }
    }

    val connectionPool: ConnectionPool by lazy {
        ConnectionPool(32, 5, TimeUnit.MINUTES)
    }

    @Volatile
    private var sharedCache: Cache? = null

    fun getCache(context: Context): Cache {
        return sharedCache ?: synchronized(this) {
            sharedCache ?: Cache(
                directory = File(context.applicationContext.cacheDir, "http_cache"),
                maxSize = 100L * 1024L * 1024L // 100 MiB
            ).also { sharedCache = it }
        }
    }
}

/** Only use ignoreSSL if you know what you are doing*/
fun buildDefaultClient(context: Context, ignoreSSL: Boolean = false): OkHttpClient {
    if (!SharedHttpResources.conscryptInstalled) {
        synchronized(SharedHttpResources) {
            if (!SharedHttpResources.conscryptInstalled) {
                safe {
                    if (Security.getProvider("Conscrypt") == null) {
                        Security.insertProviderAt(Conscrypt.newProvider(), 1)
                    }
                }
                SharedHttpResources.conscryptInstalled = true
            }
        }
    }

    val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)
    val dns = settingsManager.getInt(context.getString(R.string.dns_key), 0)
    val baseClient = OkHttpClient.Builder()
        // Has to be the first interceptor, to see what the ones added after it throw, like an
        // extension's own. OkHttp passes an IOException on to the caller, but throws anything
        // else again on its own thread, where nothing can catch it and the app crashes.
        .addInterceptor { chain ->
            try {
                chain.proceed(chain.request())
            } catch (e: IOException) {
                throw e
            } catch (t: Throwable) {
                throw IOException(t)
            }
        }
        .dispatcher(SharedHttpResources.dispatcher)
        .connectionPool(SharedHttpResources.connectionPool)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .apply {
            if (ignoreSSL) {
                ignoreAllSSLErrors()
            }
        }
        // Single shared DiskLruCache instance prevents two OkHttpClients from contending on the same directory.
        .cache(SharedHttpResources.getCache(context)).apply {
            when (dns) {
                1 -> addGoogleDns()
                2 -> addCloudFlareDns()
//                3 -> addOpenDns()
                4 -> addAdGuardDns()
                5 -> addDNSWatchDns()
                6 -> addQuad9Dns()
                7 -> addDnsSbDns()
                8 -> addCanadianShieldDns()
            }
        }
        // Needs to be build as otherwise the other builders will change this object
        .build()
    return baseClient
}

private val DEFAULT_HEADERS = mapOf("user-agent" to USER_AGENT)

/**
 * Set headers > Set cookies > Default headers > Default Cookies
 * TODO REMOVE AND REPLACE WITH NICEHTTP
 */
fun getHeaders(
    headers: Map<String, String>,
    cookie: Map<String, String>
): Headers {
    val cookieMap =
        if (cookie.isNotEmpty()) mapOf(
            "Cookie" to cookie.entries.joinToString(" ") {
                "${it.key}=${it.value};"
            }) else mapOf()
    val tempHeaders = (DEFAULT_HEADERS + headers + cookieMap)
    return tempHeaders.toHeaders()
}