package com.dashwise

import com.dashwise.community.Community
import com.dashwise.data.DidStatus
import com.dashwise.data.UserDidEntity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class CommunityTest {

    @Test
    fun familyIgnoresSerialNumber() {
        val a = Community.family("TSMAZC53SL0123456")!!
        val b = Community.family("TSMAZC53SL0999999")!!   // same model, other car
        val c = Community.family("TSMAZC53SM0123456")!!   // other model year
        assertEquals(a, b)
        assertNotEquals(a.key, c.key)
        assertTrue(Regex("^[0-9a-f]{16}$").matches(a.key))
        assertTrue(a.label.startsWith("Suzuki"))
        assertNull(Community.family(null))
        assertNull(Community.family("short"))
    }

    @Test
    fun onlyOwnConfirmedDecodesAreShared() {
        fun u(h: String, did: Int, status: String = DidStatus.CONFIRMED, formula: String = "A-40", name: String = "X") =
            UserDidEntity(h, did, status, name, "°C", formula, 0)
        val users = listOf(
            u("21@7E0", 8),
            u("7E0", 0x1234),
            u("7E0", 0x1235, status = DidStatus.REJECTED),
            u("18DA10F1", 1),                  // 29-bit: not supported by the community server
            u("21@7E0", 0x2100),               // the whole block is not a value
            u("7E1", 5, formula = "A+"),       // broken formula
            u("7E2", 6, name = "  "),
            u("7E3", 7),                        // taken from the community
        )
        val share = Community.toShare(users, adopted = setOf("7E3:7"))
        assertEquals(listOf("21@7E0:8", "7E0:4660"), share.map { Community.key(it.header, it.did) })
    }

    @Test
    fun serverReplyIsCheckedBeforeUse() {
        val reply = JSONObject(
            """{"ok":true,"decodes":[
              {"header":"21@7E0","did":8,"name":"Oil","unit":"°C","formula":"A-40","cars":3},
              {"header":"7E0","did":70000,"name":"bad did","unit":"","formula":"A","cars":1},
              {"header":"7E0","did":1,"name":"bad formula","unit":"","formula":"rm -rf","cars":1},
              {"header":"evil","did":1,"name":"x","unit":"","formula":"A","cars":1},
              {"header":"7E0","did":2,"name":"\u0007Ctrl\nchars","unit":"kPa","formula":"(A*256+B)/10"}
            ]}""",
        )
        val list = Community.parseList(reply)
        assertEquals(2, list.size)
        assertEquals(3, list[0].cars)
        assertEquals("Ctrlchars", list[1].name)
        assertEquals(1, list[1].cars)
        assertTrue(Community.parseList(JSONObject("{}")).isEmpty())
    }
}
