package com.nulldnx.pdf

import android.content.Context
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
    context: Context,
    private val pdfRenderer: PdfRenderer,
    private var readingTheme: ReadingTheme,
    private val onPageClick: () -> Unit
) : RecyclerView.Adapter<PdfPagesAdapter.PageViewHolder>() {

    private val scope = CoroutineScope(Dispatchers.Main)
    private val screenWidth = context.resources.displayMetrics.widthPixels

    // LRU Cache for rendered page bitmaps (stores up to 6 pages in memory)
    private val maxCachePages = 6
    private val pageBitmapCache = object : LruCache<Int, Bitmap>(maxCachePages) {
        override fun entryRemoved(evicted: Boolean, key: Int?, oldValue: Bitmap?, newValue: Bitmap?) {
            if (evicted && oldValue != null && !oldValue.isRecycled) {
                oldValue.recycle()
            }
        }
    }

    // Cache page aspect ratios (height / width) to prevent layout jumps during scrolling
    private val pageRatios = FloatArray(pdfRenderer.pageCount)

    init {
        // Pre-calculate page aspect ratios
        scope.launch(Dispatchers.IO) {
            for (i in 0 until pdfRenderer.pageCount) {
                try {
                    synchronized(pdfRenderer) {
                        val page = pdfRenderer.openPage(i)
                        pageRatios[i] = page.height.toFloat() / page.width.toFloat()
                        page.close()
                    }
                } catch (_: Exception) {
                    pageRatios[i] = 1.414f // Standard A4 fallback ratio
                }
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

        // Apply reading mode color filter directly
        binding.ivPage.colorFilter = readingTheme.getColorFilter()

        // Clicking anywhere on the page toggles the reading toolbars
        binding.root.setOnClickListener { onPageClick() }

        // Set estimated height to prevent scrolling jumps
        val ratio = if (pageRatios[position] > 0) pageRatios[position] else 1.414f
        val estimatedHeight = (screenWidth * ratio).toInt()
        val lp = binding.ivPage.layoutParams
        if (lp.height != estimatedHeight) {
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

                // Render at screen density matching width for crystal clear sharpness
                val scale = ((screenWidth.toFloat() / pw.toFloat()) * 1.35f).coerceIn(1.0f, 2.5f)
                val renderWidth = (pw * scale).toInt().coerceAtMost(2048)
                val renderHeight = (ph * scale).toInt().coerceAtMost(4096)

                val bitmap = Bitmap.createBitmap(renderWidth, renderHeight, Bitmap.Config.ARGB_8888)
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

    fun setReadingTheme(theme: ReadingTheme) {
        readingTheme = theme
        notifyDataSetChanged()
    }

    fun clearCache() {
        pageBitmapCache.evictAll()
    }
}
