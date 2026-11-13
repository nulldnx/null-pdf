package com.nulldnx.pdf

data class RecentDoc(
    val id: Long = 0,
    val uriString: String,
    val fileName: String,
    val fileSize: Long,
    val totalPages: Int,
    val lastPageRead: Int,
    val lastOpenedTimestamp: Long
) {
    val progressPercent: Int
        get() = if (totalPages > 0) ((lastPageRead.toFloat() / totalPages.toFloat()) * 100).toInt() else 0

    val formattedSize: String
        get() {
            if (fileSize <= 0) return ""
            val kb = fileSize / 1024.0
            val mb = kb / 1024.0
            return if (mb >= 1.0) String.format("%.1f MB", mb) else String.format("%.0f KB", kb)
        }
}
