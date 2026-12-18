package com.fixprint.plugin.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class PrinterStore(context: Context) {
    private val prefs = context.getSharedPreferences("fixprint_printers", Context.MODE_PRIVATE)

    fun list(): List<PrinterConfig> {
        val raw = prefs.getString("list_json", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val result = mutableListOf<PrinterConfig>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            result.add(
                PrinterConfig(
                    id = o.optString("id", UUID.randomUUID().toString()),
                    name = o.optString("name", "Printer"),
                    ip = o.optString("ip", ""),
                    port = o.optInt("port", 9100),
                    protocol = runCatching {
                        PrintProtocol.valueOf(o.optString("protocol", PrintProtocol.RAW_9100.name))
                    }.getOrDefault(PrintProtocol.RAW_9100),
                    brand = runCatching {
                        PrinterBrand.valueOf(o.optString("brand", PrinterBrand.GENERIC.name))
                    }.getOrDefault(PrinterBrand.GENERIC),
                    ippPath = o.optString("ippPath", "/ipp/print"),
                    defaultTray = runCatching {
                        PaperTray.valueOf(o.optString("defaultTray", PaperTray.AUTO.name))
                    }.getOrDefault(PaperTray.AUTO),
                    userCode = o.optString("userCode", ""),
                    isDefault = o.optBoolean("isDefault", false)
                )
            )
        }
        // Keep default printer first so it appears immediately
        return result.sortedByDescending { it.isDefault }
    }

    fun getById(id: String): PrinterConfig? = list().firstOrNull { it.id == id }

    fun getDefault(): PrinterConfig? = list().firstOrNull { it.isDefault } ?: list().firstOrNull()

    fun save(config: PrinterConfig) {
        val items = list().toMutableList()
        val idx = items.indexOfFirst { it.id == config.id }
        val shouldBeDefault = config.isDefault || items.isEmpty()

        val updated = if (shouldBeDefault) {
            items.map { it.copy(isDefault = false) }.toMutableList()
        } else items

        val finalConfig = config.copy(isDefault = shouldBeDefault)
        if (idx >= 0) {
            updated[idx] = finalConfig
        } else {
            updated.add(finalConfig)
        }
        persist(updated)
    }

    fun setDefault(id: String) {
        val updated = list().map { it.copy(isDefault = it.id == id) }
        persist(updated)
    }

    fun delete(id: String) {
        val updated = list().filterNot { it.id == id }.toMutableList()
        if (updated.isNotEmpty() && updated.none { it.isDefault }) {
            updated[0] = updated[0].copy(isDefault = true)
        }
        persist(updated)
    }

    private fun persist(items: List<PrinterConfig>) {
        val arr = JSONArray()
        for (p in items) {
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("ip", p.ip)
                    put("port", p.port)
                    put("protocol", p.protocol.name)
                    put("brand", p.brand.name)
                    put("ippPath", p.ippPath)
                    put("defaultTray", p.defaultTray.name)
                    put("userCode", p.userCode)
                    put("isDefault", p.isDefault)
                }
            )
        }
        prefs.edit().putString("list_json", arr.toString()).apply()
    }
}
