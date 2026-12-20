package com.fixprint.plugin

import android.os.Bundle
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.fixprint.plugin.databinding.ActivityCopyBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CopyActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCopyBinding
    private lateinit var scanEngine: HybridScanEngine
    private var quantity = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCopyBinding.inflate(layoutInflater)
        setContentView(binding.root)
        scanEngine = HybridScanEngine(this)

        val sizes = listOf("Auto", "A4", "Letter", "A3")
        binding.spOutputSize.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, sizes)
        binding.spOrigSize.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, sizes)
        binding.spOrigType.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("Document", "Photo"))
        binding.spOrientation.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("Portrait", "Landscape"))
        binding.spTwoSided.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("1 -> 1-Sided", "1 -> 2-Sided", "2 -> 2-Sided"))

        binding.btnBack.setOnClickListener { finish() }
        binding.btnMinus.setOnClickListener {
            quantity = (quantity - 1).coerceAtLeast(1)
            binding.tvQuantity.text = "Quantity: $quantity"
        }
        binding.btnPlus.setOnClickListener {
            quantity += 1
            binding.tvQuantity.text = "Quantity: $quantity"
        }

        binding.btnCopy.setOnClickListener {
            val ip = "192.168.1.143"
            val twoSided = binding.spTwoSided.selectedItem.toString() != "1 -> 1-Sided"
            val landscape = binding.spOrientation.selectedItem.toString() == "Landscape"
            val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())

            val config = ScanConfig(
                ip = ip,
                fileName = "CopyTemp_$stamp",
                format = "PDF",
                dpi = 300,
                color = true,
                landscape = landscape,
                twoSided = twoSided,
                size = binding.spOrigSize.selectedItem.toString(),
                source = if (twoSided) "Feeder" else "Platen"
            )

            binding.btnCopy.isEnabled = false
            binding.tvCopyStatus.text = "جاري سحب النسخة الأصلية..."

            lifecycleScope.launch {
                when (val scanRes = scanEngine.executeScan(config)) {
                    is ScanResult.Success -> {
                        if (!isPrintableDocument(scanRes.file)) {
                            JobStore.add("Copy Skip: Invalid scan file")
                            binding.tvCopyStatus.text = "ملف السكان غير صالح للطباعة المباشرة (تم منع طباعة تقرير الخطأ)"
                        } else {
                            binding.tvCopyStatus.text = "جاري الطباعة ($quantity نسخة)..."
                            val printed = repeatRawPrint(ip, scanRes.file, quantity)
                            JobStore.add(if (printed) "Copy OK x$quantity" else "Copy Print Failed")
                            binding.tvCopyStatus.text = if (printed) "تم التصوير بنجاح" else "فشل إرسال الطباعة"
                        }
                    }
                    is ScanResult.FallbackNeeded -> {
                        val latest = scanRes.inboxDir
                            .listFiles { f ->
                                f.isFile && f.extension.lowercase(Locale.US) in setOf("pdf", "jpg", "jpeg")
                            }
                            ?.maxByOrNull { it.lastModified() }

                        if (latest != null && isPrintableDocument(latest)) {
                            binding.tvCopyStatus.text = "جاري طباعة أحدث ملف من Inbox..."
                            val printed = repeatRawPrint(ip, latest, quantity)
                            JobStore.add(if (printed) "Copy Inbox x$quantity (${latest.name})" else "Copy Inbox Failed")
                            binding.tvCopyStatus.text = if (printed) "تم التصوير من Inbox" else "فشل طباعة ملف Inbox"
                        } else {
                            JobStore.add("Copy Failed: No valid file in Inbox")
                            binding.tvCopyStatus.text = "تعذر eSCL ولا يوجد ملف PDF/JPEG صالح في Inbox"
                        }
                    }
                }
                binding.btnCopy.isEnabled = true
            }
        }
    }

    private suspend fun isPrintableDocument(file: File): Boolean = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() < 1024L) return@withContext false
        val header = ByteArray(8)
        val readCount = file.inputStream().use { it.read(header) }
        if (readCount < 4) return@withContext false
        val asAscii = String(header, 0, readCount, Charsets.US_ASCII)
        val isPdf = asAscii.startsWith("%PDF-")
        val isJpeg = (header[0].toInt() and 0xFF) == 0xFF && (header[1].toInt() and 0xFF) == 0xD8
        isPdf || isJpeg
    }

    private suspend fun repeatRawPrint(ip: String, file: File, copies: Int): Boolean =
        withContext(Dispatchers.IO) {
            if (!isPrintableDocument(file)) return@withContext false
            try {
                repeat(copies) {
                    Socket(ip, 9100).use { socket ->
                        socket.soTimeout = 15000
                        socket.getOutputStream().use { out ->
                            file.inputStream().use { it.copyTo(out) }
                            out.flush()
                        }
                    }
                }
                true
            } catch (_: Exception) {
                false
            }
        }
}
