package com.fixprint.plugin

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.fixprint.plugin.databinding.ActivityHomeBinding
import com.google.android.material.snackbar.Snackbar

class HomeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHomeBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.cardScan.setOnClickListener {
            startActivity(Intent(this, ScanActivity::class.java))
        }
        binding.cardCopy.setOnClickListener {
            startActivity(Intent(this, CopyActivity::class.java))
        }
        binding.cardPrint.setOnClickListener {
            Snackbar.make(binding.root, "افتح شاشة الطباعة المباشرة (IPP/9100)", Snackbar.LENGTH_SHORT).show()
        }
        binding.cardMyPrinters.setOnClickListener {
            Snackbar.make(binding.root, "Xerox AltaLink C8070 — 192.168.1.143", Snackbar.LENGTH_SHORT).show()
        }
        binding.btnClearJobs.setOnClickListener {
            JobStore.clear()
            renderJobs()
            Snackbar.make(binding.root, "Job status has been cleared.", Snackbar.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        renderJobs()
    }

    private fun renderJobs() {
        val list = JobStore.all()
        if (list.isEmpty()) {
            binding.layoutEmptyJobs.visibility = View.VISIBLE
            binding.tvJobsList.visibility = View.GONE
        } else {
            binding.layoutEmptyJobs.visibility = View.GONE
            binding.tvJobsList.visibility = View.VISIBLE
            binding.tvJobsList.text = list.joinToString("\n• ", prefix = "• ")
        }
    }
}
