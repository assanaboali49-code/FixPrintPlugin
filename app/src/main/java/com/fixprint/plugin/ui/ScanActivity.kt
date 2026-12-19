package com.fixprint.plugin.ui

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.fixprint.plugin.R
import com.fixprint.plugin.data.PrinterConfig
import com.fixprint.plugin.data.PrinterStore
import com.fixprint.plugin.network.EsclScanner
import com.fixprint.plugin.network.ScanSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class ScanActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var printers: List<PrinterConfig> = emptyList()
    private var savedUri: Uri? = null
    private var savedMime: String = "application/pdf"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scan)

        printers = PrinterStore(this).list()
        if (printers.isEmpty()) {
            Toast.makeText(this, "أضف ماكينة أولاً من الشاشة الرئيسية", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val spPrinter = findViewById<Spinner>(R.id.spScanPrinter)
        val spSource = findViewById<Spinner>(R.id.spScanSource)
        val spDpi = findViewById<Spinner>(R.id.spScanDpi)
        val spColor = findViewById<Spinner>(R.id.spScanColor)
        val spFormat = findViewById<Spinner>(R.id.spScanFormat)
        val tvStatus = findViewById<TextView>(R.id.tvScanStatus)
        val btnShare = findViewById<Button>(R.id.btnShareScan)

        spPrinter.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, printers.map { "${it.name} (${it.ip})" })
        val sources = listOf("Platen" to "الزجاج (Platen)", "Feeder" to "الفيدر (ADF)")
        spSource.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, sources.map { it.second })
        val dpis = listOf(150, 200, 300)
        spDpi.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, dpis.map { "$it DPI" })
        spDpi.setSelection(1)
        val colors = listOf("RGB24" to "ألوان (Color)", "Grayscale8" to "رمادي (Grayscale)", "BlackAndWhite1" to "أبيض وأسود (B&W)")
        spColor.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, colors.map { it.second })
        val formats = listOf("application/pdf" to "PDF", "image/jpeg" to "JPG صورة")
        spFormat.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, formats.map { it.second })

        findViewById<Button>(R.id.btnStartScan).setOnClickListener {
            val printer = printers[spPrinter.selectedItemPosition]
            val fmt = formats[spFormat.selectedItemPosition].first
            val settings = ScanSettings(
                source = sources[spSource.selectedItemPosition].first,
                dpi = dpis[spDpi.selectedItemPosition],
                colorMode = colors[spColor.selectedItemPosition].first,
                format = fmt
            )
            tvStatus.text = "جاري السكان من ${printer.name}..."
            btnShare.visibility = View.GONE

            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = EsclScanner.scan(printer.ip, settings).getOrThrow()
                        val ext = if (fmt == "application/pdf") "pdf" else "jpg"
                        val name = "FixPrint_Scan_${System.currentTimeMillis()}.$ext"
                        val uri = saveToDownloads(name, fmt, bytes)
                            ?: throw IllegalStateException("تعذر حفظ الملف في Downloads")
                        uri to name
                    }
                }
                val pair = res.getOrNull()
                if (pair != null) {
                    savedUri = pair.first
                    savedMime = fmt
                    tvStatus.text = "تم حفظ السكان بنجاح في Downloads/FixPrint:\n${pair.second}"
                    btnShare.visibility = View.VISIBLE
                } else {
                    tvStatus.text = "فشل السكان: ${res.exceptionOrNull()?.message}"
                }
            }
        }

        btnShare.setOnClickListener {
            val uri = savedUri ?: return@setOnClickListener
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = savedMime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "مشاركة ملف السكان"))
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun saveToDownloads(fileName: String, mime: String, bytes: ByteArray): Uri? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FixPrint")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return null
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            uri
        } else {
            val dir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "FixPrint")
            dir.mkdirs()
            val file = File(dir, fileName)
            FileOutputStream(file).use { it.write(bytes) }
            Uri.fromFile(file)
        }
    }.getOrNull()
}
