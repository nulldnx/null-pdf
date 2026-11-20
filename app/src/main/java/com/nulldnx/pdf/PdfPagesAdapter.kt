package com.nulldnx.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.nulldnx.pdf.databinding.ItemPdfPageBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class PdfPagesAdapter(
    private val pdfRenderer: PdfRenderer,
    private var readingTheme: ReadingTheme = ReadingTheme.INVERT_NIGHT,
    initialWidth: Int
) : RecyclerView.Adapter<PdfPagesAdapter.PageViewHolder>() {

    private val scope = CoroutineScope(Dispatchers.Main)
    var currentWidth: Int = initialWidth
        private set

    // Document-level crop bounds baseline for text pages to ensure uniform font size across all pages
    @Volatile
    private var docCropLeftPct: Float = 0f
    @Volatile
    private var docCropRightPct: Float = 0f
    @Volatile
    private var docMaxContentWPct: Float = 0f

    // Memory-safe LRU cache bounded to max 1/8th of available heap (16MB to 64MB)
    private val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024).toInt()
    private val cacheSizeKb = (maxMemoryKb / 8).coerceIn(16 * 1024, 64 * 1024)

    private val pageBitmapCache = object : LruCache<Int, Bitmap>(cacheSizeKb) {
        override fun sizeOf(key: Int, bitmap: Bitmap): Int {
            return (bitmap.byteCount / 1024).coerceAtLeast(1)
        }
    }

    // Cache page aspect ratios (height / width) to prevent layout jumping during continuous scrolling
    private val pageRatios = FloatArray(pdfRenderer.pageCount)

    init {
        // Measure first page immediately so default aspect ratio matches document exactly
        val initialRatio = try {
            synchronized(pdfRenderer) {
                if (pdfRenderer.pageCount > 0) {
                    val p0 = pdfRenderer.openPage(0)
                    val r = p0.height.toFloat() / p0.width.toFloat()
                    p0.close()
                    r
                } else 1.414f
            }
        } catch (_: Exception) {
            1.414f
        }
        pageRatios.fill(initialRatio)

        scope.launch(Dispatchers.IO) {
            for (i in 0 until pdfRenderer.pageCount) {
                try {
                    synchronized(pdfRenderer) {
                        val page = pdfRenderer.openPage(i)
                        pageRatios[i] = page.height.toFloat() / page.width.toFloat()
                        page.close()
                    }
                } catch (_: Exception) {}
            }
        }
    }

    class PageViewHolder(
        val binding: ItemPdfPageBinding,
        var renderJob: Job? = null,
        var boundPosition: Int = -1
    ) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
        val binding = ItemPdfPageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return PageViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
        holder.boundPosition = position
        holder.renderJob?.cancel()

        val binding = holder.binding

        // Apply reading mode background and color filter
        val isDark = readingTheme == ReadingTheme.INVERT_NIGHT
        val pageBg = if (isDark) Color.BLACK else Color.WHITE
        binding.pageContainer.setBackgroundColor(pageBg)
        binding.ivPage.setBackgroundColor(pageBg)
        binding.ivPage.colorFilter = readingTheme.getColorFilter()

        // Set dimensions: width matches parent (full screen horizontal), height adapts to aspect ratio
        val ratio = if (pageRatios[position] > 0) pageRatios[position] else 1.414f
        val estimatedHeight = (currentWidth * ratio).toInt()
        val lp = binding.ivPage.layoutParams
        if (lp.width != ViewGroup.LayoutParams.MATCH_PARENT || lp.height != estimatedHeight) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT
            lp.height = estimatedHeight
            binding.ivPage.layoutParams = lp
        }

        // Check if bitmap is in cache
        val cached = pageBitmapCache.get(position)
        if (cached != null && !cached.isRecycled) {
            binding.pbPageLoading.visibility = View.GONE
            val actualRatio = cached.height.toFloat() / cached.width.toFloat()
            pageRatios[position] = actualRatio
            val exactHeight = (currentWidth * actualRatio).toInt()
            if (binding.ivPage.layoutParams.height != exactHeight) {
                binding.ivPage.layoutParams.height = exactHeight
            }
            binding.ivPage.setImageBitmap(cached)
            return
        }

        // Render page asynchronously
        binding.pbPageLoading.visibility = View.VISIBLE
        binding.ivPage.setImageBitmap(null)

        holder.renderJob = scope.launch(Dispatchers.IO) {
            val bitmap = renderPage(position)
            withContext(Dispatchers.Main) {
                if (holder.boundPosition == position) {
                    binding.pbPageLoading.visibility = View.GONE
                    if (bitmap != null) {
                        pageBitmapCache.put(position, bitmap)
                        val actualRatio = bitmap.height.toFloat() / bitmap.width.toFloat()
                        pageRatios[position] = actualRatio
                        val exactHeight = (currentWidth * actualRatio).toInt()
                        if (binding.ivPage.layoutParams.height != exactHeight) {
                            binding.ivPage.layoutParams.height = exactHeight
                        }
                        binding.ivPage.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    override fun onViewRecycled(holder: PageViewHolder) {
        super.onViewRecycled(holder)
        holder.renderJob?.cancel()
        holder.boundPosition = -1
        holder.binding.ivPage.setImageBitmap(null)
    }

    private fun renderPage(pageIndex: Int): Bitmap? {
        if (pageIndex !in 0 until pdfRenderer.pageCount) return null
        return try {
            val fullBitmap = synchronized(pdfRenderer) {
                val page = pdfRenderer.openPage(pageIndex)
                val pw = page.width
                val ph = page.height
                val ratio = ph.toFloat() / pw.toFloat()

                // Render at high resolution for razor-sharp vector clarity.
                // On low-res displays (such as Samsung Galaxy J2 Core @ 540px width),
                // rendering at min 1080px (2x supersampling) enables crisp vector glyphs
                // and hardware bilinear anti-aliasing during display.
                val targetWidth = maxOf(currentWidth * 2, 1080).coerceIn(1080, 2048)
                val targetHeight = (targetWidth * ratio).toInt().coerceAtMost(4096)

                val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)

                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                bitmap
            }

            // Silent, automatic content-width fitting (ReadEra style)
            val cropRect = detectContentCropRect(fullBitmap)
            if (cropRect.left > 0 || cropRect.top > 0 || cropRect.right < fullBitmap.width || cropRect.bottom < fullBitmap.height) {
                val cropW = (cropRect.right - cropRect.left).coerceAtLeast(1)
                val cropH = (cropRect.bottom - cropRect.top).coerceAtLeast(1)
                val cropped = Bitmap.createBitmap(fullBitmap, cropRect.left, cropRect.top, cropW, cropH)
                if (cropped != fullBitmap) {
                    fullBitmap.recycle()
                }
                cropped
            } else {
                fullBitmap
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun detectContentCropRect(bitmap: Bitmap): Rect {
        val width = bitmap.width
        val height = bitmap.height
        val step = 4

        fun getLum(pixel: Int): Int {
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            return (r * 299 + g * 587 + b * 114) / 1000
        }

        // Sample 4 corner pixels to determine paper background luminance (white, sepia, gray)
        val cornerPixels = intArrayOf(
            bitmap.getPixel(4.coerceAtMost(width - 1), 4.coerceAtMost(height - 1)),
            bitmap.getPixel((width - 5).coerceAtLeast(0), 4.coerceAtMost(height - 1)),
            bitmap.getPixel(4.coerceAtMost(width - 1), (height - 5).coerceAtLeast(0)),
            bitmap.getPixel((width - 5).coerceAtLeast(0), (height - 5).coerceAtLeast(0))
        )
        var bgLumSum = 0
        for (p in cornerPixels) bgLumSum += getLum(p)
        val bgLum = bgLumSum / 4

        val colCounts = IntArray(width)
        val rowCounts = IntArray(height)
        val rowBuffer = IntArray(width)

        for (y in 0 until height step step) {
            bitmap.getPixels(rowBuffer, 0, width, 0, y, width, 1)
            for (x in 0 until width step step) {
                val lum = getLum(rowBuffer[x])
                if (abs(lum - bgLum) > 20) {
                    colCounts[x]++
                    rowCounts[y]++
                }
            }
        }

        var minX = -1
        var maxX = -1
        for (x in 0 until width step step) {
            if (colCounts[x] >= 2) {
                if (minX == -1) minX = x
                maxX = x
            }
        }

        var minY = -1
        var maxY = -1
        for (y in 0 until height step step) {
            if (rowCounts[y] >= 2) {
                if (minY == -1) minY = y
                maxY = y
            }
        }

        // If no content found or content is narrower than 20% of width
        if (minX == -1 || maxX == -1 || minY == -1 || maxY == -1 || (maxX - minX) < width * 0.20f) {
            if (docCropLeftPct > 0f && docCropRightPct > 0f) {
                val l = (width * docCropLeftPct).toInt().coerceAtLeast(0)
                val r = (width * (1f - docCropRightPct)).toInt().coerceAtMost(width)
                val t = (height * 0.04f).toInt()
                val b = (height * 0.96f).toInt()
                return Rect(l, t, r, b)
            }
            return Rect(0, 0, width, height)
        }

        val contentW = maxX - minX
        val contentWPct = contentW.toFloat() / width.toFloat()

        // If page is full-bleed (> 88% width), don't crop horizontal margins (e.g. covers, comics, art)
        if (contentWPct >= 0.88f) {
            return Rect(0, 0, width, height)
        }

        // Update document-level baseline margin for standard text (30% to 85% width)
        if (contentWPct in 0.30f..0.85f) {
            synchronized(this) {
                if (contentWPct > docMaxContentWPct) {
                    docMaxContentWPct = contentWPct
                    docCropLeftPct = (minX.toFloat() / width.toFloat()).coerceAtLeast(0.04f)
                    docCropRightPct = ((width - maxX).toFloat() / width.toFloat()).coerceAtLeast(0.04f)
                }
            }
        }

        // Standardize text column width across pages so font size remains consistent
        var effectiveMinX = minX
        var effectiveMaxX = maxX
        if (docMaxContentWPct > 0f && contentWPct < docMaxContentWPct * 0.85f) {
            // Expand to document baseline width, centered around this page's content
            val targetW = (width * docMaxContentWPct).toInt()
            val center = (minX + maxX) / 2
            effectiveMinX = (center - targetW / 2).coerceAtLeast(0)
            effectiveMaxX = (effectiveMinX + targetW).coerceAtMost(width)
        }

        // Responsive reading padding (matching ReadEra's visual aesthetics):
        // In landscape (width > 1200), use ~7.5% padding so text fills ~74% (exact ReadEra layout)
        // In portrait, use ~3.5% padding so text fills ~88%-92% of compact screens (Galaxy J2 Core)
        val isLandscape = currentWidth > 1200
        val horizontalPadPct = if (isLandscape) 0.075f else 0.035f
        val verticalPadPct = 0.02f

        val padX = (width * horizontalPadPct).toInt()
        val padY = (height * verticalPadPct).toInt()

        val cropLeft = (effectiveMinX - padX).coerceAtLeast(0)
        val cropRight = (effectiveMaxX + padX).coerceAtMost(width)
        val cropTop = (minY - padY).coerceAtLeast(0)
        val cropBottom = (maxY + padY).coerceAtMost(height)

        return Rect(cropLeft, cropTop, cropRight, cropBottom)
    }

    override fun getItemCount(): Int = pdfRenderer.pageCount

    fun updateWidth(newWidth: Int) {
        if (newWidth > 0 && newWidth != currentWidth) {
            currentWidth = newWidth
            clearCache()
            notifyDataSetChanged()
        }
    }

    fun setReadingTheme(theme: ReadingTheme) {
        readingTheme = theme
        notifyDataSetChanged()
    }

    fun clearCache() {
        pageBitmapCache.evictAll()
    }
}