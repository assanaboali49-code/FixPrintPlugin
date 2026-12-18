package com.fixprint.plugin.ui

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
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
import com.fixprint.plugin.util.ImageToPdfConverter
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

    private val pickFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) sendUriToDefaultPrinter(uri)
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
            onEdit = { showAddEditDialog(it) },
            onDelete = {
                store.delete(it.id)
                refreshList()
            }
        )
        rv.adapter = adapter

        findViewById<Button>(R.id.btnEnablePlugin).setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_PRINT_SETTINGS))
            }.onFailure {
                Toast.makeText(this, "افتح الإعدادات ← الطباعة ← فعّل FixPrint", Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btnQuickPrint).setOnClickListener {
            pickFileLauncher.launch(arrayOf("application/pdf", "image/*"))
        }

        findViewById<Button>(R.id.btnAddPrinter).setOnClickListener {
            showAddEditDialog(null)
        }

        findViewById<Button>(R.id.btnDiscover).setOnClickListener {
            runDiscovery()
        }

        refreshList()
        handleIncomingShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShare(intent)
    }

    override fun onDestroy() {
        discovery.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun handleIncomingShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return
            sendUriToDefaultPrinter(uri)
        }
    }

    private fun refreshList() {
        val list = store.list()
        adapter.update(list)
        tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun runDiscovery() {
        tvDiscoveryStatus.visibility = View.VISIBLE
        tvDiscoveryStatus.text = "جاري البحث عن الطابعات على شبكة الواي فاي..."
        var foundCount = 0

        discovery.discover(
            durationMs = 6000L,
            onFound = { config ->
                foundCount++
                val exists = store.list().any { it.ip == config.ip }
                if (!exists) {
                    store.save(config)
                    refreshList()
                }
                tvDiscoveryStatus.text = "تم اكتشاف $foundCount طابعة..."
            },
            onFinished = {
                tvDiscoveryStatus.text = if (foundCount > 0) {
                    "انتهى البحث — تم العثور على $foundCount طابعة"
                } else {
                    "لم يتم العثور على طابعات تلقائيًا. يمكنك الإضافة يدويًا بالـ IP."
                }
            }
        )
    }

    private fun testPrinter(printer: PrinterConfig) {
        Toast.makeText(this, "جاري اختبار الاتصال بـ ${printer.ip}:${printer.port}...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val res = withContext(Dispatchers.IO) { PrintSender.testConnection(printer) }
            if (res.isSuccess) {
                Toast.makeText(
                    this@MainActivity,
                    "متصلة! زمن الاستجابة: ${res.getOrNull()} ms",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "فشل الاتصال: ${res.exceptionOrNull()?.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun sendUriToDefaultPrinter(uri: Uri) {
        val printer = store.getDefault()
        if (printer == null) {
            Toast.makeText(this, "أضف طابعة افتراضية أولاً", Toast.LENGTH_LONG).show()
            return
        }

        Toast.makeText(this, "جاري الإرسال إلى ${printer.name}...", Toast.LENGTH_SHORT).show()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val pdfBytes = ImageToPdfConverter.uriToPdfBytes(this@MainActivity, uri)
                    val options = JobOptions(
                        jobName = "FixPrint Direct",
                        tray = printer.defaultTray,
                        userCode = printer.userCode
                    )
                    PrintSender.sendPdf(printer, pdfBytes, options).getOrThrow()
                }
            }
            if (result.isSuccess) {
                Toast.makeText(this@MainActivity, "تم إرسال الملف للطباعة بنجاح", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(
                    this@MainActivity,
                    "خطأ في الطباعة: ${result.exceptionOrNull()?.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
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
                val config = PrinterConfig(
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
                store.save(config)
                refreshList()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
