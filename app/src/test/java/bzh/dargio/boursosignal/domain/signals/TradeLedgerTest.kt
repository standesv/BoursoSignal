package bzh.dargio.boursosignal.domain.signals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TradeLedgerTest {
    private fun buy(id: Long, q: Double, p: Double, f: Double = 0.0, t: String = "RI.PA") = LedgerTrade(id, t, true, q, p, f)
    private fun sell(id: Long, q: Double, p: Double, f: Double = 0.0, t: String = "RI.PA") = LedgerTrade(id, t, false, q, p, f)

    @Test fun real_mode_pru_includes_fees_and_matches_sell_dialog() {
        // Comme recordTransaction : PRU = (10×100 + 5) / 10 = 100,50
        val d = TradeLedger.replay(listOf(buy(1, 10.0, 100.0, 5.0), sell(2, 4.0, 110.0, 3.0)), feesInPru = true)
        val s = d.getValue(2)
        assertEquals(100.5, s.pruBefore!!, 1e-9)
        assertEquals(437.0, s.cashFlow, 1e-9)              // 440 − 3
        assertEquals(402.0, s.costBasis!!, 1e-9)           // 4 × 100,5
        assertEquals(35.0, s.margin!!, 1e-9)
        assertEquals(35.0, s.netResult!!, 1e-9)            // frais d'achat déjà dans le PRU
        assertEquals(6.0, s.quantityAfter, 1e-9)
        assertEquals(100.5, s.pruAfter, 1e-9)
    }

    @Test fun paper_mode_allocates_buy_fees_proportionally() {
        val d = TradeLedger.replay(
            listOf(buy(1, 10.0, 100.0, 6.0), sell(2, 5.0, 90.0, 2.7), sell(3, 5.0, 120.0, 3.6)),
            feesInPru = false,
        )
        val s1 = d.getValue(2)
        assertEquals(100.0, s1.pruBefore!!, 1e-9)
        assertEquals(447.3 - 500.0, s1.margin!!, 1e-9)     // identique à SellPaperDialog
        assertEquals(3.0, s1.buyFeesShare, 1e-9)
        assertEquals(447.3 - 500.0 - 3.0, s1.netResult!!, 1e-9)
        val s2 = d.getValue(3)
        assertEquals(3.0, s2.buyFeesShare, 1e-9)
        assertEquals(596.4 - 500.0 - 3.0, s2.netResult!!, 1e-9)
        assertEquals(0.0, s2.quantityAfter, 1e-9)
        // Le total réalisé = argent sorti − argent rentré
        val total = TradeLedger.summary(d.values).total
        assertEquals((447.3 + 596.4) - (1000.0 + 6.0), total, 1e-9)
        assertEquals(1, TradeLedger.summary(d.values).winners)
        assertEquals(1, TradeLedger.summary(d.values).losers)
    }

    @Test fun weighted_pru_across_several_buys_and_tickers() {
        val d = TradeLedger.replay(
            listOf(buy(1, 10.0, 100.0), buy(2, 5.0, 50.0, t = "AC.PA"), buy(3, 10.0, 120.0), sell(4, 20.0, 130.0)),
            feesInPru = true,
        )
        assertEquals(100.0, d.getValue(3).pruBefore!!, 1e-9)
        assertEquals(110.0, d.getValue(3).pruAfter, 1e-9)
        assertEquals(110.0, d.getValue(4).pruBefore!!, 1e-9)
        assertEquals(400.0, d.getValue(4).netResult!!, 1e-9)
        assertEquals(50.0, d.getValue(2).pruAfter, 1e-9)    // l'autre valeur n'est pas mélangée
    }

    @Test fun position_reopened_after_full_sale_restarts_pru() {
        val d = TradeLedger.replay(
            listOf(buy(1, 2.0, 100.0), sell(2, 2.0, 100.0), buy(3, 2.0, 50.0), sell(4, 1.0, 60.0)),
            feesInPru = true,
        )
        assertNull(d.getValue(3).pruBefore)
        assertEquals(50.0, d.getValue(4).pruBefore!!, 1e-9)
        assertEquals(10.0, d.getValue(4).netResult!!, 1e-9)
    }

    @Test fun sale_without_known_purchase_is_flagged_not_invented() {
        val d = TradeLedger.replay(listOf(sell(1, 3.0, 10.0, 1.0)), feesInPru = true)
        val s = d.getValue(1)
        assertTrue(s.incomplete)
        assertNull(s.netResult)
        assertEquals(29.0, s.cashFlow, 1e-9)
        assertEquals(0, TradeLedger.summary(d.values).sales)
    }

    @Test fun oversized_sale_is_flagged_incomplete() {
        val d = TradeLedger.replay(listOf(buy(1, 2.0, 10.0), sell(2, 3.0, 12.0)), feesInPru = true)
        assertTrue(d.getValue(2).incomplete)
        assertNotNull(d.getValue(2).netResult)
    }

    @Test fun latent_on_buy_counts_fees() {
        val d = TradeLedger.replay(listOf(buy(1, 10.0, 100.0, 5.0)), feesInPru = false)
        val (pnl, pct) = TradeLedger.latentOnBuy(d.getValue(1), 10.0, 110.0)
        assertEquals(95.0, pnl, 1e-9)
        assertEquals(95.0 / 1005.0 * 100, pct!!, 1e-9)
    }
}
