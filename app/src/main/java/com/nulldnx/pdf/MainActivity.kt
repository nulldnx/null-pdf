package com.nulldnx.pdf

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.recyclerview.widget.LinearLayoutManager
import com.nulldnx.pdf.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var dbHelper: PdfDbHelper
    private lateinit var recentDocsAdapter: RecentDocsAdapter
    private lateinit var prefs: SharedPreferences

    companion object {
        private const val PREFS_NAME = "pdf_app_prefs"
        private const val KEY_THEME = "pref_theme"
    }

    // SAF Document Picker contract
    private val openDocumentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                // Request persistable permission so we can reopen the file from Recents
                val takeFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION
                contentResolver.takePersistableUriPermission(uri, takeFlags)
            } catch (_: Exception) {}

            ReaderActivity.start(this, uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        applySavedTheme()

        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = PdfDbHelper(this)

        setupUI()
        setupListeners()
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        loadRecentDocs()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        val data = intent.data

        if ((action == Intent.ACTION_VIEW || action == Intent.ACTION_EDIT) && data != null) {
            try {
                contentResolver.takePersistableUriPermission(data, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            ReaderActivity.start(this, data)
        }
    }

    private fun applySavedTheme() {
        val themePref = prefs.getString(KEY_THEME, "dark")
        when (themePref) {
            "light" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            else -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        }
    }

    private fun isDarkMode(): Boolean {
        val mode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mode == Configuration.UI_MODE_NIGHT_YES
    }

    private fun toggleTheme() {
        val newTheme = if (isDarkMode()) "light" else "dark"
        prefs.edit().putString(KEY_THEME, newTheme).apply()
        AppCompatDelegate.setDefaultNightMode(
            if (newTheme == "dark") AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }

    private fun setupUI() {
        binding.btnThemeToggle.text = if (isDarkMode()) "Claro" else "Oscuro"

        binding.rvRecentDocs.layoutManager = LinearLayoutManager(this)
        recentDocsAdapter = RecentDocsAdapter(
            items = emptyList(),
            onDocClick = { doc ->
                val uri = Uri.parse(doc.uriString)
                ReaderActivity.start(
                    context = this,
                    uri = uri,
                    page = doc.lastPageRead,
                    title = doc.fileName
                )
            },
            onRemoveClick = { doc ->
                AlertDialog.Builder(this)
                    .setTitle("Eliminar de recientes")
                    .setMessage("¿Deseas quitar '${doc.fileName}' de la lista de lecturas recientes?")
                    .setPositiveButton("Quitar") { _, _ ->
                        dbHelper.deleteRecentDoc(doc.id)
                        loadRecentDocs()
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        )
        binding.rvRecentDocs.adapter = recentDocsAdapter
    }

    private fun setupListeners() {
        binding.btnThemeToggle.setOnClickListener { toggleTheme() }

        binding.btnOpenPdf.setOnClickListener {
            try {
                openDocumentLauncher.launch(arrayOf("application/pdf"))
            } catch (e: Exception) {
                Toast.makeText(this, "No se encontró selector de archivos compatible", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnClearRecents.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Limpiar historial")
                .setMessage("¿Deseas vaciar la lista de lecturas recientes?")
                .setPositiveButton("Vaciar") { _, _ ->
                    dbHelper.clearAllRecentDocs()
                    loadRecentDocs()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
    }

    private fun loadRecentDocs() {
        val docs = dbHelper.getAllRecentDocs()
        recentDocsAdapter.updateData(docs)

        if (docs.isEmpty()) {
            binding.rvRecentDocs.visibility = View.GONE
            binding.layoutEmptyState.visibility = View.VISIBLE
            binding.btnClearRecents.visibility = View.GONE
        } else {
            binding.rvRecentDocs.visibility = View.VISIBLE
            binding.layoutEmptyState.visibility = View.GONE
            binding.btnClearRecents.visibility = View.VISIBLE
        }
    }
}
