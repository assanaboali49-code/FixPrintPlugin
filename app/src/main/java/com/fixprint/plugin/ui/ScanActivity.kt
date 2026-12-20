package com.fixprint.plugin

import android.net.Uri
import android.os.Bundle
import android.widget.ArrayAdapter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.fixprint.plugin.databinding.ActivityScanBinding
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScanActivity : AppCompatActivity() {

    private lateinit var binding: ActivityScanBinding
    private lateinit var scanEngine: HybridScanEngine

    private val importInboxLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            JobStore.add("Imported Scan: ${uri.lastPathSegment ?: "file"}")
            binding.tvScanStatus.text = "تم استيراد ملف السكان إلى المهام"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityScanBinding.inflate(layoutInflater)
        setContentView(binding.root)
        scanEngine = HybridScanEngine(this)

        val stamp = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).format(Date())
        binding.etFileName.setText("FixPrintScan [$stamp]")

        binding.spFormat.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, listOf("PDF", "JPEG")
        )
        binding.spResolution.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, listOf("200", "300", "600")
        )
        binding.spSize.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, listOf("Auto", "A4", "Letter")
        )

        binding.btnBack.setOnClickListener { finish() }
        binding.btnInbox.setOnClickListener {
            importInboxLauncher.launch(arrayOf("application/pdf", "image/*"))
        }

        binding.btnScan.setOnClickListener {
            val ip = binding.tvDeviceIp.text.toString().trim()
            val rawName = binding.etFileName.text.toString().trim().ifEmpty { "FixPrintScan_$stamp" }
            val safeName = rawName.replace(Regex("[\\\\/:*?\"<>|]"), "_")

            val config = ScanConfig(
                ip = ip,
                fileName = safeName,
                format = binding.spFormat.selectedItem.toString(),
                dpi = binding.spResolution.selectedItem.toString().toIntOrNull() ?: 300,
                color = binding.swColor.isChecked,
                landscape = binding.swLandscape.isChecked,
                twoSided = binding.swTwoSided.isChecked,
                size = binding.spSize.selectedItem.toString(),
                source = if (binding.swTwoSided.isChecked) "Feeder" else "Platen"
            )

            binding.btnScan.isEnabled = false
            binding.tvScanStatus.text = "جاري محاولة eSCL..."

            lifecycleScope.launch {
                when (val res = scanEngine.executeScan(config)) {
                    is ScanResult.Success -> {
                        val cleanPath = res.file.absolutePath.replace("//", "/")
                        JobStore.add("Scan OK (${res.mode}): ${res.file.name}")
                        binding.tvScanStatus.text = "تم السكان وحفظه في:\n$cleanPath"
                    }
                    is ScanResult.FallbackNeeded -> {
                        val cleanDir = res.inboxDir.absolutePath.replace("//", "/")
                        JobStore.add("Scan Inbox Fallback (${res.reason})")
                        binding.tvScanStatus.text =
                            "eSCL تعذر (${res.reason}). افتح Inbox لاستيراد ملف Scan-To من المجلد:\n$cleanDir"
                    }
                }
                binding.btnScan.isEnabled = true
            }
        }
    }
}
