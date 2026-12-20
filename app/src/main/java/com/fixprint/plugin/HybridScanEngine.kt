                var attempt = 0
                while (attempt < 12 && !downloaded) {
                    delay(if (attempt == 0) 1500L else 2000L)
                    val docReq = Request.Builder().url("$jobUrl/NextDocument").get().build()
                    var shouldStop = false
                    client.newCall(docReq).execute().use { docResp ->
                        when {
                            docResp.isSuccessful -> {
                                val bytes = docResp.body?.bytes()
                                if (bytes != null && bytes.isNotEmpty()) {
                                    outFile.writeBytes(bytes)
                                    downloaded = true
                                }
                            }
                            docResp.code == 503 || docResp.code == 404 -> {
                                lastError = "NextDocument HTTP ${docResp.code}"
                            }
                            else -> {
                                lastError = "NextDocument HTTP ${docResp.code}"
                                shouldStop = true
                            }
                        }
                    }
                    if (downloaded || shouldStop) break
                    attempt++
                }
