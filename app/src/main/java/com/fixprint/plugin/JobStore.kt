package com.fixprint.plugin

object JobStore {
    private val jobs = mutableListOf<String>()
    fun add(entry: String) { jobs.add(0, entry) }
    fun all(): List<String> = jobs.toList()
    fun clear() { jobs.clear() }
}
