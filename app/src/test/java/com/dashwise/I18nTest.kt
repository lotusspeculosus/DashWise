package com.dashwise

import org.robolectric.RuntimeEnvironment
import com.dashwise.i18n.I18n
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class I18nTest {
    @After
    fun reset() {
        I18n.forced = null
    }

    @Test
    fun placeholdersAndFallback() {
        val table = I18n.parse(
            "# comment\n" +
                "Connect to %1\$s\tMit %1\$s verbinden\n" +
                "%1\$s of %2\$s\t%2\$s: %1\$s\n" +                 // order may change
                "Broken %1\$s\tKaputt\n" +                         // placeholder lost → ignored
                "%.1f V now\t%.1f V jetzt\n" +
                "%.1f km\t%d km\n" +                               // format changed → ignored
                "Line\\nbreak\tZeilen\\numbruch\n",
        )
        I18n.install("de", table)
        I18n.forced = "de"
        assertEquals("Mit Adapter verbinden", I18n.t("Connect to %1\$s", "Adapter"))
        assertEquals("5: 3", I18n.t("%1\$s of %2\$s", 3, 5))
        assertEquals("Broken x", I18n.t("Broken %1\$s", "x"))
        assertEquals("%.1f V jetzt", I18n.t("%.1f V now"))
        assertEquals("%.1f km", I18n.t("%.1f km"))
        assertEquals("Zeilen\numbruch", I18n.t("Line\nbreak"))
        assertEquals("Not translated", I18n.t("Not translated"))
        I18n.forced = "en"
        assertEquals("Connect to X", I18n.t("Connect to %1\$s", "X"))
        I18n.forced = "ja" // not an EU language: English
        assertEquals("Connect to X", I18n.t("Connect to %1\$s", "X"))
    }

    @Test
    fun compatibility() {
        assertTrue(I18n.compatible("10 % of the pump", "10 % genau"))
        assertTrue(I18n.compatible("%+.1f %%", "%+.1f %%"))
        assertFalse(I18n.compatible("%,.0f km", "%.0f km"))
        assertFalse(I18n.compatible("%1\$s and %2\$s", "%1\$s und"))
    }

    /** Every shipped file parses, and every line in it survives the placeholder check. */
    @Test
    fun shippedFilesAreValid() {
        val ctx = RuntimeEnvironment.getApplication()
        val files = ctx.assets.list("i18n").orEmpty().filter { it.endsWith(".tsv") }
        assertTrue("no translation files", files.isNotEmpty())
        for (f in files) {
            val text = ctx.assets.open("i18n/$f").bufferedReader().readText()
            val lines = text.lines().count { it.isNotBlank() && !it.startsWith("#") }
            val parsed = I18n.parse(text)
            assertEquals("$f: lines rejected", lines, parsed.size)
            assertTrue("$f is not an EU language", f.removeSuffix(".tsv") in I18n.LANGUAGES)
        }
    }

    /**
     * Texts that are translated where they are shown (t(page.title), t(signal.labelEn) …) instead of
     * at a literal t("…") call: the key tool can't see them, so check here that each one has a
     * translation. German stands for all languages (they are built from the same master list).
     */
    @Test
    fun dynamicLabelsAreTranslated() {
        val ctx = RuntimeEnvironment.getApplication()
        val de = I18n.parse(ctx.assets.open("i18n/de.tsv").bufferedReader().readText())
        val labels = buildList {
            com.dashwise.ui.settings.SettingsPage.entries.forEach { add(it.title); add(it.subtitle) }
            com.dashwise.ui.Tab.entries.forEach { add(it.label) }
            com.dashwise.obd.FuelType.entries.forEach { add(it.label) }
            com.dashwise.drive.PerformanceTimer.Kind.entries.forEach { add(it.label) }
            com.dashwise.obd.Signals.ALL.forEach { add(it.labelEn) }
        }.distinct()
        // Short abbreviations (RPM, MAF, STFT B1 …) stay as they are in every language on purpose.
        val missing = labels.filter { it !in de && !Regex("^[A-Z0-9 /().%-]{1,10}$").matches(it) }
        assertTrue("not in the translations: $missing", missing.isEmpty())
    }
}
