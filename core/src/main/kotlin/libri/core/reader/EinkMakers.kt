package libri.core.reader

/**
 * The makers of e-ink readers that run Android, as their devices may name their maker or brand (Build.MANUFACTURER,
 * Build.BRAND). The one list of them. Taken from the makers' names in what was read for E-ink mode, not from devices:
 * Report a problem prints a device's maker, so the list is corrected from the first reports.
 */
val EINK_MAKERS: Set<String> = setOf("onyx", "boox", "bigme", "boyue", "likebook", "meebook", "viwoods", "inkbook", "hanvon")

/**
 * Whether a device's maker or brand, as Android gives it, names a maker of e-ink readers: one of its words, in any case,
 * is in [EINK_MAKERS] ("ONYX", "Onyx International" and "BOOX" do; "samsung" and "" do not). Only a guess, for the offer
 * of E-ink on the first shelf: Libri never turns E-ink on by itself.
 */
fun isEinkMaker(name: String): Boolean =
    name.lowercase().split(NOT_IN_A_NAME).any { it in EINK_MAKERS }

private val NOT_IN_A_NAME = Regex("[^\\p{L}\\p{N}]+")
