package com.nulldnx.pdf

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.nulldnx.pdf.databinding.ActivityReaderBinding
import com.nulldnx.pdf.databinding.DialogGotoPageBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReaderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReaderBinding
    private lateinit var dbHelper: PdfDbHelper

    private var fileUri: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null

    private var currentPageIndex: Int = 0
    private var totalPages: Int = 0
    private var docTitle: String = ""
    private var fileSize: Long = 0

    private var currentBitmap: Bitmap? = null
    private var renderJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main)

    private var areOverlaysVisible = true
    private var currentReadingTheme = ReadingTheme.ORIGINAL

    private val hideBadgeHandler = Handler(Looper.getMainLooper())
    private val hideBadgeRunnable = Runnable {
        binding.tvFloatingPageBadge.visibility = View.GONE
    }

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_PAGE = "extra_page"
        const val EXTRA_TITLE = "extra_title"
        private const val PREFS_READER = "pdf_reader_prefs"
        private const val KEY_READING_THEME = "pref_reading_theme"

        fun start(context: Context, uri: Uri, page: Int = 1, title: String? = null) {
            val intent = Intent(context, ReaderActivity::class.java).apply {
                putExtra(EXTRA_URI, uri.toString())
                putExtra(EXTRA_PAGE, page)
                title?.let { putExtra(EXTRA_TITLE, it) }
            }
            context.startActivity(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = PdfDbHelper(this)

        setupImmersiveMode()
        setupListeners()
        loadPreferences()

        parseIntent()
        initPdf()
    }

    override fun onDestroy() {
        super.onDestroy()
        renderJob?.cancel()
        hideBadgeHandler.removeCallbacks(hideBadgeRunnable)
        closePdfRenderer()
        currentBitmap?.recycle()
        currentBitmap = null
    }

    private fun setupImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun setupListeners() {
        // Back Button
        binding.btnReaderBack.setOnClickListener { finish() }

        // Touch Zones
        binding.touchZoneLeft.setOnClickListener {
            if (!binding.ivPdfPage.isZoomed()) {
                goToPreviousPage()
            }
        }

        binding.touchZoneRight.setOnClickListener {
            if (!binding.ivPdfPage.isZoomed()) {
                goToNextPage()
            }
        }

        binding.touchZoneCenter.setOnClickListener {
            toggleOverlays()
        }

        // Overlay Navigation Buttons
        binding.btnReaderPrev.setOnClickListener { goToPreviousPage() }
        binding.btnReaderNext.setOnClickListener { goToNextPage() }

        // Reading Mode Toggle (Original -> Noche Invertido -> Sepia)
        binding.btnToggleReadingMode.setOnClickListener {
            currentReadingTheme = currentReadingTheme.next()
            applyReadingTheme()
            savePreferences()
        }

        // Direct Go-to-page dialog
        binding.btnGoToPageDialog.setOnClickListener { showGoToPageDialog() }
        binding.tvReaderPageIndicator.setOnClickListener { showGoToPageDialog() }

        // Page Seekbar
        binding.sbPageSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && totalPages > 0) {
                    val targetPage = (progress + 1).coerceIn(1, totalPages)
                    updatePageIndicatorText(targetPage)
                    showFloatingBadge("Página $targetPage de $totalPages")
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seekBar?.let {
                    val targetPage = (it.progress).coerceIn(0, totalPages - 1)
                    if (targetPage != currentPageIndex) {
                        currentPageIndex = targetPage
                        renderCurrentPage()
                    }
                }
            }
        })
    }

    private fun parseIntent() {
        val uriString = intent.getStringExtra(EXTRA_URI)
        fileUri = if (uriString != null) {
            Uri.parse(uriString)
        } else {
            intent.data
        }

        currentPageIndex = (intent.getIntExtra(EXTRA_PAGE, 1) - 1).coerceAtLeast(0)
        docTitle = intent.getStringExtra(EXTRA_TITLE) ?: ""
    }

    private fun initPdf() {
        val uri = fileUri
        if (uri == null) {
            Toast.makeText(this, R.string.error_open_pdf, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        binding.readerLoading.visibility = View.VISIBLE

        scope.launch(Dispatchers.IO) {
            try {
                // Resolve display name and file size
                if (docTitle.isEmpty()) {
                    docTitle = resolveFileName(uri)
                }
                fileSize = resolveFileSize(uri)

                // Open ParcelFileDescriptor
                pfd = contentResolver.openFileDescriptor(uri, "r")
                val descriptor = pfd
                if (descriptor == null) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@ReaderActivity, R.string.error_open_pdf, Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    return@launch
                }

                pdfRenderer = PdfRenderer(descriptor)
                val renderer = pdfRenderer!!
                totalPages = renderer.pageCount

                if (totalPages <= 0) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@ReaderActivity, "El PDF no contiene páginas legibles", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    return@launch
                }

                currentPageIndex = currentPageIndex.coerceIn(0, totalPages - 1)

                // Record / Update in Recent Docs DB
                dbHelper.upsertRecentDoc(
                    uriString = uri.toString(),
                    fileName = docTitle,
                    fileSize = fileSize,
                    totalPages = totalPages,
                    lastPageRead = currentPageIndex + 1
                )

                withContext(Dispatchers.Main) {
                    binding.tvReaderDocTitle.text = docTitle
                    binding.sbPageSeek.max = totalPages - 1
                    binding.readerLoading.visibility = View.GONE
                    renderCurrentPage()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.readerLoading.visibility = View.GONE
                    Toast.makeText(this@ReaderActivity, "Error al abrir PDF: ${e.localizedMessage ?: "Archivo no compatible"}", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }

    private fun renderCurrentPage() {
        val renderer = pdfRenderer ?: return
        if (currentPageIndex !in 0 until totalPages) return

        renderJob?.cancel()
        binding.readerLoading.visibility = View.VISIBLE

        val pageIdx = currentPageIndex
        val displayPageNumber = pageIdx + 1

        updatePageIndicatorText(displayPageNumber)
        binding.sbPageSeek.progress = pageIdx

        // Save progress to DB
        fileUri?.let { uri ->
            dbHelper.updateLastPageRead(uri.toString(), displayPageNumber)
        }

        renderJob = scope.launch(Dispatchers.IO) {
            try {
                val page = renderer.openPage(pageIdx)

                // Determine high quality rendering dimensions matching screen DPI
                val displayMetrics = resources.displayMetrics
                val screenWidth = displayMetrics.widthPixels

                val scale = ((screenWidth.toFloat() / page.width.toFloat()) * 1.5f)
                    .coerceAtMost(3.0f)
                    .coerceAtLeast(1.0f)

                val bitmapWidth = (page.width * scale).toInt().coerceAtMost(2560)
                val bitmapHeight = (page.height * scale).toInt().coerceAtMost(3840)

                val bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)

                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()

                withContext(Dispatchers.Main) {
                    val oldBitmap = currentBitmap
                    currentBitmap = bitmap
                    binding.ivPdfPage.setImageBitmap(bitmap)
                    binding.ivPdfPage.resetZoom()
                    oldBitmap?.recycle()

                    binding.readerLoading.visibility = View.GONE
                    showFloatingBadge("Pág. $displayPageNumber de $totalPages")
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.readerLoading.visibility = View.GONE
                }
            }
        }
    }

    private fun goToPreviousPage() {
        if (currentPageIndex > 0) {
            currentPageIndex--
            renderCurrentPage()
        } else {
            showFloatingBadge("Primera página")
        }
    }

    private fun goToNextPage() {
        if (currentPageIndex < totalPages - 1) {
            currentPageIndex++
            renderCurrentPage()
        } else {
            showFloatingBadge("Última página alcanzada")
        }
    }

    // Physical Volume Button Support for hands-free one-handed reading
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                goToNextPage()
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                goToPreviousPage()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun updatePageIndicatorText(page: Int) {
        binding.tvReaderPageIndicator.text = "Pág. $page / $totalPages"
        val percent = if (totalPages > 0) ((page.toFloat() / totalPages.toFloat()) * 100).toInt() else 0
        binding.tvReaderPercentage.text = "$percent%"
    }

    private fun toggleOverlays() {
        areOverlaysVisible = !areOverlaysVisible
        val vis = if (areOverlaysVisible) View.VISIBLE else View.GONE
        binding.layoutTopOverlay.visibility = vis
        binding.layoutBottomOverlay.visibility = vis

        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        if (areOverlaysVisible) {
            insetsController.show(WindowInsetsCompat.Type.systemBars())
        } else {
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun showFloatingBadge(text: String) {
        binding.tvFloatingPageBadge.text = text
        binding.tvFloatingPageBadge.visibility = View.VISIBLE
        hideBadgeHandler.removeCallbacks(hideBadgeRunnable)
        hideBadgeHandler.postDelayed(hideBadgeRunnable, 1500)
    }

    private fun applyReadingTheme() {
        binding.ivPdfPage.colorFilter = currentReadingTheme.getColorFilter()
        binding.btnToggleReadingMode.text = currentReadingTheme.displayName

        // Update root background
        when (currentReadingTheme) {
            ReadingTheme.ORIGINAL -> binding.readerRoot.setBackgroundColor(Color.BLACK)
            ReadingTheme.INVERT_NIGHT -> binding.readerRoot.setBackgroundColor(Color.BLACK)
            ReadingTheme.SEPIA -> binding.readerRoot.setBackgroundColor(Color.parseColor("#382E25"))
        }
    }

    private fun showGoToPageDialog() {
        if (totalPages <= 0) return

        val dialog = Dialog(this)
        val dBinding = DialogGotoPageBinding.inflate(layoutInflater)
        dialog.setContentView(dBinding.root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT
        )

        dBinding.tvGoToSubtitle.text = "Ingresa el número de página (1 a $totalPages):"
        dBinding.etPageNumber.hint = "${currentPageIndex + 1}"

        dBinding.btnCancelGoto.setOnClickListener { dialog.dismiss() }
        dBinding.btnConfirmGoto.setOnClickListener {
            val input = dBinding.etPageNumber.text.toString().trim()
            val targetPage = input.toIntOrNull()
            if (targetPage == null || targetPage !in 1..totalPages) {
                Toast.makeText(this, "Página no válida (1 - $totalPages)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            currentPageIndex = targetPage - 1
            renderCurrentPage()
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun resolveFileName(uri: Uri): String {
        var name = ""
        val cursor = contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val idx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    name = it.getString(idx) ?: ""
                }
            }
        }
        if (name.isEmpty()) {
            name = uri.lastPathSegment ?: "documento.pdf"
        }
        return name
    }

    private fun resolveFileSize(uri: Uri): Long {
        var size: Long = 0
        val cursor = contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val idx = it.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0) {
                    size = it.getLong(idx)
                }
            }
        }
        return size
    }

    private fun loadPreferences() {
        val prefs = getSharedPreferences(PREFS_READER, Context.MODE_PRIVATE)
        val themeName = prefs.getString(KEY_READING_THEME, ReadingTheme.ORIGINAL.name)
        currentReadingTheme = try {
            ReadingTheme.valueOf(themeName ?: ReadingTheme.ORIGINAL.name)
        } catch (_: Exception) {
            ReadingTheme.ORIGINAL
        }
        applyReadingTheme()
    }

    private fun savePreferences() {
        val prefs = getSharedPreferences(PREFS_READER, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_READING_THEME, currentReadingTheme.name).apply()
    }

    private fun closePdfRenderer() {
        try {
            pdfRenderer?.close()
        } catch (_: Exception) {}
        pdfRenderer = null

        try {
            pfd?.close()
        } catch (_: Exception) {}
        pfd = null
    }
}
