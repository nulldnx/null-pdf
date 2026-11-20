package com.nulldnx.pdf

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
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

    private lateinit var prefs: SharedPreferences
    private var currentReadingTheme = ReadingTheme.INVERT_NIGHT

    // Reading lock state: Double tap locks/unlocks the reader
    private var isReadingLocked = false
    private val badgeHandler = Handler(Looper.getMainLooper())
    private val badgeRunnable = Runnable { binding.tvLockBadge.visibility = View.GONE }

    // Minimalist page popup state
    private var isPopupVisible = false
    private val popupDismissHandler = Handler(Looper.getMainLooper())
    private val popupDismissRunnable = Runnable { hidePagePopup() }

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_PAGE = "extra_page"
        const val EXTRA_TITLE = "extra_title"
        private const val PREFS_NAME = "pdf_app_prefs"
        private const val KEY_READER_DARK = "reader_dark_mode"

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
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val isDark = prefs.getBoolean(KEY_READER_DARK, true)
        currentReadingTheme = if (isDark) ReadingTheme.INVERT_NIGHT else ReadingTheme.ORIGINAL

        binding = ActivityReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dbHelper = PdfDbHelper(this)

        setupImmersiveMode()
        applyReadingTheme()
        setupRecyclerView()
        setupListeners()

        parseIntent()
        initPdf()
    }

    override fun onDestroy() {
        super.onDestroy()
        badgeHandler.removeCallbacks(badgeRunnable)
        popupDismissHandler.removeCallbacks(popupDismissRunnable)
        adapter?.clearCache()
        closePdfRenderer()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        setupImmersiveMode()

        // Immediate update matching target orientation bounds without waiting for delayed layout
        val targetWidth = getScreenWidth(this, newConfig.orientation)
        if (targetWidth > 0 && targetWidth != adapter?.currentWidth) {
            adapter?.updateWidth(targetWidth)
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

    private fun applyReadingTheme() {
        val isDark = currentReadingTheme == ReadingTheme.INVERT_NIGHT
        val bgColor = if (isDark) Color.BLACK else Color.WHITE
        binding.readerRoot.setBackgroundColor(bgColor)
        binding.rvPdfPages.setBackgroundColor(bgColor)
    }

    private fun setupRecyclerView() {
        layoutManager = LinearLayoutManager(this, RecyclerView.VERTICAL, false)
        binding.rvPdfPages.layoutManager = layoutManager

        // Exact View Layout Change Listener: Guarantees post-layout pixel precision
        binding.rvPdfPages.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val newWidth = right - left
            val oldWidth = oldRight - oldLeft
            if (newWidth > 0 && (newWidth != oldWidth || newWidth != adapter?.currentWidth)) {
                binding.rvPdfPages.post {
                    if (newWidth != adapter?.currentWidth) {
                        adapter?.updateWidth(newWidth)
                        layoutManager.scrollToPositionWithOffset(currentPageIndex, 0)
                    }
                }
            }
        }

        // Continuous Vertical Scroll Listener (ReadEra Style)
        binding.rvPdfPages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0) {
                    if (isPopupVisible) {
                        hidePagePopup()
                    }
                    val firstVisible = layoutManager.findFirstVisibleItemPosition()
                    if (firstVisible != RecyclerView.NO_POSITION && firstVisible != currentPageIndex) {
                        currentPageIndex = firstVisible
                        val displayPage = currentPageIndex + 1

                        fileUri?.let { uri ->
                            dbHelper.updateLastPageRead(uri.toString(), displayPage)
                        }
                    }
                }
            }
        })

        // GestureDetector:
        // - Double Tap: Toggles reading lock
        // - Long Press: Toggles page info popup (ONLY if not locked)
        // - Single Tap: Dismisses popup if currently visible
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                toggleReadingLock()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!isReadingLocked) {
                    binding.rvPdfPages.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    togglePagePopup()
                }
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isPopupVisible) {
                    hidePagePopup()
                    return true
                }
                return false
            }
        })

        binding.rvPdfPages.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                gestureDetector.onTouchEvent(e)
                return false
            }
        })

        binding.readerRoot.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun setupListeners() {
        binding.btnPopupGoTo.setOnClickListener {
            hidePagePopup()
            showGoToPageDialog()
        }

        binding.btnPopupThemeToggle.setOnClickListener {
            toggleReadingTheme()
        }
    }

    private fun toggleReadingTheme() {
        currentReadingTheme = if (currentReadingTheme == ReadingTheme.INVERT_NIGHT) {
            ReadingTheme.ORIGINAL
        } else {
            ReadingTheme.INVERT_NIGHT
        }
        val isDark = currentReadingTheme == ReadingTheme.INVERT_NIGHT
        prefs.edit().putBoolean(KEY_READER_DARK, isDark).apply()

        applyReadingTheme()
        adapter?.setReadingTheme(currentReadingTheme)
        updateThemeToggleButton()

        popupDismissHandler.removeCallbacks(popupDismissRunnable)
        popupDismissHandler.postDelayed(popupDismissRunnable, 5000)
    }

    private fun updateThemeToggleButton() {
        val isDark = currentReadingTheme == ReadingTheme.INVERT_NIGHT
        binding.btnPopupThemeToggle.text = if (isDark) "☀️ Light" else "🌙 Dark"
    }

    private fun showLockBadge(text: String) {
        binding.tvLockBadge.text = text
        binding.tvLockBadge.visibility = View.VISIBLE
        badgeHandler.removeCallbacks(badgeRunnable)
        badgeHandler.postDelayed(badgeRunnable, 1200)
    }

    private fun toggleReadingLock() {
        isReadingLocked = !isReadingLocked
        binding.rvPdfPages.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (isReadingLocked) {
            if (isPopupVisible) {
                hidePagePopup()
            }
            showLockBadge("🔒 Reading locked")
        } else {
            showLockBadge("🔓 Unlocked")
        }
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
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}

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
                        Toast.makeText(this@ReaderActivity, "The PDF file contains no valid pages", Toast.LENGTH_SHORT).show()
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
                    binding.readerLoading.visibility = View.GONE

                    val initialWidth = if (binding.rvPdfPages.width > 0) {
                        binding.rvPdfPages.width
                    } else {
                        getScreenWidth(this@ReaderActivity, resources.configuration.orientation)
                    }

                    // Initialize Adapter: Always in pure black mode
                    adapter = PdfPagesAdapter(
                        pdfRenderer = renderer,
                        readingTheme = currentReadingTheme,
                        initialWidth = initialWidth
                    )
                    binding.rvPdfPages.adapter = adapter

                    // Scroll to resume page
                    layoutManager.scrollToPositionWithOffset(currentPageIndex, 0)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.readerLoading.visibility = View.GONE
                    Toast.makeText(this@ReaderActivity, "Error opening PDF: ${e.localizedMessage ?: "Incompatible file"}", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }

    private fun togglePagePopup() {
        if (isPopupVisible) {
            hidePagePopup()
        } else {
            showPagePopup()
        }
    }

    private fun showPagePopup() {
        isPopupVisible = true
        updatePopupInfo(currentPageIndex + 1)
        updateThemeToggleButton()
        binding.layoutPagePopup.visibility = View.VISIBLE
        popupDismissHandler.removeCallbacks(popupDismissRunnable)
        // Automatically hide popup after 5 seconds of inactivity
        popupDismissHandler.postDelayed(popupDismissRunnable, 5000)
    }

    private fun hidePagePopup() {
        isPopupVisible = false
        popupDismissHandler.removeCallbacks(popupDismissRunnable)
        binding.layoutPagePopup.visibility = View.GONE
    }

    private fun updatePopupInfo(page: Int) {
        binding.tvPopupDocTitle.text = docTitle
        binding.tvPopupPageIndicator.text = "Page $page / $totalPages"
        val percent = if (totalPages > 0) ((page.toFloat() / totalPages.toFloat()) * 100).toInt() else 0
        binding.tvPopupPercentage.text = "$percent% completed"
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

        dBinding.tvGoToSubtitle.text = "Enter page number (1 to $totalPages):"
        dBinding.etPageNumber.hint = "${currentPageIndex + 1}"

        dBinding.btnCancelGoto.setOnClickListener { dialog.dismiss() }
        dBinding.btnConfirmGoto.setOnClickListener {
            val input = dBinding.etPageNumber.text.toString().trim()
            val targetPage = input.toIntOrNull()
            if (targetPage == null || targetPage !in 1..totalPages) {
                Toast.makeText(this, "Invalid page (1 - $totalPages)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            currentPageIndex = targetPage - 1
            layoutManager.scrollToPositionWithOffset(currentPageIndex, 0)
            fileUri?.let { uri ->
                dbHelper.updateLastPageRead(uri.toString(), targetPage)
            }
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun getScreenWidth(context: Context, orientation: Int = resources.configuration.orientation): Int {
        val wm = (context as? AppCompatActivity)?.windowManager
            ?: (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
        val (w, h) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm?.currentWindowMetrics?.bounds
            if (bounds != null) {
                Pair(bounds.width(), bounds.height())
            } else {
                Pair(context.resources.displayMetrics.widthPixels, context.resources.displayMetrics.heightPixels)
            }
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm?.defaultDisplay?.getRealMetrics(dm)
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                Pair(dm.widthPixels, dm.heightPixels)
            } else {
                Pair(context.resources.displayMetrics.widthPixels, context.resources.displayMetrics.heightPixels)
            }
        }

        return when (orientation) {
            Configuration.ORIENTATION_LANDSCAPE -> maxOf(w, h)
            Configuration.ORIENTATION_PORTRAIT -> minOf(w, h)
            else -> if (w > 0) w else context.resources.displayMetrics.widthPixels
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
            name = uri.lastPathSegment ?: "document.pdf"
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

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            adapter?.clearCache()
        }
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
