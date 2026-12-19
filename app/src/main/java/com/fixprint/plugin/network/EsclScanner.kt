package com.fixprint.plugin.network

import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

data class ScanSettings(
    val source: String = "Platen",
    val dpi: Int = 200,
    val colorMode: String = "RGB24",
    val format: String = "application/pdf"
)

object EsclScanner {

    fun scan(ip: String, settings: ScanSettings): Result<ByteArray> = runCatching {
        val baseUrl = "http://${ip.trim()}/eSCL"
        val xml = buildScanSettingsXml(settings)

        val postConn = (URL("$baseUrl/ScanJobs").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 7000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "text/xml; charset=utf-8")
        }
        val location = try {
            postConn.outputStream.use { it.write(xml.toByteArray(StandardCharsets.UTF_8)) }
            val code = postConn.responseCode
            if (code !in 200..201 && code != 204) {
                throw IllegalStateException("الماكينة رفضت السكان (HTTP $code) — تأكد من تفعيل eSCL/AirPrint")
            }
            postConn.getHeaderField("Location")
                ?: throw IllegalStateException("لم ترسل الماكينة رابط المهمة (Location header)")
        } finally {
            postConn.disconnect()
        }

        val docUrl = when {
            location.startsWith("http") -> "$location/NextDocument"
            location.startsWith("/") -> "http://${ip.trim()}$location/NextDocument"
            else -> "$baseUrl/ScanJobs/$location/NextDocument"
        }

        val getConn = (URL(docUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 7000
            readTimeout = 60000
        }
        try {
            val code = getConn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("فشل استلام ملف السكان (HTTP $code)")
            }
            getConn.inputStream.use { it.readBytes() }
        } finally {
            getConn.disconnect()
        }
    }

    private fun buildScanSettingsXml(s: ScanSettings): String {
        return """<?xml version="1.0" encoding="UTF-8"?>
<scan:ScanSettings xmlns:pwg="http://www.pwg.org/schemas/2010/12/sm" xmlns:scan="http://schemas.hp.com/imaging/escl/2011/05/03">
  <pwg:Version>2.0</pwg:Version>
  <pwg:ScanRegions>
    <pwg:ScanRegion>
      <pwg:ContentRegionUnits>escl:ThreeHundredthsOfInches</pwg:ContentRegionUnits>
      <pwg:XOffset>0</pwg:XOffset>
      <pwg:YOffset>0</pwg:YOffset>
      <pwg:Width>2480</pwg:Width>
      <pwg:Height>3508</pwg:Height>
    </pwg:ScanRegion>
  </pwg:ScanRegions>
  <pwg:DocumentFormat>${s.format}</pwg:DocumentFormat>
  <scan:InputSource>${s.source}</scan:InputSource>
  <scan:ColorMode>${s.colorMode}</scan:ColorMode>
  <scan:XResolution>${s.dpi}</scan:XResolution>
  <scan:YResolution>${s.dpi}</scan:YResolution>
</scan:ScanSettings>"""
    }
}
