package com.fixprint.plugin.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.print.PrintJobInfo
import android.printservice.PrintService
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.fixprint.plugin.R
import com.fixprint.plugin.data.PaperTray
import com.fixprint.plugin.data.PrinterStore

class AdvancedPrintOptionsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_advanced_options)

        @Suppress("DEPRECATION")
        val jobInfo = intent.getParcelableExtra<PrintJobInfo>(PrintService.EXTRA_PRINT_JOB_INFO)
        val store = PrinterStore(this)
        val printer = store.getById(jobInfo?.printerId?.localId ?: "") ?: store.getDefault()

        findViewById<TextView>(R.id.tvAdvPrinterName).text =
            printer?.name ?: "خيارات المهمة الحالية"

        val spTray = findViewById<Spinner>(R.id.spAdvTray)
        val trays = PaperTray.values()
        spTray.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, trays.map { it.label })

        val existingTray = jobInfo?.getAdvancedStringOption("tray")
            ?.let { runCatching { PaperTray.valueOf(it) }.getOrNull() }
            ?: printer?.defaultTray
            ?: PaperTray.AUTO
        spTray.setSelection(trays.indexOf(existingTray))

        val etUserCode = findViewById<EditText>(R.id.etAdvUserCode)
        etUserCode.setText(jobInfo?.getAdvancedStringOption("user_code") ?: printer?.userCode ?: "")

        findViewById<Button>(R.id.btnAdvCancel).setOnClickListener {
            setResult(Activity.RESULT_CANCELED)
            finish()
        }

        findViewById<Button>(R.id.btnAdvSave).setOnClickListener {
            val safeJobInfo = jobInfo ?: run {
                setResult(Activity.RESULT_CANCELED)
                finish()
                return@setOnClickListener
            }
            val builder = PrintJobInfo.Builder(safeJobInfo)
            val selectedTray = trays[spTray.selectedItemPosition]
            builder.putAdvancedOption("tray", selectedTray.name)
            builder.putAdvancedOption("user_code", etUserCode.text.toString().trim())

            val resultIntent = Intent().apply {
                putExtra(PrintService.EXTRA_PRINT_JOB_INFO, builder.build())
            }
            setResult(Activity.RESULT_OK, resultIntent)
            finish()
        }
    }
}
