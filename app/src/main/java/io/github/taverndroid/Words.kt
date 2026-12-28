package io.github.taverndroid

import java.util.Locale

/** The app speaks English, and Chinese on a phone that is set to Chinese. */
fun tr(english: String, chinese: String): String = if (Locale.getDefault().language == "zh") chinese else english
