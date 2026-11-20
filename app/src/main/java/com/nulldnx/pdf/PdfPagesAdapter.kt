package com.nulldnx.pdf

import android.graphics.Bitmap
import android.graphics.Color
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

class PdfPagesAdapter(
    private val pdfRenderer: PdfRenderer,
    private var readingTheme: ReadingTheme = ReadingTheme.INVERT_NIGHT,
    initialWidth: Int
) : RecyclerView.Adapter<PdfPagesAdapter.PageViewHolder>() {

    private val scope = CoroutineScope(Dispatchers.Main)
    var currentWidth: Int = initialWidth
        private set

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
            synchronized(pdfRenderer) {
                val page = pdfRenderer.openPage(pageIndex)
                val pw = page.width
                val ph = page.height
                val ratio = ph.toFloat() / pw.toFloat()
                pageRatios[pageIndex] = ratio

                // Render at high resolution for razor-sharp text clarity.
                // On low-res displays (such as Samsung Galaxy J2 Core @ 540px width),
                // rendering at 540px produces heavily degraded ~60 DPI font rasterization.
                // Rendering at min 1080px (2x supersampling) enables crisp vector glyphs
                // and hardware bilinear anti-aliasing during display.
                val targetWidth = maxOf(currentWidth * 2, 1080).coerceIn(1080, 2048)
                val targetHeight = (targetWidth * ratio).toInt().coerceAtMost(4096)

                val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)

                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                bitmap
            }
        } catch (_: Exception) {
            null
        }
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
