package com.fixprint.plugin

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class ScanConfig(
    val ip: String,
    val fileName: String,
    val format: String,
    val dpi: Int,
    val color: Boolean,
    val landscape: Boolean,
    val twoSided: Boolean,
    val size: String,
    val source: String = "Feeder"
)

sealed class ScanResult {
    data class Success(val file: File, val mode: String) : ScanResult()
    data class FallbackNeeded(val reason: String, val inboxDir: File) : ScanResult()
}

class HybridScanEngine(private val context: Context) {

    private val client: OkHttpClient by lazy { buildInsecureOkHttpClient() }

    fun getInboxDirectory(): File {
        return File(context.getExternalFilesDir(null), "FixPrint_Scan_Inbox").apply {
            if (!exists()) mkdirs()
        }
    }

    suspend fun executeScan(config: ScanConfig): ScanResult = withContext(Dispatchers.IO) {
        val schemes = listOf("http", "https")
        val mime = if (config.format.equals("JPEG", true)) "image/jpeg" else "application/pdf"
        val ext = if (config.format.equals("JPEG", true)) "jpg" else "pdf"
        val colorMode = if (config.color) "RGB24" else "Grayscale8"
        val duplexTag = if (config.twoSided) "Duplex" else "Simplex"

        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <scan:ScanSettings xmlns:scan="http://schemas.hp.com/imaging/escl/2011/05/03" xmlns:pwg="http://www.pwg.org/schemas/2010/12/sm">
                <pwg:Version>2.6</pwg:Version>
                <scan:Intent>Document</scan:Intent>
                <pwg:InputSource>${config.source}</pwg:InputSource>
                <scan:ColorMode>$colorMode</scan:ColorMode>
                <scan:XResolution>${config.dpi}</scan:XResolution>
                <scan:YResolution>${config.dpi}</scan:YResolution>
                <pwg:DocumentFormat>$mime</pwg:DocumentFormat>
                <scan:Duplex>$duplexTag</scan:Duplex>
            </scan:ScanSettings>
        """.trimIndent()

        var lastError = "eSCL unavailable"

        for (scheme in schemes) {
            val baseUrl = "$scheme://${config.ip}/eSCL"
            try {
                val createReq = Request.Builder()
                    .url("$baseUrl/ScanJobs")
                    .post(xml.toRequestBody("text/xml".toMediaType()))
                    .build()

                val jobUrl = client.newCall(createReq).execute().use { resp ->
                    if (resp.code != 201) {
                        lastError = "CreateJob HTTP ${resp.code}"
                        null
                    } else {
                        val loc = resp.header("Location") ?: ""
                        if (loc.startsWith("http")) loc else "$scheme://${config.ip}${if (loc.startsWith("/")) "" else "/"}$loc"
                    }
                } ?: continue

                val outFile = File(getInboxDirectory(), "${config.fileName}.$ext")
                var downloaded = false

                var attempt = 0
                while (attempt < 12 && !downloaded) {
                    delay(if (attempt == 0) 1500L else 2000L)
                    val docReq = Request.Builder().url("$jobUrl/NextDocument").get().build()
                    var shouldStop = false
                    client.newCall(docReq).execute().use { docResp ->
                        when {
                            docResp.isSuccessful -> {
                                val bytes = docResp.body?.bytes()
                                if (bytes != null && bytes.isNotEmpty()) {
                                    outFile.writeBytes(bytes)
                                    downloaded = true
                                }
                            }
                            docResp.code == 503 || docResp.code == 404 -> {
                                lastError = "NextDocument HTTP ${docResp.code}"
                            }
                            else -> {
                                lastError = "NextDocument HTTP ${docResp.code}"
                                shouldStop = true
                            }
                        }
                    }
                    if (downloaded || shouldStop) break
                    attempt++
                }

                runCatching {
                    client.newCall(Request.Builder().url(jobUrl).delete().build()).execute().close()
                }

                if (downloaded) {
                    return@withContext ScanResult.Success(outFile, "eSCL ($scheme)")
                }
            } catch (e: Exception) {
                lastError = e.message ?: "Network error"
            }
        }

        ScanResult.FallbackNeeded(lastError, getInboxDirectory())
    }

    private fun buildInsecureOkHttpClient(): OkHttpClient {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, trustAll, SecureRandom())
        }
        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustAll[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}
