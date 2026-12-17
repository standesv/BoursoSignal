package bzh.dargio.boursosignal.domain.signals

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class AutoPilotTest {
    // Mercredi 16/12/2026
    private val session = LocalDateTime.of(2026, 12, 16, 11, 0)
    private val cfg = AutoPilotConfig()
    private val strat = StrategyConfig()

    private fun cand(t: String, price: Double = 100.0, score: Double = 0.5, sector: String? = null) =
        AutoCandidate(t, price, score, "idée", null, sector)

    private fun decide(
        now: LocalDateTime = session, c: AutoPilotConfig = cfg, cash: Double = 10_000.0, equity: Double = 10_000.0,
        holdings: List<AutoHolding> = emptyList(), candidates: List<AutoCandidate> = emptyList(),
        lastSales: Map<String, LocalDate> = emptyMap(), buysToday: Int = 0, fee: FeeProfile = FeeProfile.NONE,
    ) = AutoPilot.decide(now, c, strat, cash, equity, holdings, candidates, lastSales, buysToday, fee)

    @Test fun no_order_outside_session() {
        val c = listOf(cand("AI.PA"))
        assertTrue(decide(now = LocalDateTime.of(2026, 12, 16, 8, 50), candidates = c).isEmpty())   // pré-ouverture
        assertTrue(decide(now = LocalDateTime.of(2026, 12, 16, 9, 2), candidates = c).isEmpty())    // fixing d'ouverture
        assertTrue(decide(now = LocalDateTime.of(2026, 12, 16, 17, 28), candidates = c).isEmpty())  // fixing de clôture
        assertTrue(decide(now = LocalDateTime.of(2026, 12, 19, 11, 0), candidates = c).isEmpty())   // samedi
        assertFalse(decide(candidates = c).isEmpty())
    }

    @Test fun sell_advice_sells_everything_and_trim_sells_half_once() {
        val h = listOf(
            AutoHolding("AC.PA", 10.0, 50.0, ExitAction.SELL, "stop touché"),
            AutoHolding("AI.PA", 7.0, 180.0, ExitAction.TRIM, "objectif atteint"),
            AutoHolding("OR.PA", 4.0, 400.0, ExitAction.TRIM, "objectif", alreadyTrimmed = true),
            AutoHolding("MC.PA", 1.0, 600.0, ExitAction.TRIM, "objectif"),
            AutoHolding("SU.PA", 3.0, 200.0, ExitAction.HOLD, ""),
        )
        val o = decide(holdings = h, c = cfg.copy(buyEnabled = false))
        assertEquals(2, o.size)
        assertEquals(AutoOrderKind.SELL, o[0].kind); assertNull(o[0].quantity)
        assertEquals(AutoOrderKind.TRIM, o[1].kind); assertEquals(3, o[1].quantity)
    }

    @Test fun sells_disabled_means_no_sell() {
        val h = listOf(AutoHolding("AC.PA", 10.0, 50.0, ExitAction.SELL, "stop"))
        assertTrue(decide(holdings = h, c = cfg.copy(sellEnabled = false, buyEnabled = false)).isEmpty())
    }

    @Test fun buys_best_scores_within_daily_limit_and_slots() {
        val c = listOf(cand("A", score = 0.2), cand("B", score = 0.9), cand("C", score = 0.6))
        val o = decide(candidates = c)
        assertEquals(listOf("B", "C"), o.map { it.ticker })          // 2 achats / jour max
        assertTrue(o.all { it.kind == AutoOrderKind.BUY && (it.quantity ?: 0) > 0 })
        assertEquals(listOf("B"), decide(candidates = c, buysToday = 1).map { it.ticker })
        val full = (1..6).map { AutoHolding("H$it", 1.0, 10.0, ExitAction.HOLD, "") }
        assertTrue(decide(candidates = c, holdings = full).isEmpty())  // 6 lignes = plein
    }

    @Test fun no_rebuy_during_cooldown_nor_already_held() {
        val c = listOf(cand("AC.PA", score = 0.9), cand("AI.PA", score = 0.5))
        val o = decide(candidates = c, lastSales = mapOf("AC.PA" to LocalDate.of(2026, 12, 14)),
            holdings = listOf(AutoHolding("AI.PA", 2.0, 100.0, ExitAction.HOLD, "")))
        assertTrue(o.isEmpty())
        val later = decide(candidates = c, lastSales = mapOf("AC.PA" to LocalDate.of(2026, 12, 1)))
        assertEquals("AC.PA", later.first().ticker)
    }

    @Test fun a_stock_sold_now_is_not_bought_back_in_the_same_pass() {
        val h = listOf(AutoHolding("AC.PA", 10.0, 50.0, ExitAction.SELL, "stop"))
        val o = decide(holdings = h, candidates = listOf(cand("AC.PA", score = 0.9)))
        assertEquals(listOf(AutoOrderKind.SELL), o.map { it.kind })
    }

    @Test fun keeps_cash_reserve_and_fees_inside_budget() {
        // 1 000 € de liquidités, réserve 10 % de 10 000 € = 1 000 € : rien à acheter.
        assertTrue(decide(cash = 1_000.0, candidates = listOf(cand("A"))).isEmpty())
        // 2 000 € : budget 1 000 €, frais 0,6 % (min 1,99 €) compris → 9 actions à 100 €.
        val fee = FeeProfile("t", "t", 0.6, 1.99)
        val o = decide(cash = 2_000.0, candidates = listOf(cand("A")), fee = fee)
        assertEquals(9, o.single().quantity)
    }

    @Test fun position_weight_is_capped_and_sector_limit_applies() {
        // Sans plan : 20 % de 10 000 € = 2 000 € max par ligne.
        val o = decide(candidates = listOf(cand("A", price = 100.0)))
        assertEquals(20, o.single().quantity)
        val h = listOf(
            AutoHolding("X", 1.0, 10.0, ExitAction.HOLD, "", sector = "Luxe"),
            AutoHolding("Y", 1.0, 10.0, ExitAction.HOLD, "", sector = "Luxe"),
        )
        assertTrue(decide(holdings = h, candidates = listOf(cand("Z", sector = "Luxe"))).isEmpty())
    }

    @Test fun too_small_orders_are_skipped() {
        val o = decide(cash = 1_300.0, equity = 10_000.0, candidates = listOf(cand("A", price = 400.0)))
        assertTrue(o.isEmpty()) // budget 300 € : moins d'une action à 400 €
    }
}
