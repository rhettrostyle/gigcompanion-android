package app.thegigcompanion.android.twa

import org.junit.Assert.assertEquals
import org.junit.Test

class TwaLaunchRecoveryTest {
    @Test
    fun stuckLaunch_retriesOnceThenOpensANormalTab() {
        assertEquals(TwaLaunchRecovery.RETRY, TwaLaunchRecovery.afterTimeout(0))
        assertEquals(TwaLaunchRecovery.BROWSER_TAB, TwaLaunchRecovery.afterTimeout(1))
    }
}
