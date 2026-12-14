package bzh.dargio.boursosignal.di

import android.content.Context
import kotlinx.coroutines.flow.first
import bzh.dargio.boursosignal.data.local.AppDatabase
import bzh.dargio.boursosignal.data.prefs.SettingsStore
import bzh.dargio.boursosignal.data.remote.CalendarProvider
import bzh.dargio.boursosignal.data.remote.NewsProvider
import bzh.dargio.boursosignal.data.repo.AdviceRepository
import bzh.dargio.boursosignal.data.repo.CalendarRepository
import bzh.dargio.boursosignal.data.repo.PriceAlertRepository
import bzh.dargio.boursosignal.data.repo.MarketRepository
import bzh.dargio.boursosignal.data.repo.NotificationLogRepository
import bzh.dargio.boursosignal.data.repo.PaperRepository
import bzh.dargio.boursosignal.data.repo.PortfolioRepository
import bzh.dargio.boursosignal.data.repo.SignalRepository
import bzh.dargio.boursosignal.data.repo.StrategyRepository
import bzh.dargio.boursosignal.data.repo.WatchlistRepository
import bzh.dargio.boursosignal.data.universe.UniverseProvider
import bzh.dargio.boursosignal.domain.MarketScannerService
import bzh.dargio.boursosignal.domain.PaperTradingService
import bzh.dargio.boursosignal.domain.SignalRefresher

/**
 * Conteneur d'injection de dépendances manuel (sans framework) : instancie la
 * base, les réglages, les repositories et les services, partagés dans toute
 * l'application. Simple et suffisant pour une app mono-utilisateur.
 */
class AppContainer(context: Context) {

    private val db = AppDatabase.build(context)

    val settings = SettingsStore(context)

    val watchlistRepository = WatchlistRepository(db.instrumentDao())
    val marketRepository = MarketRepository(db.candleDao(), settings)
    val portfolioRepository = PortfolioRepository(db.portfolioDao())
    val signalRepository = SignalRepository(db.signalDao())
    val strategyRepository = StrategyRepository(db.strategyDao())
    val paperRepository = PaperRepository(db.paperDao()) { settings.activeFeeProfile() }
    val universeProvider = UniverseProvider(context)
    val newsProvider = NewsProvider()
    val adviceRepository = AdviceRepository(db.adviceDao())
    val notificationLogRepository = NotificationLogRepository(db.notificationLogDao())
    val priceAlertRepository = PriceAlertRepository(db.priceAlertDao())
    val calendarRepository = CalendarRepository(CalendarProvider(), settings)

    val signalRefresher = SignalRefresher(
        watchlist = watchlistRepository,
        market = marketRepository,
        strategies = strategyRepository,
        portfolio = portfolioRepository,
        signals = signalRepository,
        isHeld = { t ->
            portfolioRepository.position(t) != null ||
                (paperRepository.isEnabled() && paperRepository.observePositions().first().any { it.ticker == t })
        },
    )

    val paperTradingService = PaperTradingService(paperRepository)

    val marketScannerService = MarketScannerService(
        universe = universeProvider,
        market = marketRepository,
        strategies = strategyRepository,
        advice = adviceRepository,
        calendar = calendarRepository,
    )
}
