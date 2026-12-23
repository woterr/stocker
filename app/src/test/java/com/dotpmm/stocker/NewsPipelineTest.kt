package com.dotpmm.stocker

import androidx.test.core.app.ApplicationProvider
import com.dotpmm.stocker.data.Candidate
import com.dotpmm.stocker.data.Ingest
import com.dotpmm.stocker.data.Stories
import com.dotpmm.stocker.data.db.StockerDb
import com.dotpmm.stocker.data.net.RawItem
import com.dotpmm.stocker.domain.model.Market
import com.dotpmm.stocker.domain.model.NewsItem
import com.dotpmm.stocker.domain.model.Tone
import com.dotpmm.stocker.domain.model.WatchStock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Feed items in, stories out: the whole rule-based path against a real database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = TestApp::class)
class NewsPipelineTest {
    private val stocks = listOf(
        WatchStock("RELIANCE", "Reliance Industries", Market.India, "RELIANCE.NS", "NSE", listOf("Reliance", "RIL")),
        WatchStock("INFY", "Infosys", Market.India, "INFY.NS", "NSE"),
        WatchStock("TITAN", "Titan Company Limited", Market.India, "TITAN.NS", "NSE"),
        WatchStock("NVDA", "Nvidia", Market.US, "NVDA", "NASDAQ"),
    )
    private val markets = stocks.associate { it.ticker to it.market }
    // Noon in India, so "an hour earlier" is always the same trading day.
    private val now = java.time.ZonedDateTime.of(2026, 12, 23, 12, 0, 0, 0, java.time.ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli()
    private lateinit var db: StockerDb
    private var serial = 0

    @Before fun open() {
        db = StockerDb(ApplicationProvider.getApplicationContext())
        db.clearNews()
    }

    @After fun close() = db.close()

    private fun item(
        title: String, market: Market = Market.India, owner: String? = null, source: String = "Mint",
        summary: String = "", hoursAgo: Int = 1,
    ) = Candidate(
        RawItem(title, "https://example.com/${serial++}", summary, now - hoursAgo * 3_600_000L, source), source, 0.9, owner, market,
    )

    private fun ingest(vararg items: Candidate) = Ingest(db).process(items.toList(), stocks, now)

    private fun stories(ticker: String? = null, cluster: Boolean = true): List<NewsItem> =
        Stories.collapse(db.linked(ticker, 0L, 1000), now, markets, cluster)

    private fun inIndia() = stories().filter { Market.India in it.markets }

    @Test fun `us feeds never reach indian stocks`() {
        ingest(
            item("Infosys and Nvidia expand AI partnership", Market.US, source = "CNBC"),
            item("Nvidia raises revenue guidance", Market.US, source = "CNBC"),
        )
        assertTrue(inIndia().isEmpty())
        assertEquals(setOf("NVDA"), stories().flatMap { it.tickers }.toSet())
    }

    @Test fun `us commentary and us session reports are kept out of indian news`() {
        ingest(
            item("Infosys (INFY) is significantly undervalued on growth outlook", owner = "INFY", source = "GuruFocus"),
            item("Infosys ADR gains on NYSE after deal win", owner = "INFY"),
            item("Wall Street closes lower as chip stocks slide", summary = "Infosys was among the decliners"),
        )
        assertTrue(inIndia().isEmpty())
    }

    @Test fun `unrelated results of a company query are dropped`() {
        ingest(
            item("Carlsberg India IPO subscribed 69% so far on Day 1", owner = "TITAN"),
            item("Titan to open 40 new stores in Gulf", owner = "TITAN"),
        )
        assertEquals(listOf("Titan to open 40 new stores in Gulf"), stories("TITAN").map { it.article.title })
    }

    @Test fun `one event from many outlets counts once`() {
        ingest(
            item("Reliance enters Venezuela oil production with ONGC, Repsol in new pact", source = "Business Standard", hoursAgo = 5),
            item("Reliance, ONGC Videsh, Repsol Sign PDVSA Deal for Venezuela Oil", source = "Mint", hoursAgo = 4),
            item("Reliance Industries, ONGC Videsh and Repsol sign Venezuela oil deal, target 210,000 barrels a day", source = "NDTV Profit", hoursAgo = 3),
        )
        // A later refresh must join the stored cluster too.
        ingest(item("RIL joins Repsol, ONGC in Venezuela oil project", source = "Reuters"))
        val found = stories("RELIANCE")
        assertEquals(1, found.size)
        assertEquals(3, found[0].extraSources.size)
        assertEquals(1, Stories.toneCounts(found, 0L).total)
        assertEquals("clustering off shows each article", 4, stories("RELIANCE", cluster = false).size)
    }

    @Test fun `price moves appear once a day and never in the tone`() {
        ingest(
            item("Infosys shares plunge 4% in early trade", source = "Mint", hoursAgo = 3),
            item("Infosys stock tumbles to 52-week low", source = "Upstox", hoursAgo = 2),
            item("Infosys slides Wednesday, trades lower", source = "Business Today", hoursAgo = 1),
            item("Infosys cuts revenue guidance for FY27", source = "Reuters"),
        )
        val found = stories("INFY")
        assertEquals(1, found.count { it.article.isRecap })
        assertEquals(Tone.Neutral, found.first { it.article.isRecap }.article.tone)
        val tone = Stories.toneCounts(found, 0L)
        assertEquals(1, tone.negative)
        assertEquals(1, tone.total)
    }

    @Test fun `one excited outlet does not set the tone of a story`() {
        ingest(
            item("Reliance signs Venezuela oil pact with Repsol", source = "A"),
            item("Reliance, Repsol in Venezuela oil venture", source = "B"),
            item("Venezuela oil: Reliance and Repsol to work together", source = "C"),
            item("Repsol, Reliance to run Venezuela oil block", source = "D"),
        )
        val story = stories("RELIANCE").single()
        assertEquals(3, story.extraSources.size)
        assertEquals(Tone.Neutral, story.article.tone)
    }

    @Test fun `an order placed by the company is not its win`() {
        ingest(item("Konstelec Engineers wins Rs 6.78 crore work order from Reliance Industries"))
        assertEquals(Tone.Neutral, stories("RELIANCE").single().article.tone)
    }
}
