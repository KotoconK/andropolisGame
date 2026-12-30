package micropolis.port

/** Spanish when the phone is set to Spanish, English otherwise. */
internal fun txt(en: String, es: String): String =
    if (java.util.Locale.getDefault().language == "es") es else en
