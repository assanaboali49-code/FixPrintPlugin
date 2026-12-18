package com.fixprint.plugin.data

enum class PrintProtocol(val label: String, val defaultPort: Int) {
    RAW_9100("Raw 9100 + PJL (PDF Direct)", 9100),
    IPP_631("IPP 631 (HTTP)", 631)
}

enum class PrinterBrand(val label: String) {
    XEROX("Xerox"),
    RICOH("Ricoh"),
    KYOCERA("Kyocera"),
    TOSHIBA("Toshiba"),
    BROTHER("Brother"),
    LEXMARK("Lexmark"),
    GENERIC("Generic / Other")
}

enum class PaperTray(val label: String, val pjlValue: String) {
    AUTO("تلقائي (Auto)", "AUTO"),
    TRAY_1("الدرج 1 (Tray 1)", "TRAY1"),
    TRAY_2("الدرج 2 (Tray 2)", "TRAY2"),
    TRAY_3("الدرج 3 (Tray 3)", "TRAY3"),
    TRAY_4("الدرج 4 (Tray 4)", "TRAY4"),
    BYPASS("التغذية اليدوية (Bypass / MP)", "MANUAL")
}

data class PrinterConfig(
    val id: String,
    val name: String,
    val ip: String,
    val port: Int = 9100,
    val protocol: PrintProtocol = PrintProtocol.RAW_9100,
    val brand: PrinterBrand = PrinterBrand.GENERIC,
    val ippPath: String = "/ipp/print",
    val defaultTray: PaperTray = PaperTray.AUTO,
    val userCode: String = "",
    val isDefault: Boolean = false
)
