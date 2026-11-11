package one.monero.moneroone.widget

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Monero One" on the Wallet widget: hidden at 2 cells wide (it wrapped to 3 lines), shown from 240dp. */
class WalletWidgetNameTest {

    @Test fun twoCellsWideShowsTheLogoWithoutTheName() {
        assertFalse(WalletWidget.showsName(0)) // the launcher has not sent a size yet
        assertFalse(WalletWidget.showsName(110))
        assertFalse(WalletWidget.showsName(175))
        assertFalse(WalletWidget.showsName(239))
    }

    @Test fun threeCellsWideAndMoreShowTheName() {
        assertTrue(WalletWidget.showsName(240))
        assertTrue(WalletWidget.showsName(280))
        assertTrue(WalletWidget.showsName(380))
    }
}
