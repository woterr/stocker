package com.dotpmm.stocker.domain.nlp

import com.dotpmm.stocker.domain.model.Market
import com.dotpmm.stocker.domain.model.Tone
import com.dotpmm.stocker.domain.model.WatchStock
import kotlin.math.exp
import kotlin.math.max

/** Matches a story to watchlist companies by name, alias or ticker. Title match is strongest. */
class Linker(stocks: List<WatchStock>) {
    private class Entry(
        val ticker: String,
        val market: Market,
        val names: List<Regex>,
        val tickerRegex: Regex?,
        /** First word of the name, when it identifies the company by itself ("Titan", not "Tata"). */
        val loose: Regex?,
        /** Lowercase words of the name and aliases; they say who, not what, so duplicate matching ignores them. */
        val words: Set<String>,
        val counterparty: Regex,
    )

    private val entries: List<Entry> = stocks.map { stock ->
        val aliases = (listOf(Names.clean(stock.name)) + stock.aliases).map { it.trim() }.filter { it.length >= 3 }.distinct()
        // Multi-word names match any case. Single words ("Reliance", "Titan") must be capitalised or upper-case,
        // so "heavy reliance on exports" does not link to Reliance Industries.
        val names = aliases.map { if (it.contains(' ')) boundary(it, ignoreCase = true) else singleWord(it) }
        val first = Names.clean(stock.name).substringBefore(' ')
        val loose = if (first.length >= 4 && first.lowercase() !in SHARED_FIRST_WORDS) singleWord(first) else null
        val anyName = (aliases + listOfNotNull(first.takeIf { loose != null })).distinct().joinToString("|") { Regex.escape(it) }
        val tickerRegex = if (stock.ticker.length >= 3) boundary(stock.ticker, ignoreCase = false) else null
        Entry(
            ticker = stock.ticker,
            market = stock.market,
            names = names,
            tickerRegex = tickerRegex,
            loose = loose,
            words = (aliases + stock.ticker).flatMap { it.lowercase().split(NON_WORD) }.filter { it.isNotEmpty() }.toSet(),
            counterparty = Regex(
                "\\b(order|contract|project|deal|tender)s?\\b.*\\bfrom\\s+(?:the\\s+)?(?:$anyName)|" +
                    "\\w\\s+(wins?|bags?|secures?|receives?|gets?|beats?|undercuts?|outbids?|outpaces?|overtakes?)\\s+(?:$anyName)\\b",
                RegexOption.IGNORE_CASE,
            ),
        )
    }
    private val byTicker = entries.associateBy { it.ticker }

    private fun singleWord(text: String): Regex {
        val body = Regex.escape(text) + "|" + Regex.escape(text.uppercase())
        // "Reliance Power" and "SBI Life" are different companies from "Reliance" and "SBI".
        val others = NAMESAKES[text.lowercase()]?.let { "(?!\\s+(?i:$it)\\b)" }.orEmpty()
        return Regex("(?<![\\p{L}\\p{N}])(?:$body)(?![\\p{L}\\p{N}])$others")
    }

