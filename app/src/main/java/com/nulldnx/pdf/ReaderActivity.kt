package com.nulldnx.pdf

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nulldnx.pdf.databinding.ActivityReaderBinding
import com.nulldnx.pdf.databinding.DialogGotoPageBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReaderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReaderBinding
    private lateinit var dbHelper: PdfDbHelper
    private lateinit var layoutManager: LinearLayoutManager
    private var adapter: PdfPagesAdapter? = null

    private var fileUri: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null

    private var currentPageIndex: Int = 0
    private var totalPages: Int = 0
    private var docTitle: String = ""
    private var fileSize: Long = 0

    private val scope = CoroutineScope(Dispatchers.Main)

    private var areOverlaysVisible = false
    private var currentReadingTheme = ReadingTheme.ORIGINAL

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
        setupRecyclerView()
        setupListeners()
        loadPreferences()

        parseIntent()
        initPdf()
    }

    override fun onDestroy() {
        super.onDestroy()
        adapter?.clearCache()
        closePdfRenderer()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        setupImmersiveMode()

        // Wait for layout pass in the new orientation to read accurate dimensions
        binding.rvPdfPages.post {
            val newWidth = if (binding.rvPdfPages.width > 0) {
                binding.rvPdfPages.width
            } else {
                getScreenWidth(this)
            }
            adapter?.updateWidth(newWidth)
            layoutManager.scrollToPositionWithOffset(currentPageIndex, 0)
        }
    }

    private fun setupImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun setupRecyclerView() {
        layoutManager = LinearLayoutManager(this, RecyclerView.VERTICAL, false)
        binding.rvPdfPages.layoutManager = layoutManager

        // Continuous Vertical Scroll Listener (ReadEra Style)
        binding.rvPdfPages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0) {
                    if (areOverlaysVisible) {
                        hideOverlays()
                    }
                    val firstVisible = layoutManager.findFirstVisibleItemPosition()
                    if (firstVisible != RecyclerView.NO_POSITION && firstVisible != currentPageIndex) {
                        currentPageIndex = firstVisible
                        val displayPage = currentPageIndex + 1
                        updatePageIndicatorText(displayPage)

                        fileUri?.let { uri ->
                            dbHelper.updateLastPageRead(uri.toString(), displayPage)
                        }
                    }
                }
            }
        })

        // Background click/long-press handling
        binding.rvPdfPages.setOnLongClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            toggleOverlays()
            true
        }
        binding.rvPdfPages.setOnClickListener {
            if (areOverlaysVisible) {
                hideOverlays()
            }
        }
        binding.readerRoot.setOnLongClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            toggleOverlays()
            true
        }
        binding.readerRoot.setOnClickListener {
            if (areOverlaysVisible) {
                hideOverlays()
            }
        }
    }

    private fun setupListeners() {
        // Back Button
        binding.btnReaderBack.setOnClickListener { finish() }

        // Reading Mode Toggle (Original -> Noche Invertido -> Sepia)
        binding.btnToggleReadingMode.setOnClickListener {
            currentReadingTheme = currentReadingTheme.next()
            adapter?.setReadingTheme(currentReadingTheme)
            applyReadingTheme()
            savePreferences()
        }

        // Direct Go-to-page dialog
        binding.btnGoToPageDialog.setOnClickListener { showGoToPageDialog() }
        binding.tvReaderPageIndicator.setOnClickListener { showGoToPageDialog() }

        // Scrubbing Page Seekbar
        binding.sbPageSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && totalPages > 0) {
                    val targetPage = (progress + 1).coerceIn(1, totalPages)
                    updatePageIndicatorText(targetPage)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                seekBar?.let {
                    val targetIdx = it.progress.coerceIn(0, totalPages - 1)
                    currentPageIndex = targetIdx
                    layoutManager.scrollToPositionWithOffset(targetIdx, 0)
                    val displayPage = targetIdx + 1
                    updatePageIndicatorText(displayPage)
                    fileUri?.let { uri ->
                        dbHelper.updateLastPageRead(uri.toString(), displayPage)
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
                if (docTitle.isEmpty()) {
                    docTitle = resolveFileName(uri)
                }
                fileSize = resolveFileSize(uri)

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
                        Toast.makeText(this@ReaderActivity, "El archivo PDF no contiene páginas válidas", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    return@launch
                }

                currentPageIndex = currentPageIndex.coerceIn(0, totalPages - 1)

                // Persist into recent docs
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

                    val initialWidth = if (binding.rvPdfPages.width > 0) {
                        binding.rvPdfPages.width
                    } else {
                        getScreenWidth(this@ReaderActivity)
                    }

                    // Initialize Adapter with initial screen width and callbacks
                    adapter = PdfPagesAdapter(
                        pdfRenderer = renderer,
                        readingTheme = currentReadingTheme,
                        initialWidth = initialWidth,
                        onPageClick = {
                            if (areOverlaysVisible) {
                                hideOverlays()
                            }
                        },
                        onPageLongClick = {
                            toggleOverlays()
                        }
                    )
                    binding.rvPdfPages.adapter = adapter

                    // Scroll to resume page
                    layoutManager.scrollToPositionWithOffset(currentPageIndex, 0)
                    updatePageIndicatorText(currentPageIndex + 1)

                    binding.rvPdfPages.post {
                        val measuredWidth = binding.rvPdfPages.width
                        if (measuredWidth > 0 && measuredWidth != adapter?.currentWidth) {
                            adapter?.updateWidth(measuredWidth)
                        }
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.readerLoading.visibility = View.GONE
                    Toast.makeText(this@ReaderActivity, "Error al abrir PDF: ${e.localizedMessage ?: "Archivo incompatible"}", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }

    // Physical Volume Buttons for comfortable one-handed continuous reading
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val scrollDelta = (binding.rvPdfPages.height * 0.75f).toInt().coerceAtLeast(200)
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                binding.rvPdfPages.smoothScrollBy(0, scrollDelta)
                true
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                binding.rvPdfPages.smoothScrollBy(0, -scrollDelta)
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    private fun updatePageIndicatorText(page: Int) {
        binding.tvReaderPageIndicator.text = "Pág. $page / $totalPages"
        val percent = if (totalPages > 0) ((page.toFloat() / totalPages.toFloat()) * 100).toInt() else 0
        binding.tvReaderPercentage.text = "$percent%"
        binding.sbPageSeek.progress = (page - 1).coerceIn(0, totalPages - 1)
    }

    private fun toggleOverlays() {
        if (areOverlaysVisible) {
            hideOverlays()
        } else {
            showOverlays()
        }
    }

    private fun showOverlays() {
        areOverlaysVisible = true
        updatePageIndicatorText(currentPageIndex + 1)
        binding.layoutTopOverlay.visibility = View.VISIBLE
        binding.layoutBottomOverlay.visibility = View.VISIBLE
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun hideOverlays() {
        areOverlaysVisible = false
        binding.layoutTopOverlay.visibility = View.GONE
        binding.layoutBottomOverlay.visibility = View.GONE
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun applyReadingTheme() {
        binding.btnToggleReadingMode.text = currentReadingTheme.displayName

        when (currentReadingTheme) {
            ReadingTheme.ORIGINAL -> {
                binding.readerRoot.setBackgroundColor(Color.parseColor("#121212"))
                binding.rvPdfPages.setBackgroundColor(Color.parseColor("#121212"))
            }
            ReadingTheme.INVERT_NIGHT -> {
                binding.readerRoot.setBackgroundColor(Color.BLACK)
                binding.rvPdfPages.setBackgroundColor(Color.BLACK)
            }
            ReadingTheme.SEPIA -> {
                binding.readerRoot.setBackgroundColor(Color.parseColor("#2E251E"))
                binding.rvPdfPages.setBackgroundColor(Color.parseColor("#2E251E"))
            }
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
            layoutManager.scrollToPositionWithOffset(currentPageIndex, 0)
            updatePageIndicatorText(targetPage)
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun getScreenWidth(context: Context): Int {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm?.currentWindowMetrics?.bounds?.width() ?: context.resources.displayMetrics.widthPixels
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm?.defaultDisplay?.getRealMetrics(dm)
            if (dm.widthPixels > 0) dm.widthPixels else context.resources.displayMetrics.widthPixels
        }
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
