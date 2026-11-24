package pl.tuneprint.ui

internal actual fun avatarInitial(name: String): String {
    if (name.isEmpty()) return ""
    val iterator = android.icu.text.BreakIterator.getCharacterInstance()
    iterator.setText(name)
    return name.substring(0, iterator.next()).uppercase()
}
