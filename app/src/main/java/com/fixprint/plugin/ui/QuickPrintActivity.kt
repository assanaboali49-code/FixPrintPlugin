package com.fixprint.plugin.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.fixprint.plugin.data.PrinterStore
import com.fixprint.plugin.network.JobOptions
import com.fixprint.plugin.network.PrintSender
import com.fixprint.plugin.util.ComposeConfig
import com.fixprint.plugin.util.PdfComposer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class QuickPrintActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appCtx = applicationContext
        val uris = extractUris(intent)
        if (uris.isEmpty()) {
            Toast.makeText(appCtx, "لا يوجد ملف أو صورة للطباعة", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val printer = PrinterStore(appCtx).getDefault()
        if (printer == null) {
            Toast.makeText(appCtx, "أضف طابعة افتراضية أولاً من FixPrint", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        Toast.makeText(appCtx, "جاري الطباعة على ${printer.name}...", Toast.LENGTH_SHORT).show()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val res = runCatching {
                val pdfBytes = PdfComposer.composeUrisToPdf(appCtx, uris, ComposeConfig())
                PrintSender.sendPdf(printer, pdfBytes, JobOptions(jobName = "FixPrint Quick", tray = printer.defaultTray, userCode = printer.userCode)).getOrThrow()
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    appCtx,
                    if (res.isSuccess) "تم الإرسال إلى ${printer.name} بنجاح" else "فشل الإرسال: ${res.exceptionOrNull()?.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        finish()
    }

    @Suppress("DEPRECATION")
    private fun extractUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { listOf(it) } ?: emptyList()
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
            else -> emptyList()
        }
    }
}
