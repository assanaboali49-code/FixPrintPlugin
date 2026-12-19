package com.fixprint.plugin.ui

import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class ReceiverActivity : AppCompatActivity() {

    private val running = AtomicBoolean(false)
    private var rawServer: ServerSocket? = null
    private var httpServer: ServerSocket? = null

    private lateinit var tvStatus: TextView
    private lateinit var tvInfo: TextView
    private lateinit var btnToggle: Button
    private lateinit var llFiles: LinearLayout

    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.title = "استقبال (طابعة وهمية)"
        buildUi()
        startServers()
    }

    override fun onDestroy() {
        stopServers()
        super.onDestroy()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            setBackgroundColor(Color.parseColor("#F5F7FA"))
        }

        val header = TextView(this).apply {
            text = "وضع الطابعة الوهمية / استقبال الملفات"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0D47A1"))
        }
        root.addView(header)

        tvStatus = TextView(this).apply {
            text = "جاري التشغيل..."
            textSize = 14f
            setPadding(0, 12, 0, 8)
            setTextColor(Color.parseColor("#2E7D32"))
        }
        root.addView(tvStatus)

        val ip = getLocalIp()
        tvInfo = TextView(this).apply {
            text = "1) من FixPrint أو طابعة Windows 10 (بورت 9100):\n" +
                "$ip:9100\n\n" +
                "2) من أي متصفح (لاب أو موبايل بدون برامج):\n" +
                "http://$ip:8080\n\n" +
                "مكان الحفظ: Downloads/FixPrint"
            textSize = 14f
            setBackgroundColor(Color.WHITE)
            setPadding(24, 24, 24, 24)
            setTextColor(Color.parseColor("#263238"))
        }
        root.addView(tvInfo)

        btnToggle = Button(this).apply {
            text = "إيقاف الاستقبال"
            setBackgroundColor(Color.parseColor("#1565C0"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 20 }
            setOnClickListener {
                if (running.get()) stopServers() else startServers()
            }
        }
        root.addView(btnToggle)

        val listTitle = TextView(this).apply {
            text = "الملفات المستلمة:"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 28, 0, 8)
            setTextColor(Color.parseColor("#263238"))
        }
        root.addView(listTitle)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        llFiles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(llFiles)
        root.addView(scroll)

        setContentView(root)
    }

    private fun startServers() {
        if (running.getAndSet(true)) return
        val ip = getLocalIp()
        tvInfo.text = "1) من FixPrint أو طابعة Windows 10 (بورت 9100):\n" +
            "$ip:9100\n\n" +
            "2) من أي متصفح (لاب أو موبايل بدون برامج):\n" +
            "http://$ip:8080\n\n" +
            "مكان الحفظ: Downloads/FixPrint"
        tvStatus.text = "● يعمل الآن على الشبكة المحلية (بدون إنترنت)"
        tvStatus.setTextColor(Color.parseColor("#2E7D32"))
        btnToggle.text = "إيقاف الاستقبال"

        Thread { runRaw9100Server() }.start()
        Thread { runHttp8080Server() }.start()
    }

    private fun stopServers() {
        running.set(false)
        runCatching { rawServer?.close() }
        runCatching { httpServer?.close() }
        rawServer = null
        httpServer = null
        runOnUiThread {
            tvStatus.text = "○ متوقف"
            tvStatus.setTextColor(Color.parseColor("#C62828"))
            btnToggle.text = "تشغيل الاستقبال"
        }
    }

    private fun runRaw9100Server() {
        try {
            val ss = ServerSocket(9100)
            rawServer = ss
            while (running.get()) {
                val client = ss.accept()
                Thread { handleRawClient(client) }.start()
            }
        } catch (e: Exception) {
            if (running.get()) {
                runOnUiThread {
                    Toast.makeText(this, "بورت 9100: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun handleRawClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                val raw = s.getInputStream().readBytes()
                if (raw.isEmpty()) return
                val pdfStart = indexOfAscii(raw, "%PDF-")
                val (data, ext, mime) = if (pdfStart >= 0) {
                    val pdfEnd = lastIndexOfAscii(raw, "%%EOF")
                    val sliceEnd = if (pdfEnd >= pdfStart) (pdfEnd + 5).coerceAtMost(raw.size) else raw.size
                    Triple(raw.copyOfRange(pdfStart, sliceEnd), "pdf", "application/pdf")
                } else {
                    Triple(raw, "bin", "application/octet-stream")
                }
                val fileName = "FixPrint_${System.currentTimeMillis()}.$ext"
                val uri = saveToDownloads(fileName, mime, data)
                addReceivedRow("9100 • $fileName", data.size, uri, mime)
            }
        }
    }

    private fun runHttp8080Server() {
        try {
            val ss = ServerSocket(8080)
            httpServer = ss
            while (running.get()) {
                val client = ss.accept()
                Thread { handleHttpClient(client) }.start()
            }
        } catch (e: Exception) {
            if (running.get()) {
                runOnUiThread {
                    Toast.makeText(this, "بورت 8080: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun handleHttpClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                val input = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()

                val headerBuf = ByteArrayOutputStream()
                var matched = 0
                while (true) {
                    val b = input.read()
                    if (b == -1) break
                    headerBuf.write(b)
                    matched = when {
                        matched == 0 && b == '\r'.code -> 1
                        matched == 1 && b == '\n'.code -> 2
                        matched == 2 && b == '\r'.code -> 3
                        matched == 3 && b == '\n'.code -> 4
                        b == '\r'.code -> 1
                        else -> 0
                    }
                    if (matched == 4) break
                }

                val headerText = headerBuf.toString("UTF-8")
                val firstLine = headerText.lineSequence().firstOrNull() ?: return
                val parts = firstLine.split(" ")
                val method = parts.getOrNull(0) ?: "GET"
                val target = parts.getOrNull(1) ?: "/"

                if (method == "POST" && target.startsWith("/upload")) {
                    val contentLength = headerText.lineSequence()
                        .firstOrNull { it.lowercase().startsWith("content-length:") }
                        ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0

                    val data = ByteArray(contentLength)
                    var readTotal = 0
                    while (readTotal < contentLength) {
                        val r = input.read(data, readTotal, contentLength - readTotal)
                        if (r <= 0) break
                        readTotal += r
                    }
                    val actual = if (readTotal == contentLength) data else data.copyOf(readTotal)

                    val rawName = target.substringAfter("name=", "file_${System.currentTimeMillis()}")
                        .substringBefore("&")
                    val decodedName = runCatching { URLDecoder.decode(rawName, "UTF-8") }
                        .getOrDefault("file_${System.currentTimeMillis()}")
                        .replace(Regex("[^a-zA-Z0-9._\\-\\u0600-\\u06FF ]"), "_")
                        .ifBlank { "file_${System.currentTimeMillis()}" }

                    val mime = guessMime(decodedName)
                    val uri = saveToDownloads(decodedName, mime, actual)
                    addReceivedRow("Web • $decodedName", actual.size, uri, mime)

                    val body = "OK".toByteArray(Charsets.UTF_8)
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    out.write(resp.toByteArray(Charsets.UTF_8))
                    out.write(body)
                    out.flush()
                } else {
                    val html = buildUploadHtml().toByteArray(Charsets.UTF_8)
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.size}\r\nConnection: close\r\n\r\n"
                    out.write(resp.toByteArray(Charsets.UTF_8))
                    out.write(html)
                    out.flush()
                }
            }
        }
    }

    private fun saveToDownloads(name: String, mime: String, bytes: ByteArray): Uri? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/FixPrint")
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                uri
            } else {
                val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "FixPrint").apply { mkdirs() }
                val file = File(dir, name)
                FileOutputStream(file).use { it.write(bytes) }
                Uri.fromFile(file)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun addReceivedRow(label: String, sizeBytes: Int, uri: Uri?, mime: String) {
        val kb = (sizeBytes / 1024).coerceAtLeast(1)
        val time = timeFmt.format(Date())
        runOnUiThread {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(Color.WHITE)
                setPadding(20, 18, 20, 18)
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 10 }
            }
            val tv = TextView(this).apply {
                text = "$label\n$kb KB • $time"
                textSize = 13f
                setTextColor(Color.parseColor("#263238"))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnOpen = Button(this).apply {
                text = "فتح"
                textSize = 12f
                isEnabled = uri != null
                setOnClickListener {
                    if (uri != null) {
                        val openIntent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, mime)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { startActivity(openIntent) }
                            .onFailure { Toast.makeText(this@ReceiverActivity, "لا يوجد تطبيق لفتح الملف", Toast.LENGTH_SHORT).show() }
                    }
                }
            }
            row.addView(tv)
            row.addView(btnOpen)
            llFiles.addView(row, 0)
            Toast.makeText(this, "تم استقبال: $label", Toast.LENGTH_SHORT).show()
        }
    }

    private fun getLocalIp(): String {
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: "0.0.0.0"
                    }
                }
            }
        }
        return runCatching {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            val ip = wm.connectionInfo.ipAddress
            "${ip and 0xFF}.${ip shr 8 and 0xFF}.${ip shr 16 and 0xFF}.${ip shr 24 and 0xFF}"
        }.getOrDefault("0.0.0.0")
    }

    private fun guessMime(name: String): String {
        val lower = name.lowercase(Locale.US)
        return when {
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            else -> "application/octet-stream"
        }
    }

    private fun indexOfAscii(data: ByteArray, needle: String): Int {
        val n = needle.toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..(data.size - n.size)) {
            for (j in n.indices) if (data[i + j] != n[j]) continue@outer
            return i
        }
        return -1
    }

    private fun lastIndexOfAscii(data: ByteArray, needle: String): Int {
        val n = needle.toByteArray(Charsets.US_ASCII)
        outer@ for (i in (data.size - n.size) downTo 0) {
            for (j in n.indices) if (data[i + j] != n[j]) continue@outer
            return i
        }
        return -1
    }

    private fun buildUploadHtml(): String = """
        <!DOCTYPE html>
        <html lang="ar" dir="rtl">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1" />
          <title>FixPrint - إرسال ملفات إلى التليفون</title>
          <style>
            body{font-family:sans-serif;background:#f2f5f9;margin:0;padding:24px;text-align:center;color:#1e293b}
            .card{max-width:440px;margin:auto;background:#fff;padding:24px;border-radius:14px;box-shadow:0 4px 18px rgba(0,0,0,.08)}
            h2{margin:0 0 8px;color:#1565c0}
            input[type=file]{display:block;width:100%;margin:18px 0;padding:12px;border:2px dashed #90caf9;border-radius:10px;background:#f8fbff}
            button{width:100%;padding:14px;background:#1565c0;color:#fff;border:0;border-radius:10px;font-size:16px;font-weight:bold;cursor:pointer}
            #log{margin-top:14px;font-size:14px;color:#2e7d32}
          </style>
        </head>
        <body>
          <div class="card">
            <h2>FixPrint استقبال</h2>
            <p>اختر صورة أو ملف PDF أو أكتر لإرساله فوراً للتليفون بدون نت</p>
            <input id="files" type="file" multiple />
            <button onclick="sendFiles()">إرسال إلى التليفون</button>
            <div id="log"></div>
          </div>
          <script>
            async function sendFiles(){
              const input = document.getElementById('files');
              const log = document.getElementById('log');
              if(!input.files.length){ log.textContent = 'اختر ملف واحد على الأقل'; return; }
              let ok = 0;
              for(const f of input.files){
                log.textContent = 'جاري إرسال ' + f.name + ' ...';
                const res = await fetch('/upload?name=' + encodeURIComponent(f.name), { method:'POST', body: f });
                if(res.ok) ok++;
              }
              log.textContent = 'تم إرسال ' + ok + ' ملف بنجاح إلى Downloads/FixPrint ✓';
              input.value = '';
            }
          </script>
        </body>
        </html>
    """.trimIndent()
}
