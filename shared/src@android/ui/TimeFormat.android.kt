package com.example.remotemonitor.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

actual fun formatLocalTime(timestampMs: Long): String {
    val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    return formatter.format(Date(timestampMs))
}