    private fun boundary(text: String, ignoreCase: Boolean): Regex {
        val pattern = "(?<![\\p{L}\\p{N}])" + Regex.escape(text) + "(?![\\p{L}\\p{N}])"
        return if (ignoreCase) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)
    }

    /**
     * ticker -> strength (1.0 title match, 0.6 summary-only match). When [market] is given, only companies listed
     * there are considered, so a US feed can never file a story under an Indian stock.
     */
    fun link(title: String, summary: String, market: Market? = null): Map<String, Double> {
        val out = HashMap<String, Double>()
        for (entry in entries) {
            if (market != null && entry.market != market) continue
            val inTitle = entry.names.any { it.containsMatchIn(title) } || entry.tickerRegex?.containsMatchIn(title) == true
            if (inTitle) {
                out[entry.ticker] = 1.0
                continue
            }
            val inSummary = summary.isNotEmpty() &&
                (entry.names.any { it.containsMatchIn(summary) } || entry.tickerRegex?.containsMatchIn(summary) == true)
            if (inSummary) out[entry.ticker] = 0.6
        }
        return out
    }

    /** Weaker test for results of a company's own query: the headline has the distinctive first word of its name. */
    fun mentions(ticker: String, title: String): Boolean = byTicker[ticker]?.loose?.containsMatchIn(title) == true

    /** True when the company is the customer or the beaten rival ("X wins order from Reliance"): the news is about X. */
    fun isCounterparty(ticker: String, title: String): Boolean = byTicker[ticker]?.counterparty?.containsMatchIn(title) == true

    fun nameWords(tickers: Set<String>): Set<String> = tickers.flatMap { byTicker[it]?.words.orEmpty() }.toSet()

    private companion object {
        val NON_WORD = Regex("[^a-z0-9]+")

        /** First words shared by several listed companies, or too ordinary to identify one. */
        val SHARED_FIRST_WORDS = setOf(
            "tata", "adani", "bajaj", "hdfc", "icici", "kotak", "axis", "birla", "aditya", "mahindra", "godrej", "jindal", "indian", "india",
            "bharat", "hindustan", "national", "state", "bank", "power", "coal", "asian", "general", "american", "united",
            "union", "central", "punjab", "canara", "life", "steel", "max", "apollo", "hero", "motherson", "shree", "shriram",
            "torrent", "varun", "avenue", "global", "international", "first", "south", "north", "west", "east", "oracle",
        )

        /** Words that turn a one-word alias into some other company. */
        val NAMESAKES = mapOf(
            "reliance" to "power|infra|infrastructure|communications|steel|capital|home|naval|global|defence|worldwide",
            "titan" to "international|machinery|pharmaceuticals|minerals|acquisition|australia|mining|america|submersible|cement|biotech",
            "sbi" to "life|cards?|mutual|securities|funds?|mf|caps|general|research",
            "airtel" to "africa|payments",
            "trent" to "bridge|alexander|university|reznor",
            "britannia" to "building|hotels?",
            "eternal" to "sunshine|flame|life",
            "apple" to "hospitality|valley|bank|orchards?",
        )
    }
}

object Credibility {
    private val high = listOf(
        "economic times", "mint", "livemint", "business standard", "businessline", "hindu businessline", "moneycontrol",
        "cnbc", "reuters", "bloomberg", "financial express", "ndtv profit", "sebi", "rbi", "nse", "bse",
        "the hindu", "wall street journal", "financial times", "marketwatch", "barron", "associated press",
        "press trust of india", "pti", "ani", "bq prime", "business today", "forbes india", "the economic times",
    )
    private val medium = listOf(
        "times of india", "hindustan times", "india today", "zee business", "news18", "indian express",
        "firstpost", "deccan herald", "the print", "scroll", "outlook", "ndtv", "investing.com", "yahoo",
        "seeking alpha", "benzinga", "pulse", "tipranks", "stocktwits",
    )

    fun forPublisher(name: String): Double {
        val n = name.lowercase()
        if (high.any { n.contains(it) }) return 0.9
        if (medium.any { n.contains(it) }) return 0.7
        return 0.5
    }
}

object Impact {
    /** Credibility x match strength x recency, with negative stories weighted up. */
    fun score(credibility: Double, strength: Double, publishedAt: Long, now: Long, tone: Tone, extraSources: Int): Double {
        val ageHours = max(0.0, (now - publishedAt) / 3_600_000.0)
        val recency = 0.05 + exp(-ageHours / 30.0)
        val toneWeight = if (tone == Tone.Negative) 1.2 else 1.0
        val confirmation = 1.0 + 0.15 * extraSources.coerceAtMost(4)
        return credibility * strength * recency * toneWeight * confirmation
    }
}
