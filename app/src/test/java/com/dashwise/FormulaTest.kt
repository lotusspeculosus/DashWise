package com.dashwise

import com.dashwise.decode.Formula
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormulaTest {
    private fun eval(f: String, vararg b: Int) = Formula.parse(f).eval(b)!!

    @Test
    fun standardFormulas() {
        assertEquals(50.0, eval("A-40", 90), 1e-9)
        assertEquals(1726.0, eval("(A*256+B)/4", 0x1A, 0xF8), 1e-9)
        assertEquals(100.0, eval("A*100/255", 255), 1e-9)
        assertEquals(-2.0, eval("s8(A)", 0xFE), 1e-9)
        assertEquals(-1.0, eval("s16(A,B)", 0xFF, 0xFF), 1e-9)
        assertEquals(1.0, eval("bit(C,3)", 0, 0, 0x08), 1e-9)
        assertEquals(-5.0, eval("-(A+B)", 2, 3), 1e-9)
        assertEquals(4.0, eval("a*2", 2), 1e-9) // lower case letters work
    }

    @Test
    fun badFormulasRejectedAndShortRepliesGiveNull() {
        listOf("", "A+", "(A", "AB", "foo(A)", "s16(A)", "A $ B").forEach { assertNull(it, Formula.tryParse(it)) }
        assertNull(Formula.parse("A+B").eval(intArrayOf(1)))
        assertNull(Formula.parse("A/0").eval(intArrayOf(1)))
    }
}
