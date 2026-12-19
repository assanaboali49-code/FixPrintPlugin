package com.fixprint.plugin.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundlepackage com.fixprint.plugin.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fixprint.plugin.R
import com.fixprint.plugin.data.PaperTray
import com.fixprint.plugin.data.PrintProtocol
import com.fixprint.plugin.data.PrinterBrand
import com.fixprint.plugin.data.PrinterConfig
import com.fixprint.plugin.data.PrinterStore
import com.fixprint.plugin.network.JobOptions
import com.fixprint.plugin.network.NetworkDiscovery
import com.fixprint.plugin.network.PrintSender
import com.fixprint.plugin.network.SnmpClient
import com.fixprint.plugin.util.PdfComposer
import com.fixprint.plugin.util.TestPageGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var store: PrinterStore
    private lateinit var discovery: NetworkDiscovery
    private lateinit var adapter: PrinterAdapter
    private lateinit var tvEmpty: TextView
    private lateinit var tvDiscoveryStatus: TextView
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var idCardFront: Uri? = null
    private var isSendingJob = false
    private var sendingDialog: AlertDialog? = null

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            uris.forEach { u ->
                runCatching {
                    contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            val clip = ClipData.newUri(contentResolver, "SelectedFiles", uris.first())
            for (i in 1 until uris.size) {
                clip.addItem(ClipData.Item(uris[i]))
            }
            val intent = Intent(this, PrintPreviewActivity::class.java).apply {
                putParcelableArrayListExtra("uris", ArrayList(uris))
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }
    }

    private val pickIdFrontLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            idCardFront = uri
            Toast.makeText(this, "اختر صورة ضهر البطاقة الآن", Toast.LENGTH_SHORT).show()
            pickIdBackLauncher.launch(arrayOf("image/*"))
        }
    }

    private val pickIdBackLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { backUri: Uri? ->
        val frontUri = idCardFront ?: return@registerForActivityResult
        if (backUri != null) printIdCard(frontUri, backUri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = PrinterStore(this)
        discovery = NetworkDiscovery(this)
        tvEmpty = findViewById(R.id.tvEmptyState)
        tvDiscoveryStatus = findViewById(R.id.tvDiscoveryStatus)

        val rv = findViewById<RecyclerView>(R.id.rvPrinters)
        rv.layoutManager = LinearLayoutManager(this)
        adapter = PrinterAdapter(
            items = emptyList(),
            onSetDefault = {
                store.setDefault(it.id)
                refreshList()
                Toast.makeText(this, "تم تعيين ${it.name} كطابعة افتراضية", Toast.LENGTH_SHORT).show()
            },
            onTest = { testPrinter(it) },
            onSnmp = { querySnmp(it) },
            onTestPage = { sendCmykTestPage(it) },
            onEws = {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://${it.ip}"))) }
                    .onFailure { Toast.makeText(this, "تعذر فتح المتصفح", Toast.LENGTH_SHORT).show() }
            },
            onEdit = { showAddEditDialog(it) },
            onDelete = { printer ->
                AlertDialog.Builder(this)
                    .setTitle("حذف الطابعة")
                    .setMessage("هل تريد حذف الطابعة «${printer.name}» (${printer.ip})؟")
                    .setPositiveButton("حذف") { _, _ ->
                        store.delete(printer.id)
                        refreshList()
                        Toast.makeText(this, "تم حذف ${printer.name}", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
        )
        rv.adapter = adapter

        findViewById<Button>(R.id.btnEnablePlugin).setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_PRINT_SETTINGS)) }
                .onFailure { Toast.makeText(this, "افتح الإعدادات ← الطباعة ← فعّل FixPrint", Toast.LENGTH_LONG).show() }
        }
        findViewById<Button>(R.id.btnQuickPrint).setOnClickListener {
            pickFilesLauncher.launch(arrayOf("application/pdf", "image/*"))
        }
        findViewById<Button>(R.id.btnIdCard).setOnClickListener {
            if (isSendingJob) return@setOnClickListener
            if (store.getDefault() == null) {
                Toast.makeText(this, "أضف طابعة أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "اختر صورة وش البطاقة أولاً", Toast.LENGTH_SHORT).show()
            pickIdFrontLauncher.launch(arrayOf("image/*"))
        }
        findViewById<Button>(R.id.btnScan).setOnClickListener {
            startActivity(Intent(this, ScanActivity::class.java))
        }
        findViewById<Button>(R.id.btnAddPrinter).setOnClickListener { showAddEditDialog(null) }
        findViewById<Button>(R.id.btnDiscover).setOnClickListener { runDiscovery() }

        refreshList()
    }

    override fun onDestroy() {
        sendingDialog?.dismiss()
        sendingDialog = null
        discovery.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshList() {
        val list = store.list()
        adapter.update(list)
        tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun setJobLock(locked: Boolean, label: String = "") {
        isSendingJob = locked
        if (locked) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(48, 36, 48, 36)
                gravity = Gravity.CENTER_VERTICAL
                addView(ProgressBar(this@MainActivity))
                addView(TextView(this@MainActivity).apply {
                    text = label
                    setPadding(32, 0, 0, 0)
                    textSize = 14f
                })
            }
            sendingDialog = AlertDialog.Builder(this)
                .setTitle("جاري الإرسال")
                .setView(row)
                .setCancelable(false)
                .show()
        } else {
            sendingDialog?.dismiss()
            sendingDialog = null
        }
    }

    private fun printIdCard(front: Uri, back: Uri) {
        if (isSendingJob) return
        val printer = store.getDefault() ?: return
        setJobLock(true, "جاري تجهيز البطاقة وش وضهر وإرسالها إلى ${printer.name}...")
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = PdfComposer.composeIdCardPdf(this@MainActivity, front, back)
                    val opts = JobOptions(jobName = "ID Card", tray = printer.defaultTray, userCode = printer.userCode)
                    PrintSender.sendPdf(printer, bytes, opts).getOrThrow()
                }
            }
            setJobLock(false)
            AlertDialog.Builder(this@MainActivity)
                .setTitle(if (res.isSuccess) "تم إرسال البطاقة ✓" else "فشل إرسال البطاقة")
                .setMessage(
                    if (res.isSuccess) "تم إرسال أمر طباعة البطاقة (وش وضهر) بنجاح إلى ${printer.name}."
                    else "السبب: ${res.exceptionOrNull()?.message ?: "خطأ غير معروف"}"
                )
                .setCancelable(false)
                .setPositiveButton("حسناً", null)
                .show()
        }
    }

    private fun sendCmykTestPage(printer: PrinterConfig) {
        if (isSendingJob) return
        setJobLock(true, "جاري إرسال صفحة اختبار CMYK إلى ${printer.name}...")
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                val pdfBytes = TestPageGenerator.generateCmykTestPdf(printer.name, printer.ip)
                PrintSender.sendPdf(printer, pdfBytes, JobOptions(jobName = "FixPrint CMYK Test", userCode = printer.userCode))
            }
            setJobLock(false)
            AlertDialog.Builder(this@MainActivity)
                .setTitle(if (res.isSuccess) "تم إرسال صفحة الاختبار ✓" else "فشل الإرسال")
                .setMessage(
                    if (res.isSuccess) "تم إرسال صفحة اختبار CMYK بنجاح إلى ${printer.name}."
                    else "السبب: ${res.exceptionOrNull()?.message ?: "خطأ غير معروف"}"
                )
                .setCancelable(false)
                .setPositiveButton("حسناً", null)
                .show()
        }
    }

    private fun querySnmp(printer: PrinterConfig) {
        Toast.makeText(this, "جاري قراءة الحبر والعداد عبر SNMP...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) { SnmpClient.queryStatus(printer.ip) }
            val msg = res.getOrNull()?.let { report ->
                val sb = StringBuilder()
                sb.append("الموديل:\n").append(report.description).append("\n\n")
                sb.append("إجمالي العداد: ").append(report.totalPages?.toString() ?: "غير متاح").append("\n\n")
                if (report.supplies.isNotEmpty()) {
                    sb.append("مستويات الحبر والمستهلكات:\n")
                    for ((k, v) in report.supplies) sb.append("• ").append(k).append(": ").append(v).append("\n")
                } else {
                    sb.append("لم يتم العثور على قراءات حبر (تأكد من تفعيل SNMP v1 public).")
                }
                sb.toString()
            } ?: "تعذرت القراءة: ${res.exceptionOrNull()?.message}"

            AlertDialog.Builder(this@MainActivity)
                .setTitle("حالة ${printer.name}")
                .setMessage(msg)
                .setPositiveButton("حسناً", null)
                .show()
        }
    }

    private fun runDiscovery() {
        tvDiscoveryStatus.visibility = View.VISIBLE
        tvDiscoveryStatus.text = "جاري البحث عن الطابعات على شبكة الواي فاي..."
        var foundCount = 0
        discovery.discover(
            durationMs = 6000L,
            onFound = { config ->
                foundCount++
                if (store.list().none { it.ip == config.ip }) {
                    store.save(config)
                    refreshList()
                }
                tvDiscoveryStatus.text = "تم اكتشاف $foundCount طابعة..."
            },
            onFinished = {
                tvDiscoveryStatus.text = if (foundCount > 0) "انتهى البحث — تم العثور على $foundCount طابعة"
                else "لم يتم العثور على طابعات تلقائيًا. يمكنك الإضافة يدويًا بالـ IP."
            }
        )
    }

    private fun testPrinter(printer: PrinterConfig) {
        Toast.makeText(this, "جاري اختبار الاتصال بـ ${printer.ip}:${printer.port}...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) { PrintSender.testConnection(printer) }
            Toast.makeText(
                this@MainActivity,
                if (res.isSuccess) "متصلة! زمن الاستجابة: ${res.getOrNull()} ms" else "فشل الاتصال: ${res.exceptionOrNull()?.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showAddEditDialog(existing: PrinterConfig?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_add_printer, null)
        val etName = view.findViewById<EditText>(R.id.etName)
        val etIp = view.findViewById<EditText>(R.id.etIp)
        val etPort = view.findViewById<EditText>(R.id.etPort)
        val spProtocol = view.findViewById<Spinner>(R.id.spProtocol)
        val spBrand = view.findViewById<Spinner>(R.id.spBrand)
        val etIppPath = view.findViewById<EditText>(R.id.etIppPath)
        val spTray = view.findViewById<Spinner>(R.id.spTray)
        val etUserCode = view.findViewById<EditText>(R.id.etUserCode)
        val cbDefault = view.findViewById<CheckBox>(R.id.cbSetDefault)

        val protocols = PrintProtocol.values()
        spProtocol.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, protocols.map { it.label })
        val brands = PrinterBrand.values()
        spBrand.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, brands.map { it.label })
        val trays = PaperTray.values()
        spTray.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, trays.map { it.label })

        if (existing != null) {
            etName.setText(existing.name)
            etIp.setText(existing.ip)
            etPort.setText(existing.port.toString())
            spProtocol.setSelection(protocols.indexOf(existing.protocol))
            spBrand.setSelection(brands.indexOf(existing.brand))
            etIppPath.setText(existing.ippPath)
            spTray.setSelection(trays.indexOf(existing.defaultTray))
            etUserCode.setText(existing.userCode)
            cbDefault.isChecked = existing.isDefault
        } else {
            etPort.setText("9100")
            etIppPath.setText("/ipp/print")
            cbDefault.isChecked = store.list().isEmpty()
        }

        spProtocol.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val selected = protocols[pos]
                etIppPath.visibility = if (selected == PrintProtocol.IPP_631) View.VISIBLE else View.GONE
                val currentPort = etPort.text.toString().toIntOrNull()
                if (existing == null || currentPort == 9100 || currentPort == 631) {
                    etPort.setText(selected.defaultPort.toString())
                }
            }
        }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "إضافة طابعة جديدة" else "تعديل الطابعة")
            .setView(view)
            .setPositiveButton("حفظ") { _, _ ->
                val ip = etIp.text.toString().trim()
                if (ip.isEmpty()) {
                    Toast.makeText(this, "عنوان الـ IP مطلوب", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val protocol = protocols[spProtocol.selectedItemPosition]
                store.save(
                    PrinterConfig(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = etName.text.toString().trim().ifEmpty { ip },
                        ip = ip,
                        port = etPort.text.toString().toIntOrNull() ?: protocol.defaultPort,
                        protocol = protocol,
                        brand = brands[spBrand.selectedItemPosition],
                        ippPath = etIppPath.text.toString().trim().ifEmpty { "/ipp/print" },
                        defaultTray = trays[spTray.selectedItemPosition],
                        userCode = etUserCode.text.toString().trim(),
                        isDefault = cbDefault.isChecked
                    )
                )
                refreshList()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
import android.provider.Settings
import android.view.LayoutInflater
import android.view.Viewpackage com.fixprint.plugin.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fixprint.plugin.R
import com.fixprint.plugin.data.PaperTray
import com.fixprint.plugin.data.PrintProtocol
import com.fixprint.plugin.data.PrinterBrand
import com.fixprint.plugin.data.PrinterConfig
import com.fixprint.plugin.data.PrinterStore
import com.fixprint.plugin.network.JobOptions
import com.fixprint.plugin.network.NetworkDiscovery
import com.fixprint.plugin.network.PrintSender
import com.fixprint.plugin.network.SnmpClient
import com.fixprint.plugin.util.PdfComposer
import com.fixprint.plugin.util.TestPageGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var store: PrinterStore
    private lateinit var discovery: NetworkDiscovery
    private lateinit var adapter: PrinterAdapter
    private lateinit var tvEmpty: TextView
    private lateinit var tvDiscoveryStatus: TextView
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var idCardFront: Uri? = null
    private var isSendingJob = false
    private var sendingDialog: AlertDialog? = null

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            uris.forEach { u ->
                runCatching {
                    contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            val clip = ClipData.newUri(contentResolver, "SelectedFiles", uris.first())
            for (i in 1 until uris.size) {
                clip.addItem(ClipData.Item(uris[i]))
            }
            val intent = Intent(this, PrintPreviewActivity::class.java).apply {
                putParcelableArrayListExtra("uris", ArrayList(uris))
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }
    }

    private val pickIdFrontLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            idCardFront = uri
            Toast.makeText(this, "اختر صورة ضهر البطاقة الآن", Toast.LENGTH_SHORT).show()
            pickIdBackLauncher.launch(arrayOf("image/*"))
        }
    }

    private val pickIdBackLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { backUri: Uri? ->
        val frontUri = idCardFront ?: return@registerForActivityResult
        if (backUri != null) printIdCard(frontUri, backUri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = PrinterStore(this)
        discovery = NetworkDiscovery(this)
        tvEmpty = findViewById(R.id.tvEmptyState)
        tvDiscoveryStatus = findViewById(R.id.tvDiscoveryStatus)

        val rv = findViewById<RecyclerView>(R.id.rvPrinters)
        rv.layoutManager = LinearLayoutManager(this)
        adapter = PrinterAdapter(
            items = emptyList(),
            onSetDefault = {
                store.setDefault(it.id)
                refreshList()
                Toast.makeText(this, "تم تعيين ${it.name} كطابعة افتراضية", Toast.LENGTH_SHORT).show()
            },
            onTest = { testPrinter(it) },
            onSnmp = { querySnmp(it) },
            onTestPage = { sendCmykTestPage(it) },
            onEws = {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://${it.ip}"))) }
                    .onFailure { Toast.makeText(this, "تعذر فتح المتصفح", Toast.LENGTH_SHORT).show() }
            },
            onEdit = { showAddEditDialog(it) },
            onDelete = { printer ->
                AlertDialog.Builder(this)
                    .setTitle("حذف الطابعة")
                    .setMessage("هل تريد حذف الطابعة «${printer.name}» (${printer.ip})؟")
                    .setPositiveButton("حذف") { _, _ ->
                        store.delete(printer.id)
                        refreshList()
                        Toast.makeText(this, "تم حذف ${printer.name}", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
        )
        rv.adapter = adapter

        findViewById<Button>(R.id.btnEnablePlugin).setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_PRINT_SETTINGS)) }
                .onFailure { Toast.makeText(this, "افتح الإعدادات ← الطباعة ← فعّل FixPrint", Toast.LENGTH_LONG).show() }
        }
        findViewById<Button>(R.id.btnQuickPrint).setOnClickListener {
            pickFilesLauncher.launch(arrayOf("application/pdf", "image/*"))
        }
        findViewById<Button>(R.id.btnIdCard).setOnClickListener {
            if (isSendingJob) return@setOnClickListener
            if (store.getDefault() == null) {
                Toast.makeText(this, "أضف طابعة أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "اختر صورة وش البطاقة أولاً", Toast.LENGTH_SHORT).show()
            pickIdFrontLauncher.launch(arrayOf("image/*"))
        }
        findViewById<Button>(R.id.btnScan).setOnClickListener {
            startActivity(Intent(this, ScanActivity::class.java))
        }
        findViewById<Button>(R.id.btnAddPrinter).setOnClickListener { showAddEditDialog(null) }
        findViewById<Button>(R.id.btnDiscover).setOnClickListener { runDiscovery() }

        refreshList()
    }

    override fun onDestroy() {
        sendingDialog?.dismiss()
        sendingDialog = null
        discovery.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshList() {
        val list = store.list()
        adapter.update(list)
        tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun setJobLock(locked: Boolean, label: String = "") {
        isSendingJob = locked
        if (locked) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(48, 36, 48, 36)
                gravity = Gravity.CENTER_VERTICAL
                addView(ProgressBar(this@MainActivity))
                addView(TextView(this@MainActivity).apply {
                    text = label
                    setPadding(32, 0, 0, 0)
                    textSize = 14f
                })
            }
            sendingDialog = AlertDialog.Builder(this)
                .setTitle("جاري الإرسال")
                .setView(row)
                .setCancelable(false)
                .show()
        } else {
            sendingDialog?.dismiss()
            sendingDialog = null
        }
    }

    private fun printIdCard(front: Uri, back: Uri) {
        if (isSendingJob) return
        val printer = store.getDefault() ?: return
        setJobLock(true, "جاري تجهيز البطاقة وش وضهر وإرسالها إلى ${printer.name}...")
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = PdfComposer.composeIdCardPdf(this@MainActivity, front, back)
                    val opts = JobOptions(jobName = "ID Card", tray = printer.defaultTray, userCode = printer.userCode)
                    PrintSender.sendPdf(printer, bytes, opts).getOrThrow()
                }
            }
            setJobLock(false)
            AlertDialog.Builder(this@MainActivity)
                .setTitle(if (res.isSuccess) "تم إرسال البطاقة ✓" else "فشل إرسال البطاقة")
                .setMessage(
                    if (res.isSuccess) "تم إرسال أمر طباعة البطاقة (وش وضهر) بنجاح إلى ${printer.name}."
                    else "السبب: ${res.exceptionOrNull()?.message ?: "خطأ غير معروف"}"
                )
                .setCancelable(false)
                .setPositiveButton("حسناً", null)
                .show()
        }
    }

    private fun sendCmykTestPage(printer: PrinterConfig) {
        if (isSendingJob) return
        setJobLock(true, "جاري إرسال صفحة اختبار CMYK إلى ${printer.name}...")
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                val pdfBytes = TestPageGenerator.generateCmykTestPdf(printer.name, printer.ip)
                PrintSender.sendPdf(printer, pdfBytes, JobOptions(jobName = "FixPrint CMYK Test", userCode = printer.userCode))
            }
            setJobLock(false)
            AlertDialog.Builder(this@MainActivity)
                .setTitle(if (res.isSuccess) "تم إرسال صفحة الاختبار ✓" else "فشل الإرسال")
                .setMessage(
                    if (res.isSuccess) "تم إرسال صفحة اختبار CMYK بنجاح إلى ${printer.name}."
                    else "السبب: ${res.exceptionOrNull()?.message ?: "خطأ غير معروف"}"
                )
                .setCancelable(false)
                .setPositiveButton("حسناً", null)
                .show()
        }
    }

    private fun querySnmp(printer: PrinterConfig) {
        Toast.makeText(this, "جاري قراءة الحبر والعداد عبر SNMP...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) { SnmpClient.queryStatus(printer.ip) }
            val msg = res.getOrNull()?.let { report ->
                val sb = StringBuilder()
                sb.append("الموديل:\n").append(report.description).append("\n\n")
                sb.append("إجمالي العداد: ").append(report.totalPages?.toString() ?: "غير متاح").append("\n\n")
                if (report.supplies.isNotEmpty()) {
                    sb.append("مستويات الحبر والمستهلكات:\n")
                    for ((k, v) in report.supplies) sb.append("• ").append(k).append(": ").append(v).append("\n")
                } else {
                    sb.append("لم يتم العثور على قراءات حبر (تأكد من تفعيل SNMP v1 public).")
                }
                sb.toString()
            } ?: "تعذرت القراءة: ${res.exceptionOrNull()?.message}"

            AlertDialog.Builder(this@MainActivity)
                .setTitle("حالة ${printer.name}")
                .setMessage(msg)
                .setPositiveButton("حسناً", null)
                .show()
        }
    }

    private fun runDiscovery() {
        tvDiscoveryStatus.visibility = View.VISIBLE
        tvDiscoveryStatus.text = "جاري البحث عن الطابعات على شبكة الواي فاي..."
        var foundCount = 0
        discovery.discover(
            durationMs = 6000L,
            onFound = { config ->
                foundCount++
                if (store.list().none { it.ip == config.ip }) {
                    store.save(config)
                    refreshList()
                }
                tvDiscoveryStatus.text = "تم اكتشاف $foundCount طابعة..."
            },
            onFinished = {
                tvDiscoveryStatus.text = if (foundCount > 0) "انتهى البحث — تم العثور على $foundCount طابعة"
                else "لم يتم العثور على طابعات تلقائيًا. يمكنك الإضافة يدويًا بالـ IP."
            }
        )
    }

    private fun testPrinter(printer: PrinterConfig) {
        Toast.makeText(this, "جاري اختبار الاتصال بـ ${printer.ip}:${printer.port}...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) { PrintSender.testConnection(printer) }
            Toast.makeText(
                this@MainActivity,
                if (res.isSuccess) "متصلة! زمن الاستجابة: ${res.getOrNull()} ms" else "فشل الاتصال: ${res.exceptionOrNull()?.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showAddEditDialog(existing: PrinterConfig?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_add_printer, null)
        val etName = view.findViewById<EditText>(R.id.etName)
        val etIp = view.findViewById<EditText>(R.id.etIp)
        val etPort = view.findViewById<EditText>(R.id.etPort)
        val spProtocol = view.findViewById<Spinner>(R.id.spProtocol)
        val spBrand = view.findViewById<Spinner>(R.id.spBrand)
        val etIppPath = view.findViewById<EditText>(R.id.etIppPath)
        val spTray = view.findViewById<Spinner>(R.id.spTray)
        val etUserCode = view.findViewById<EditText>(R.id.etUserCode)
        val cbDefault = view.findViewById<CheckBox>(R.id.cbSetDefault)

        val protocols = PrintProtocol.values()
        spProtocol.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, protocols.map { it.label })
        val brands = PrinterBrand.values()
        spBrand.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, brands.map { it.label })
        val trays = PaperTray.values()
        spTray.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, trays.map { it.label })

        if (existing != null) {
            etName.setText(existing.name)
            etIp.setText(existing.ip)
            etPort.setText(existing.port.toString())
            spProtocol.setSelection(protocols.indexOf(existing.protocol))
            spBrand.setSelection(brands.indexOf(existing.brand))
            etIppPath.setText(existing.ippPath)
            spTray.setSelection(trays.indexOf(existing.defaultTray))
            etUserCode.setText(existing.userCode)
            cbDefault.isChecked = existing.isDefault
        } else {
            etPort.setText("9100")
            etIppPath.setText("/ipp/print")
            cbDefault.isChecked = store.list().isEmpty()
        }

        spProtocol.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val selected = protocols[pos]
                etIppPath.visibility = if (selected == PrintProtocol.IPP_631) View.VISIBLE else View.GONE
                val currentPort = etPort.text.toString().toIntOrNull()
                if (existing == null || currentPort == 9100 || currentPort == 631) {
                    etPort.setText(selected.defaultPort.toString())
                }
            }
        }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "إضافة طابعة جديدة" else "تعديل الطابعة")
            .setView(view)
            .setPositiveButton("حفظ") { _, _ ->
                val ip = etIp.text.toString().trim()
                if (ip.isEmpty()) {
                    Toast.makeText(this, "عنوان الـ IP مطلوب", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val protocol = protocols[spProtocol.selectedItemPosition]
                store.save(
                    PrinterConfig(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = etName.text.toString().trim().ifEmpty { ip },
                        ip = ip,
                        port = etPort.text.toString().toIntOrNull() ?: protocol.defaultPort,
                        protocol = protocol,
                        brand = brands[spBrand.selectedItemPosition],
                        ippPath = etIppPath.text.toString().trim().ifEmpty { "/ipp/print" },
                        defaultTray = trays[spTray.selectedItemPosition],
                        userCode = etUserCode.text.toString().trim(),
                        isDefault = cbDefault.isChecked
                    )
                )
                refreshList()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fixprint.plugin.R
import com.fixprint.plugin.data.PaperTray
import com.fixprint.plugin.data.PrintProtocol
import com.fixprint.plugin.data.PrinterBrand
import com.fixprint.plugin.data.PrinterConfig
import com.fixprint.plugin.data.PrinterStore
import com.fixprint.plugin.network.JobOptions
import com.fixprint.plugin.network.NetworkDiscovery
import com.fixprint.plugin.network.PrintSender
import com.fixprint.plugin.network.SnmpClient
import com.fixprint.plugin.util.PdfComposer
import com.fixprint.plugin.util.TestPageGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var store: PrinterStore
    private lateinit var discovery: NetworkDiscovery
    private lateinit var adapter: PrinterAdapter
    private lateinit var tvEmpty: TextView
    private lateinit var tvDiscoveryStatus: TextView
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var idCardFront: Uri? = null

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            uris.forEach { u ->
                runCatching {
                    contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            val clip = ClipData.newUri(contentResolver, "SelectedFiles", uris.first())
            for (i in 1 until uris.size) {
                clip.addItem(ClipData.Item(uris[i]))
            }
            val intent = Intent(this, PrintPreviewActivity::class.java).apply {
                putParcelableArrayListExtra("uris", ArrayList(uris))
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }
    }

    private val pickIdFrontLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            idCardFront = uri
            Toast.makeText(this, "اختر صورة ضهر البطاقة الآن", Toast.LENGTH_SHORT).show()
            pickIdBackLauncher.launch(arrayOf("image/*"))
        }
    }

    private val pickIdBackLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { backUri: Uri? ->
        val frontUri = idCardFront ?: return@registerForActivityResult
        if (backUri != null) printIdCard(frontUri, backUri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = PrinterStore(this)
        discovery = NetworkDiscovery(this)
        tvEmpty = findViewById(R.id.tvEmptyState)
        tvDiscoveryStatus = findViewById(R.id.tvDiscoveryStatus)

        val rv = findViewById<RecyclerView>(R.id.rvPrinters)
        rv.layoutManager = LinearLayoutManager(this)
        adapter = PrinterAdapter(
            items = emptyList(),
            onSetDefault = {
                store.setDefault(it.id)
                refreshList()
                Toast.makeText(this, "تم تعيين ${it.name} كطابعة افتراضية", Toast.LENGTH_SHORT).show()
            },
            onTest = { testPrinter(it) },
            onSnmp = { querySnmp(it) },
            onTestPage = { sendCmykTestPage(it) },
            onEws = {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://${it.ip}"))) }
                    .onFailure { Toast.makeText(this, "تعذر فتح المتصفح", Toast.LENGTH_SHORT).show() }
            },
            onEdit = { showAddEditDialog(it) },
            onDelete = { printer ->
                AlertDialog.Builder(this)
                    .setTitle("حذف الطابعة")
                    .setMessage("هل تريد حذف الطابعة «${printer.name}» (${printer.ip})؟")
                    .setPositiveButton("حذف") { _, _ ->
                        store.delete(printer.id)
                        refreshList()
                        Toast.makeText(this, "تم حذف ${printer.name}", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
        )
        rv.adapter = adapter

        findViewById<Button>(R.id.btnEnablePlugin).setOnClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_PRINT_SETTINGS)) }
                .onFailure { Toast.makeText(this, "افتح الإعدادات ← الطباعة ← فعّل FixPrint", Toast.LENGTH_LONG).show() }
        }
        findViewById<Button>(R.id.btnQuickPrint).setOnClickListener {
            pickFilesLauncher.launch(arrayOf("application/pdf", "image/*"))
        }
        findViewById<Button>(R.id.btnIdCard).setOnClickListener {
            if (store.getDefault() == null) {
                Toast.makeText(this, "أضف طابعة أولاً", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Toast.makeText(this, "اختر صورة وش البطاقة أولاً", Toast.LENGTH_SHORT).show()
            pickIdFrontLauncher.launch(arrayOf("image/*"))
        }
        findViewById<Button>(R.id.btnScan).setOnClickListener {
            startActivity(Intent(this, ScanActivity::class.java))
        }
        findViewById<Button>(R.id.btnAddPrinter).setOnClickListener { showAddEditDialog(null) }
        findViewById<Button>(R.id.btnDiscover).setOnClickListener { runDiscovery() }

        refreshList()
    }

    override fun onDestroy() {
        discovery.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshList() {
        val list = store.list()
        adapter.update(list)
        tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun printIdCard(front: Uri, back: Uri) {
        val printer = store.getDefault() ?: return
        Toast.makeText(this, "جاري تجهيز البطاقة وش وضهر على A4...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = PdfComposer.composeIdCardPdf(this@MainActivity, front, back)
                    val opts = JobOptions(jobName = "ID Card", tray = printer.defaultTray, userCode = printer.userCode)
                    PrintSender.sendPdf(printer, bytes, opts).getOrThrow()
                }
            }
            Toast.makeText(
                this@MainActivity,
                if (res.isSuccess) "تم إرسال البطاقة للطباعة" else "خطأ: ${res.exceptionOrNull()?.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun sendCmykTestPage(printer: PrinterConfig) {
        Toast.makeText(this, "جاري إرسال صفحة اختبار CMYK...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                val pdfBytes = TestPageGenerator.generateCmykTestPdf(printer.name, printer.ip)
                PrintSender.sendPdf(printer, pdfBytes, JobOptions(jobName = "FixPrint CMYK Test", userCode = printer.userCode))
            }
            Toast.makeText(
                this@MainActivity,
                if (res.isSuccess) "تم إرسال صفحة اختبار CMYK" else "فشل الإرسال: ${res.exceptionOrNull()?.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun querySnmp(printer: PrinterConfig) {
        Toast.makeText(this, "جاري قراءة الحبر والعداد عبر SNMP...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) { SnmpClient.queryStatus(printer.ip) }
            val msg = res.getOrNull()?.let { report ->
                val sb = StringBuilder()
                sb.append("الموديل:\n").append(report.description).append("\n\n")
                sb.append("إجمالي العداد: ").append(report.totalPages?.toString() ?: "غير متاح").append("\n\n")
                if (report.supplies.isNotEmpty()) {
                    sb.append("مستويات الحبر والمستهلكات:\n")
                    for ((k, v) in report.supplies) sb.append("• ").append(k).append(": ").append(v).append("\n")
                } else {
                    sb.append("لم يتم العثور على قراءات حبر (تأكد من تفعيل SNMP v1 public).")
                }
                sb.toString()
            } ?: "تعذرت القراءة: ${res.exceptionOrNull()?.message}"

            AlertDialog.Builder(this@MainActivity)
                .setTitle("حالة ${printer.name}")
                .setMessage(msg)
                .setPositiveButton("حسناً", null)
                .show()
        }
    }

    private fun runDiscovery() {
        tvDiscoveryStatus.visibility = View.VISIBLE
        tvDiscoveryStatus.text = "جاري البحث عن الطابعات على شبكة الواي فاي..."
        var foundCount = 0
        discovery.discover(
            durationMs = 6000L,
            onFound = { config ->
                foundCount++
                if (store.list().none { it.ip == config.ip }) {
                    store.save(config)
                    refreshList()
                }
                tvDiscoveryStatus.text = "تم اكتشاف $foundCount طابعة..."
            },
            onFinished = {
                tvDiscoveryStatus.text = if (foundCount > 0) "انتهى البحث — تم العثور على $foundCount طابعة"
                else "لم يتم العثور على طابعات تلقائيًا. يمكنك الإضافة يدويًا بالـ IP."
            }
        )
    }

    private fun testPrinter(printer: PrinterConfig) {
        Toast.makeText(this, "جاري اختبار الاتصال بـ ${printer.ip}:${printer.port}...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) { PrintSender.testConnection(printer) }
            Toast.makeText(
                this@MainActivity,
                if (res.isSuccess) "متصلة! زمن الاستجابة: ${res.getOrNull()} ms" else "فشل الاتصال: ${res.exceptionOrNull()?.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showAddEditDialog(existing: PrinterConfig?) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_add_printer, null)
        val etName = view.findViewById<EditText>(R.id.etName)
        val etIp = view.findViewById<EditText>(R.id.etIp)
        val etPort = view.findViewById<EditText>(R.id.etPort)
        val spProtocol = view.findViewById<Spinner>(R.id.spProtocol)
        val spBrand = view.findViewById<Spinner>(R.id.spBrand)
        val etIppPath = view.findViewById<EditText>(R.id.etIppPath)
        val spTray = view.findViewById<Spinner>(R.id.spTray)
        val etUserCode = view.findViewById<EditText>(R.id.etUserCode)
        val cbDefault = view.findViewById<CheckBox>(R.id.cbSetDefault)

        val protocols = PrintProtocol.values()
        spProtocol.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, protocols.map { it.label })
        val brands = PrinterBrand.values()
        spBrand.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, brands.map { it.label })
        val trays = PaperTray.values()
        spTray.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, trays.map { it.label })

        if (existing != null) {
            etName.setText(existing.name)
            etIp.setText(existing.ip)
            etPort.setText(existing.port.toString())
            spProtocol.setSelection(protocols.indexOf(existing.protocol))
            spBrand.setSelection(brands.indexOf(existing.brand))
            etIppPath.setText(existing.ippPath)
            spTray.setSelection(trays.indexOf(existing.defaultTray))
            etUserCode.setText(existing.userCode)
            cbDefault.isChecked = existing.isDefault
        } else {
            etPort.setText("9100")
            etIppPath.setText("/ipp/print")
            cbDefault.isChecked = store.list().isEmpty()
        }

        spProtocol.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) {}
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val selected = protocols[pos]
                etIppPath.visibility = if (selected == PrintProtocol.IPP_631) View.VISIBLE else View.GONE
                val currentPort = etPort.text.toString().toIntOrNull()
                if (existing == null || currentPort == 9100 || currentPort == 631) {
                    etPort.setText(selected.defaultPort.toString())
                }
            }
        }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "إضافة طابعة جديدة" else "تعديل الطابعة")
            .setView(view)
            .setPositiveButton("حفظ") { _, _ ->
                val ip = etIp.text.toString().trim()
                if (ip.isEmpty()) {
                    Toast.makeText(this, "عنوان الـ IP مطلوب", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val protocol = protocols[spProtocol.selectedItemPosition]
                store.save(
                    PrinterConfig(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = etName.text.toString().trim().ifEmpty { ip },
                        ip = ip,
                        port = etPort.text.toString().toIntOrNull() ?: protocol.defaultPort,
                        protocol = protocol,
                        brand = brands[spBrand.selectedItemPosition],
                        ippPath = etIppPath.text.toString().trim().ifEmpty { "/ipp/print" },
                        defaultTray = trays[spTray.selectedItemPosition],
                        userCode = etUserCode.text.toString().trim(),
                        isDefault = cbDefault.isChecked
                    )
                )
                refreshList()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
