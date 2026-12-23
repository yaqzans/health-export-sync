package com.healthexport.sync

import com.healthexport.sync.ui.DashboardModel
import com.healthexport.sync.update.UpdateCheck.isNewer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {
    @Test fun newerVersions() {
        assertTrue(isNewer("2.1.0", "2.0.1"))
        assertTrue(isNewer("2.10.0", "2.9.1"))
        assertTrue(isNewer("3", "2.9.9"))
    }

    @Test fun sameOlderOrOddVersionsStayQuiet() {
        for (v in listOf("2.1.0", "2.1", "2.0.9", "", "beta", "2.2.0-rc1")) assertFalse(v, isNewer(v, "2.1.0"))
    }

    @Test fun aiTextComesFromThePacketCell() {
        assertEquals("line 1\nline 2", DashboardModel.parse("""{"packet":[["line 1\nline 2"]]}""")!!.aiText)
        assertEquals("", DashboardModel.parse("""{"packet":[]}""")!!.aiText)
        assertEquals("", DashboardModel.parse("{}")!!.aiText) // saved by an older version
    }
}
