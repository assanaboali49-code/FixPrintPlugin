private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val intent = Intent(this, PrintPreviewActivity::class.java).apply {
                putParcelableArrayListExtra("uris", ArrayList(uris))
            }
            startActivity(intent)
        }
    }
