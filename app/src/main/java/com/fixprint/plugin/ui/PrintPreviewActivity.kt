package com.fixprint.plugin.ui

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.fixprint.plugin.R
import com.fixprint.plugin.data.ColorModeOption
import com.fixprint.plugin.data.DuplexOption
import com.fixprint.plugin.data.OrientationOption
import com.fixprint.plugin.data.PageFilterOption
import com.fixprint.plugin.data.PageMarginOption
import com.fixprint.plugin.data.PaperSizeOption
import com.fixprint.plugin.data.PaperTray
import com.fixprint.plugin.data.PictureSizeOption
import com.fixprint.plugin.data.PrintPreset
import com.fixprint.plugin.data.PrinterConfig
import com.fixprint.plugin.data.PrinterStore
import com.fixprint.plugin.network.JobOptions
import com.fixprint.plugin.network.PrintSender
import com.fixprint.plugin.util.ComposeConfig
import com.fixprint.plugin.util.PdfComposer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class PrintPreviewActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: PrinterStore
    private var uris: List<Uri> = emptyList()
    private var isSinglePdf = false
    private var totalPages = 1
    private var currentPage = 0
    private var copies = 1

    private lateinit var ivPreview: ImageView
    private lateinit var tvPageIndicator: TextView
    private lateinit var tvCopies: TextView
    private lateinit var spPreset: Spinner
    private lateinit var spPrinter: Spinner
    private lateinit var spPageFilter: Spinner
    private lateinit var etPageRange: EditText
    private lateinit var cbReverse: CheckBox
    private lateinit var spPaperSize: Spinner
    private lateinit var llCustomSize: LinearLayout
    private lateinit var etCustomWidth: EditText
    private lateinit var etCustomHeight: EditText
    private lateinit var llImageOptions: LinearLayout
    private lateinit var spPictureSize: Spinner
    private lateinit var spNUp: Spinner
    private lateinit var spOrientation: Spinner
    private lateinit var spMargin: Spinner
    private lateinit var spColorMode: Spinner
    private lateinit var spDuplex: Spinner
    private lateinit var spTray: Spinner
    private lateinit var etUserCode: EditText

    private var printers: List<PrinterConfig> = emptyList()
    private var presets: List<PrintPreset> = emptyList()
    private val nUpChoices = listOf(1, 2, 4, 6, 8, 9, 10, 12, 16, 24)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_print_preview)

        store = PrinterStore(this)
        printers = store.list()
        if (printers.isEmpty()) {
            Toast.makeText(this, "أضف طابعة أولاً من الشاشة الرئيسية", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        uris = extractIncomingUris(intent)
        if (uris.isEmpty()) {
            Toast.makeText(this, "لا يوجد ملف أو صورة للمعاينة", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        isSinglePdf = uris.size == 1 && PdfComposer.isPdf(this, uris[0])

        bindViews()
        setupSpinners()
        loadInitialPreview()
    }

    @Suppress("DEPRECATION")
    private fun extractIncomingUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        intent.getParcelableArrayListExtra<Uri>("uris")?.takeIf { it.isNotEmpty() }?.let { return it }
        return when (intent.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { listOf(it) } ?: emptyList()
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
            Intent.ACTION_VIEW -> intent.data?.let { listOf(it) } ?: emptyList()
            else -> emptyList()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun bindViews() {
        ivPreview = findViewById(R.id.ivPreview)
        tvPageIndicator = findViewById(R.id.tvPageIndicator)
        tvCopies = findViewById(R.id.tvCopies)
        spPreset = findViewById(R.id.spPreset)
        spPrinter = findViewById(R.id.spPrinter)
        spPageFilter = findViewById(R.id.spPageFilter)
        etPageRange = findViewById(R.id.etPageRange)
        cbReverse = findViewById(R.id.cbReverse)
        spPaperSize = findViewById(R.id.spPaperSize)
        llCustomSize = findViewById(R.id.llCustomSize)
        etCustomWidth = findViewById(R.id.etCustomWidth)
        etCustomHeight = findViewById(R.id.etCustomHeight)
        llImageOptions = findViewById(R.id.llImageOptions)
        spPictureSize = findViewById(R.id.spPictureSize)
        spNUp = findViewById(R.id.spNUp)
        spOrientation = findViewById(R.id.spOrientation)
        spMargin = findViewById(R.id.spMargin)
        spColorMode = findViewById(R.id.spColorMode)
        spDuplex = findViewById(R.id.spDuplex)
        spTray = findViewById(R.id.spTray)
        etUserCode = findViewById(R.id.etUserCode)

        llImageOptions.visibility = if (isSinglePdf) View.GONE else View.VISIBLE

        findViewById<Button>(R.id.btnCopiesMinus).setOnClickListener {
            copies = (copies - 1).coerceAtLeast(1)
            tvCopies.text = copies.toString()
        }
        findViewById<Button>(R.id.btnCopiesPlus).setOnClickListener {
            copies = (copies + 1).coerceAtMost(999)
            tvCopies.text = copies.toString()
        }
        findViewById<Button>(R.id.btnPrevPage).setOnClickListener {
            if (currentPage > 0) {
                currentPage--
                renderCurrentPage()
            }
        }
        findViewById<Button>(R.id.btnNextPage).setOnClickListener {
            if (currentPage < totalPages - 1) {
                currentPage++
                renderCurrentPage()
            }
        }
        findViewById<Button>(R.id.btnSavePreset).setOnClickListener { promptSavePreset() }
        findViewById<Button>(R.id.btnPrintNow).setOnClickListener { executePrint() }
    }

    private fun setupSpinners() {
        spPrinter.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, printers.map { "${it.name} (${it.ip})" })
        spPageFilter.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, PageFilterOption.values().map { it.label })
        spPaperSize.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, PaperSizeOption.values().map { it.label })
        spPictureSize.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, PictureSizeOption.values().map { it.label })
        spNUp.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf(
                "1 صورة في الورقة",
                "2 صور في الورقة (1×2)",
                "4 صور في الورقة (2×2)",
                "6 صور في الورقة (2×3)",
                "8 صور في الورقة (2×4)",
                "9 صور في الورقة (3×3)",
                "10 صور في الورقة (2×5)",
                "12 صورة في الورقة (3×4)",
                "16 صورة في الورقة (4×4)",
                "24 صورة في الورقة (4×6)"
            )
        )
        spOrientation.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, OrientationOption.values().map { it.label })
        spMargin.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, PageMarginOption.values().map { it.label })
        spMargin.setSelection(PageMarginOption.NARROW.ordinal)
        spColorMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ColorModeOption.values().map { it.label })
        spDuplex.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, DuplexOption.values().map { it.label })
        spTray.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, PaperTray.values().map { it.label })

        val def = printers[0]
        spTray.setSelection(PaperTray.values().indexOf(def.defaultTray))
        etUserCode.setText(def.userCode)
        etCustomWidth.setText("32")
        etCustomHeight.setText("48")

        spPageFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                etPageRange.visibility = if (PageFilterOption.values()[pos] == PageFilterOption.RANGE) View.VISIBLE else View.GONE
            }
        }

        spPaperSize.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                llCustomSize.visibility = if (PaperSizeOption.values()[pos] == PaperSizeOption.CUSTOM) View.VISIBLE else View.GONE
            }
        }

        reloadPresetsSpinner()
    }

    private fun reloadPresetsSpinner() {
        presets = store.listPresets()
        val labels = listOf("— اختر قالب جاهز —") + presets.map { it.name }
        spPreset.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        spPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (pos > 0) applyPreset(presets[pos - 1])
            }
        }
    }

    private fun applyPreset(p: PrintPreset) {
        spPaperSize.setSelection(p.paperSize.ordinal)
        etCustomWidth.setText((p.customWidthMm / 10f).toString())
        etCustomHeight.setText((p.customHeightMm / 10f).toString())
        spPictureSize.setSelection(p.pictureSize.ordinal)
        spNUp.setSelection(nUpChoices.indexOf(p.nUp).coerceAtLeast(0))
        spMargin.setSelection(p.margin.ordinal)
        spOrientation.setSelection(p.orientation.ordinal)
        spColorMode.setSelection(p.colorMode.ordinal)
        spDuplex.setSelection(p.duplex.ordinal)
        spTray.setSelection(p.tray.ordinal)
        Toast.makeText(this, "تم تطبيق القالب: ${p.name}", Toast.LENGTH_SHORT).show()
    }

    private fun promptSavePreset() {
        val input = EditText(this).apply { hint = "اسم القالب (مثال: ألوان 32×48)" }
        AlertDialog.Builder(this)
            .setTitle("حفظ قالب طباعة")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                store.savePreset(
                    PrintPreset(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        paperSize = PaperSizeOption.values()[spPaperSize.selectedItemPosition],
                        customWidthMm = (etCustomWidth.text.toString().toFloatOrNull() ?: 32f) * 10f,
                        customHeightMm = (etCustomHeight.text.toString().toFloatOrNull() ?: 48f) * 10f,
                        pictureSize = PictureSizeOption.values()[spPictureSize.selectedItemPosition],
                        nUp = nUpChoices[spNUp.selectedItemPosition],
                        margin = PageMarginOption.values()[spMargin.selectedItemPosition],
                        orientation = OrientationOption.values()[spOrientation.selectedItemPosition],
                        colorMode = ColorModeOption.values()[spColorMode.selectedItemPosition],
                        duplex = DuplexOption.values()[spDuplex.selectedItemPosition],
                        tray = PaperTray.values()[spTray.selectedItemPosition]
                    )
                )
                reloadPresetsSpinner()
                Toast.makeText(this, "تم حفظ القالب", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun loadInitialPreview() {
        scope.launch {
            totalPages = withContext(Dispatchers.IO) {
                if (isSinglePdf) PdfComposer.countPdfPages(this@PrintPreviewActivity, uris[0]) else uris.size
            }
            currentPage = 0
            renderCurrentPage()
        }
    }

    private fun renderCurrentPage() {
        tvPageIndicator.text = "${currentPage + 1} / $totalPages"
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                if (isSinglePdf) PdfComposer.renderPdfPageThumbnail(this@PrintPreviewActivity, uris[0], currentPage)
                else PdfComposer.decodeAndRotateBitmap(this@PrintPreviewActivity, uris[currentPage])
            }
            if (bmp != null) ivPreview.setImageBitmap(bmp)
        }
    }

    private fun executePrint() {
        val printer = printers[spPrinter.selectedItemPosition]
        val paperSize = PaperSizeOption.values()[spPaperSize.selectedItemPosition]
        val customW = (etCustomWidth.text.toString().toFloatOrNull() ?: 32f) * 10f
        val customH = (etCustomHeight.text.toString().toFloatOrNull() ?: 48f) * 10f
        val composeCfg = ComposeConfig(
            paperSize = paperSize,
            customWidthMm = customW,
            customHeightMm = customH,
            pictureSize = PictureSizeOption.values()[spPictureSize.selectedItemPosition],
            nUp = nUpChoices[spNUp.selectedItemPosition],
            margin = PageMarginOption.values()[spMargin.selectedItemPosition],
            orientation = OrientationOption.values()[spOrientation.selectedItemPosition],
            pageFilter = PageFilterOption.values()[spPageFilter.selectedItemPosition],
            pageRangeText = etPageRange.text.toString().trim(),
            reverse = cbReverse.isChecked
        )
        val colorMode = ColorModeOption.values()[spColorMode.selectedItemPosition]
        val duplex = DuplexOption.values()[spDuplex.selectedItemPosition]
        val jobOpts = JobOptions(
            jobName = "FixPrint v2 Job",
            copies = copies,
            color = colorMode == ColorModeOption.COLOR,
            duplexMode = duplex.code,
            paperSize = paperSize,
            customWidthMm = customW,
            customHeightMm = customH,
            tray = PaperTray.values()[spTray.selectedItemPosition],
            userCode = etUserCode.text.toString().trim()
        )

        Toast.makeText(this, "جاري التجهيز والإرسال إلى ${printer.name}...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val pdfBytes = PdfComposer.composeUrisToPdf(this@PrintPreviewActivity, uris, composeCfg)
                    PrintSender.sendPdf(printer, pdfBytes, jobOpts).getOrThrow()
                }
            }
            if (res.isSuccess) {
                Toast.makeText(this@PrintPreviewActivity, "تم إرسال المهمة بنجاح إلى ${printer.name}", Toast.LENGTH_LONG).show()
                finish()
            } else {
                Toast.makeText(this@PrintPreviewActivity, "فشل الطباعة: ${res.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
