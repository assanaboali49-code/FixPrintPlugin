package com.fixprint.plugin.network

import com.fixprint.plugin.data.PaperTray
import com.fixprint.plugin.data.PrintProtocol
import com.fixprint.plugin.data.PrinterBrand
import com.fixprint.plugin.data.PrinterConfig
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets

data class JobOptions(
    val jobName: String = "FixPrint Job",
    val copies: Int = 1,
    val color: Boolean = true,
    val duplexMode: Int = 0, // 0=none, 1=long-edge, 2=short-edge
    val mediaName: String = "A4", // A4, A3, LETTER, LEGAL
    val tray: PaperTray = PaperTray.AUTO,
    val userCode: String = ""
)

object PrintSender {

    fun testConnection(printer: PrinterConfig, timeoutMs: Int = 3500): Result<Long> {
        return runCatching {
            val start = System.currentTimeMillis()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(printer.ip.trim(), printer.port), timeoutMs)
            }
            System.currentTimeMillis() - start
        }
    }

    fun sendPdf(printer: PrinterConfig, pdfBytes: ByteArray, options: JobOptions): Result<Unit> {
        return when (printer.protocol) {
            PrintProtocol.RAW_9100 -> sendRaw9100Pjl(printer, pdfBytes, options)
            PrintProtocol.IPP_631 -> sendIppPrintJob(printer, pdfBytes, options)
        }
    }

    private fun sendRaw9100Pjl(
        printer: PrinterConfig,
        pdfBytes: ByteArray,
        options: JobOptions
    ): Result<Unit> = runCatching {
        val header = buildPjlHeader(printer, options).toByteArray(StandardCharsets.US_ASCII)
        val footer = "\u001b%-12345X@PJL EOJ\r\n\u001b%-12345X".toByteArray(StandardCharsets.US_ASCII)

        Socket().use { socket ->
            socket.connect(InetSocketAddress(printer.ip.trim(), printer.port), 6000)
            socket.soTimeout = 30000
            socket.getOutputStream().use { out ->
                out.write(header)
                out.write(pdfBytes)
                out.write(footer)
                out.flush()
            }
        }
    }

    private fun buildPjlHeader(printer: PrinterConfig, options: JobOptions): String {
        val sb = StringBuilder()
        sb.append("\u001b%-12345X@PJL JOB NAME=\"").append(options.jobName.replace("\"", "")).append("\"\r\n")
        sb.append("@PJL SET COPIES=").append(options.copies.coerceAtLeast(1)).append("\r\n")

        // Duplex
        when (options.duplexMode) {
            1 -> {
                sb.append("@PJL SET DUPLEX=ON\r\n")
                sb.append("@PJL SET BINDING=LONGEDGE\r\n")
            }
            2 -> {
                sb.append("@PJL SET DUPLEX=ON\r\n")
                sb.append("@PJL SET BINDING=SHORTEDGE\r\n")
            }
            else -> sb.append("@PJL SET DUPLEX=OFF\r\n")
        }

        // Paper Size
        sb.append("@PJL SET PAPER=").append(options.mediaName).append("\r\n")

        // Tray
        if (options.tray != PaperTray.AUTO) {
            sb.append("@PJL SET MEDIASOURCE=").append(options.tray.pjlValue).append("\r\n")
        }

        // Color / Mono hints
        if (!options.color) {
            sb.append("@PJL SET RENDERMODE=GRAYSCALE\r\n")
        } else {
            sb.append("@PJL SET RENDERMODE=COLOR\r\n")
        }

        // Accounting / User Code per vendor (best-effort standard PJL directives)
        val code = options.userCode.ifBlank { printer.userCode }.trim()
        if (code.isNotEmpty()) {
            when (printer.brand) {
                PrinterBrand.RICOH -> sb.append("@PJL SET USERCODE=\"").append(code).append("\"\r\n")
                PrinterBrand.XEROX -> sb.append("@PJL COMMENT XRXbegin;JBA_USERID=").append(code).append(";XRXend\r\n")
                PrinterBrand.KYOCERA -> sb.append("@PJL SET ACCOUNT=\"").append(code).append("\"\r\n")
                PrinterBrand.TOSHIBA -> sb.append("@PJL SET DEPARTMENTCODE=\"").append(code).append("\"\r\n")
                else -> sb.append("@PJL SET USERCODE=\"").append(code).append("\"\r\n")
            }
        }

        sb.append("@PJL ENTER LANGUAGE=PDF\r\n")
        return sb.toString()
    }

    private fun sendIppPrintJob(
        printer: PrinterConfig,
        pdfBytes: ByteArray,
        options: JobOptions
    ): Result<Unit> = runCatching {
        val cleanPath = if (printer.ippPath.startsWith("/")) printer.ippPath else "/${printer.ippPath}"
        val httpUrl = "http://${printer.ip.trim()}:${printer.port}$cleanPath"
        val ippUri = "ipp://${printer.ip.trim()}:${printer.port}$cleanPath"

        val ippHeader = buildIppPrintJobRequest(ippUri, options)
        val conn = (URL(httpUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 6000
            readTimeout = 30000
            doOutput = true
            setRequestProperty("Content-Type", "application/ipp")
        }

        try {
            conn.outputStream.use { out ->
                out.write(ippHeader)
                out.write(pdfBytes)
                out.flush()
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("IPP HTTP error: $code")
            }
            val resp = conn.inputStream.readBytes()
            if (resp.size >= 4) {
                val status = ((resp[2].toInt() and 0xFF) shl 8) or (resp[3].toInt() and 0xFF)
                if (status >= 0x0400) {
                    throw IllegalStateException("IPP status error: 0x${status.toString(16)}")
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun buildIppPrintJobRequest(printerUri: String, options: JobOptions): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)

        // IPP version 2.0, operation Print-Job (0x0002), request-id = 1
        dos.writeByte(0x02)
        dos.writeByte(0x00)
        dos.writeShort(0x0002)
        dos.writeInt(1)

        // Operation Attributes Group (0x01)
        dos.writeByte(0x01)
        writeAttr(dos, 0x47, "attributes-charset", "utf-8")
        writeAttr(dos, 0x48, "attributes-natural-language", "en")
        writeAttr(dos, 0x45, "printer-uri", printerUri)
        writeAttr(dos, 0x42, "requesting-user-name", "FixPrint")
        writeAttr(dos, 0x42, "job-name", options.jobName)
        writeAttr(dos, 0x49, "document-format", "application/pdf")

        // Job Attributes Group (0x02)
        dos.writeByte(0x02)
        writeIntAttr(dos, 0x21, "copies", options.copies.coerceAtLeast(1))
        val colorMode = if (options.color) "color" else "monochrome"
        writeAttr(dos, 0x44, "print-color-mode", colorMode)
        val sides = when (options.duplexMode) {
            1 -> "two-sided-long-edge"
            2 -> "two-sided-short-edge"
            else -> "one-sided"
        }
        writeAttr(dos, 0x44, "sides", sides)
        val media = when (options.mediaName.uppercase()) {
            "A3" -> "iso_a3_297x420mm"
            "LETTER" -> "na_letter_8.5x11in"
            "LEGAL" -> "na_legal_8.5x14in"
            else -> "iso_a4_210x297mm"
        }
        writeAttr(dos, 0x44, "media", media)

        // End of Attributes Tag (0x03)
        dos.writeByte(0x03)
        dos.flush()
        return baos.toByteArray()
    }

    private fun writeAttr(dos: DataOutputStream, tag: Int, name: String, value: String) {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        val valBytes = value.toByteArray(StandardCharsets.UTF_8)
        dos.writeByte(tag)
        dos.writeShort(nameBytes.size)
        dos.write(nameBytes)
        dos.writeShort(valBytes.size)
        dos.write(valBytes)
    }

    private fun writeIntAttr(dos: DataOutputStream, tag: Int, name: String, value: Int) {
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        dos.writeByte(tag)
        dos.writeShort(nameBytes.size)
        dos.write(nameBytes)
        dos.writeShort(4)
        dos.writeInt(value)
    }
}
