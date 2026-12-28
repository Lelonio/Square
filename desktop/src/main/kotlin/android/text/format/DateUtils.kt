package android.text.format

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object DateUtils {
    const val FORMAT_SHOW_YEAR = 0x4
    const val FORMAT_NO_YEAR = 0x8
    const val FORMAT_SHOW_DATE = 0x10
    const val FORMAT_ABBREV_MONTH = 0x10000

    @JvmStatic
    fun formatDateTime(context: android.content.Context, millis: Long, flags: Int): String {
        val month = if (flags and FORMAT_ABBREV_MONTH != 0) "MMM" else "MMMM"
        val pattern = if (flags and FORMAT_SHOW_YEAR != 0) "d $month yyyy" else "d $month"
        return DateTimeFormatter.ofPattern(pattern).format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
    }
}
