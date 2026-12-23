package com.dotpmm.stocker

import com.dotpmm.stocker.domain.model.Market
import com.dotpmm.stocker.domain.model.Tone
import com.dotpmm.stocker.domain.model.WatchStock
import com.dotpmm.stocker.domain.nlp.EventExtractor
import com.dotpmm.stocker.domain.nlp.EventTagger
import com.dotpmm.stocker.domain.nlp.Linker
import com.dotpmm.stocker.domain.nlp.Names
import com.dotpmm.stocker.domain.nlp.Sentiment
import com.dotpmm.stocker.domain.nlp.StoryFilter
import com.dotpmm.stocker.domain.nlp.StoryMatch
import com.dotpmm.stocker.domain.nlp.TextUtil
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NlpTest {
    private fun stock(ticker: String, name: String, vararg aliases: String) = WatchStock(
        ticker, name, Market.India, "$ticker.NS", "NSE", aliases.toList(),
    )

    private val linker = Linker(
        listOf(
            stock("RELIANCE", "Reliance Industries Limited", "Reliance", "RIL"),
            stock("TCS", "Tata Consultancy Services"),
            stock("LT", "Larsen & Toubro", "L&T"),
            stock("ITC", "ITC"),
            stock("INFY", "Infosys"),
        ),
    )

    // ---- sentiment ----

    @Test fun positiveHeadline() =
        assertEquals(Tone.Positive, Sentiment.analyze("Reliance shares surge 5% after record quarterly profit", ""))

    @Test fun negativeHeadline() =
        assertEquals(Tone.Negative, Sentiment.analyze("Infosys shares plunge as regulator opens probe", ""))

    @Test fun neutralHeadline() =
        assertEquals(Tone.Neutral, Sentiment.analyze("HDFC Bank announces date for annual general meeting", ""))

    @Test fun marketFallSaysNothingAboutTomorrow() =
        assertEquals(Tone.Neutral, Sentiment.analyze("Sensex falls 300 points as IT stocks drag", ""))

    @Test fun negationFlips() =
        assertEquals(Tone.Positive, Sentiment.analyze("Company reports no loss in third quarter", ""))

    @Test fun allTimeHighSaysNothingAboutTomorrow() =
        assertEquals(Tone.Neutral, Sentiment.analyze("Titan stock hits all-time high", ""))

    private fun assertTone(expected: Tone, vararg titles: String) =
        titles.forEach { assertEquals(it, expected, Sentiment.analyze(it, "")) }

    @Test fun priceMovesHaveNoTone() = assertTone(
        Tone.Neutral,
        "Infosys shares plunge 4% in early trade",
        "Reliance Industries stock falls 10% in a month",
        "Reliance Industries climbs Friday, outperforms market",
        "Titan shares surge to 52-week high",
        "Should you upgrade to a new Apple TV?",
        "TCS to announce Q3 results on January 12; board to consider third interim dividend",
        "Indian stocks rebound on easing US rate hike concerns",
        "Nifty IT falls 2.7% as HCL Tech, Infosys lead sell-off",
    )

    @Test fun goodCatalysts() = assertTone(
        Tone.Positive,
        "L&T bags order worth Rs 2,500 crore from Gulf client",
        "Infosys Q2 net profit rises 12%",
        "Tata Motors narrows loss in September quarter",
        "Sun Pharma gets USFDA approval for cancer drug",
        "Brokerage raises Titan target price to Rs 4,200",
        "Titan shares fall despite strong demand",
        "Atlanta Electricals shares jump 4% on bagging order worth 296 crore",
    )

    @Test fun badCatalysts() = assertTone(
        Tone.Negative,
        "Infosys cuts revenue guidance for FY27",
        "Titan receives Rs 1.42 crore GST penalty order for FY23 in West Bengal",
        "Shares rise even as Wipro profit falls 8%",
        "Vodafone Idea net loss widens to Rs 7,000 crore",
        "Vascon Engineers loses Rs 131 crore order",
        "TCS chief financial officer resigns",
        "Infosys Q2 earnings: Net profit rises 6% to ₹7,823 crore; cuts revenue growth guidance",
    )

    @Test fun deniedRumourIsNotBadNews() =
        assertEquals(Tone.Neutral, Sentiment.analyze("Shalimar Paints denies ED raid rumours", ""))

    @Test fun recapsAreRecognised() {
        for (t in listOf(
            "Reliance Industries slips Monday, underperforms market",
            "Infosys shares plunge 4% in early trade",
            "Titan Company, JSW Steel top gainers and losers on Nifty and Sensex on Tuesday",
        )) assertTrue(t, StoryFilter.isRecap(t))
        for (t in listOf(
            "Infosys shares fall 4% after company cuts revenue guidance",
            "TCS shares slip ahead of Q3 results on January 9",
            "Infosys Q2 net profit rises 12%",
            "Titan opens new campus in Hosur",
            "Reliance ties up with ONGC, Spain's Repsol to operate Venezuela oil bloc",
        )) assertFalse(t, StoryFilter.isRecap(t))
    }

    @Test fun stockListsAreRoundups() {
        assertEquals(EventTagger.ROUNDUP, StoryFilter.recapTag("Stocks to watch today: NBCC, L&T, BEL and more in focus"))
        assertEquals(EventTagger.ROUNDUP, StoryFilter.recapTag("Six Stocks To Buy Today, Dec 22: Titan, BEL and more"))
        assertNull(StoryFilter.recapTag("Infosys to buy US healthcare firm"))
    }

    @Test fun quotePagesAreNotStories() {
        assertTrue(StoryFilter.isNotAStory("Save $180 on Apple's iPad Air"))
        assertTrue(StoryFilter.isNotAStory("Infosys Share Price - Live NSE: INFY Stock Price & Chart"))
        assertTrue(StoryFilter.isNotAStory("Half Yearly Results, Half yearly Earnings for Kiri Industries"))
        assertFalse(StoryFilter.isNotAStory("Reliance shares: RIL target price, Q3 results estimates"))
    }

    // ---- same event, different words ----

    private fun same(a: String, b: String, names: Set<String>, named: Set<String> = setOf("X")) =
        StoryMatch.score(StoryMatch.key(a, names, named), StoryMatch.key(b, names, named)) > 0.0

    private val rilWords = setOf("reliance", "industries", "ril")

    @Test fun rewordedCopiesMatch() {
        assertTrue(same("Reliance enters Venezuela oil production with ONGC, Repsol in new pact",
            "Reliance, ONGC Videsh, Repsol Sign PDVSA Deal for Venezuela Oil", rilWords))
        assertTrue(same("Infosys Q2 net profit rises 12%", "Infosys Q2 results: revenue misses estimates", setOf("infosys")))
    }

    @Test fun oneRatingCutIsOneStory() {
        val nvda = setOf("nvidia", "nvda")
        assertTrue(same("S&P downgrades Nvidia by one notch amid governance concerns", "What Nvidia's credit rating downgrade means for OpenAI", nvda))
        assertTrue(same("Nvidia's Credit Rating Cut by S&P", "Taiex drops nearly 1,400 points after Nvidia credit downgrade", nvda))
    }

    @Test fun roundedSumsMatch() {
        val lt = setOf("larsen", "toubro", "l", "t")
        assertTrue(same("L&T buys full control of JV for Rs 661.50 crore", "Larsen to own all of turbine JV in ₹662 crore move", lt))
    }

    @Test fun differentEventsDoNotMatch() {
        assertFalse(same("Reliance to consolidate Network18 stake", "Reliance signs Venezuela oil deal with Repsol", rilWords))
        assertFalse(same("Infosys Q2 results: net profit up", "Infosys Q3 results: net profit up", setOf("infosys")))
        assertFalse(same("L&T wins order worth Rs 2,500 crore in Gulf", "L&T wins order worth Rs 900 crore from Railways", setOf("l", "t")))
    }

    // ---- linking ----

    @Test fun titleMatchIsStrongest() {
        val links = linker.link("Reliance Industries Q2 profit rises 12%", "")
        assertEquals(1.0, links["RELIANCE"]!!, 0.0)
        assertFalse(links.containsKey("TCS"))
    }

    @Test fun summaryOnlyIsWeaker() {
        val links = linker.link("Markets close higher", "Gains were led by Tata Consultancy Services and others")
        assertEquals(0.6, links["TCS"]!!, 0.0)
    }

    @Test fun commonWordDoesNotLink() {
        val links = linker.link("Heavy reliance on imports hurts exporters", "")
        assertFalse(links.containsKey("RELIANCE"))
    }

    @Test fun tickerAndAmpersandAliases() {
        assertTrue(linker.link("L&T bags large orders from Gulf", "").containsKey("LT"))
        assertTrue(linker.link("INFY and TCS lead IT rally", "").containsKey("INFY"))
        assertTrue(linker.link("ITC hotels demerger update", "").containsKey("ITC"))
    }

    @Test fun namesakesDoNotLink() {
        assertTrue(linker.link("Reliance Power board approves fundraise", "").isEmpty())
        assertTrue(linker.link("Reliance Steel lifts quarterly dividend", "").isEmpty())
    }

    @Test fun linksStayInsideTheMarket() {
        assertTrue(linker.link("Infosys wins contract", "", Market.US).isEmpty())
        assertTrue(linker.link("Infosys wins contract", "", Market.India).containsKey("INFY"))
    }

    @Test fun customerIsNotTheWinner() {
        assertTrue(linker.isCounterparty("RELIANCE", "Konstelec Engineers wins work order from Reliance Industries"))
        assertTrue(linker.isCounterparty("RELIANCE", "Konstelec Engineers Receives Reliance Industries Order"))
        assertTrue(linker.isCounterparty("ITC", "How a rival undercut ITC to win tender"))
        assertFalse(linker.isCounterparty("LT", "L&T wins order from Reliance Industries"))
    }

    @Test fun noFalseLinkInsideWords() {
        assertTrue(linker.link("Switch to citcom plan", "").isEmpty())
    }

    // ---- tags and events ----

    @Test fun tags() {
        assertEquals("Rating", EventTagger.tag("Brokerage upgrades Infosys with higher target price", ""))
        assertEquals("Results", EventTagger.tag("Infosys Q2 net profit rises", ""))
        assertEquals("Dividend", EventTagger.tag("TCS announces interim dividend", ""))
        assertEquals("News", EventTagger.tag("Infosys opens new campus", ""))
    }

    private fun millis(year: Int, month: Int, day: Int): Long =
        LocalDate.of(year, month, day).atStartOfDay(ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli() + 6 * 3_600_000L

    @Test fun boardMeetingDate() {
        val e = EventExtractor.extract("XYZ board meeting on 20 November to consider Q2 results", "", millis(2026, 11, 10))
        assertNotNull(e)
        assertEquals("Board meeting", e!!.first)
        assertEquals(LocalDate.of(2026, 11, 20).toEpochDay(), e.second)
    }

    @Test fun resultsDateMonthFirst() {
        val e = EventExtractor.extract("ABC to announce Q2 results on Nov 14", "", millis(2026, 11, 10))
        assertEquals("Results", e!!.first)
        assertEquals(LocalDate.of(2026, 11, 14).toEpochDay(), e.second)
    }

    @Test fun pastResultsAreIgnored() {
        assertNull(EventExtractor.extract("ABC reported Q2 results on Nov 5", "", millis(2026, 11, 10)))
    }

    @Test fun yearRollover() {
        val e = EventExtractor.extract("ABC record date 5 January for dividend", "", millis(2026, 12, 20))
        assertEquals(LocalDate.of(2027, 1, 5).toEpochDay(), e!!.second)
    }

    // ---- text and dedupe ----

    @Test fun stripsHtmlAndEntities() {
        assertEquals("Profit & loss <up>", TextUtil.stripHtml("<p>Profit &amp; loss&nbsp;&lt;up&gt;</p>"))
    }

    @Test fun canonicalUrlDropsTracking() {
        assertEquals(
            "https://example.com/a?id=5",
            TextUtil.canonicalUrl("https://example.com/a?utm_source=x&id=5&fbclid=z#top"),
        )
    }

    private fun tok(title: String) = TextUtil.tokens(TextUtil.normalizeTitle(title))

    @Test fun syndicatedCopiesCluster() {
        val a = tok("Reliance Q2 profit rises 12% to Rs 20,000 crore")
        val b = tok("Reliance Industries Q2 profit up 12% at Rs 20,000 crore")
        assertTrue(TextUtil.similarity(a, b) > 0.0)
    }

    @Test fun differentStoriesDoNotCluster() {
        val a = tok("Reliance Q2 profit rises 12% to Rs 20,000 crore")
        val b = tok("Reliance announces new retail store expansion across southern states")
        assertEquals(0.0, TextUtil.similarity(a, b), 0.0)
    }

    @Test fun cleansCompanyNames() {
        assertEquals("Reliance Industries", Names.clean("Reliance Industries Limited"))
        assertEquals("Apple", Names.clean("Apple Inc."))
        assertEquals("Infosys", Names.clean("Infosys Ltd"))
    }
}
