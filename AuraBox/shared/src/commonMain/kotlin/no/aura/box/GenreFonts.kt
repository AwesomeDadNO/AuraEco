package no.aura.box

import androidx.compose.ui.text.font.FontWeight

/**
 * The TV app names Android system fonts ("casual", "cursive" …). Desktop and iPad
 * have none of those, so each name maps to look-alike fonts that ship with macOS/iOS,
 * Windows or Linux; the first one installed is used, else the default font.
 */
fun genreFontCandidates(typeface: String): List<String> = when (typeface) {
    "sans-serif-condensed" -> listOf("Avenir Next Condensed", "Bahnschrift Condensed", "Arial Narrow", "DejaVu Sans Condensed", "Liberation Sans Narrow")
    "casual" -> listOf("Marker Felt", "Chalkboard SE", "Comic Sans MS", "Comic Neue")
    "serif" -> listOf("Didot", "Baskerville", "Georgia", "Times New Roman", "DejaVu Serif")
    "monospace" -> listOf("Menlo", "Consolas", "DejaVu Sans Mono")
    "cursive" -> listOf("Snell Roundhand", "Apple Chancery", "Segoe Script", "URW Chancery L")
    "sans-serif-light" -> listOf("Helvetica Neue", "Segoe UI Light", "DejaVu Sans")
    "serif-monospace" -> listOf("American Typewriter", "Courier New", "Courier", "Liberation Mono")
    "sans-serif-smallcaps" -> listOf("Copperplate", "Copperplate Gothic Bold", "Felix Titling")
    "sans-serif-black" -> listOf("Futura", "Arial Black", "Impact")
    else -> listOf("Avenir Next", "Segoe UI", "Helvetica Neue", "Arial", "DejaVu Sans")
}

/** Weight for a genre card: "light" names stay light, the rest follow the lettering's bold flag. */
fun genreFontWeight(typeface: String, bold: Boolean): FontWeight = when {
    typeface.endsWith("-light") -> FontWeight.Light
    typeface.endsWith("-black") -> FontWeight.Black
    bold -> FontWeight.Bold
    else -> FontWeight.Normal
}
