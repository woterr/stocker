package com.dotpmm.stocker.domain.nlp

import com.dotpmm.stocker.domain.model.Market

/** Decides which fetched headlines are stories at all, and which only replay the trading session. */
object StoryFilter {
    private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /** Quote pages, data tables and other evergreen pages that Google News lists as if they were articles. */
    private val notAStory = rx(
        "share price\\s*[-–|]\\s*live|share price,? stock price|stock price,? (news|quote|history|and data|& chart)|" +
            "^[\\w .&'()]+ (share|stock) price( today)?$|stock price (live|today)\\b.*\\b(nse|bse)|" +
            "stock forecasts?( &.*)?$|fundamentals (&|and) ratios|market cap\\s*[-–]|outlook for the week|" +
            "(half yearly|nine monthly|quarterly|yearly) results, .*(earnings|results) for|corporate actions: latest|" +
            "^list of .* stocks|trader analysis|^form (3|4|8k|8-k|10-?[kq]|13[dfg]?|144)\\b|" +
            "bonus shares: check bonus history|\\bnews \\| |share price analysis \\d{4}|\\brecruitment\\b|^list of \\d+",
    )

    /** Consumer pages that match a company because it also sells things. */
    private val shopping = rx(
        "\\d+% off|\\$\\d+ off|off apple|\\bsave (up to )?\\$\\d|black friday|price cut, starting|last.minute deals|deal: |" +
            "\\bhow to (claim|watch|file)|\\b(claim|collect) (up to|your|part|a share|a claim)|(last|final) (day|chance) to|you can order from",
    )

    fun isNotAStory(title: String): Boolean = notAStory.containsMatchIn(title) || shopping.containsMatchIn(title)

    private val roundup = rx(
        "\\bstocks? (to (watch|buy)|picks?|radar|in (the )?news)\\b|\\bstock picks\\b|\\btop (\\d+ )?(stock )?picks\\b|\\btrade spotlight\\b|" +
            "\\bbuy, sell,? or hold\\b|\\bweekly recap\\b|\\bstocks? recommendations?\\b|\\bdividend (king|jackpot)\\b|\\btech picks\\b|" +
            "\\b(names?|reveals|bets on) .{0,12}\\d+ (\\w+ )?(stocks|picks)",
    )

    /** US stock-commentary sites. Their pieces on Indian names are auto-written about the ADR or the US session. */
    private val usCommentary = listOf(
        "marketwatch", "nasdaq", "gurufocus", "benzinga", "zacks", "motley fool", "marketbeat", "24/7 wall st",
        "simply wall st", "seeking alpha", "barchart", "trefis", "investorplace", "chartmill", "webull", "moomoo",
        "stocktwits", "tipranks", "yahoo", "thestreet", "barron", "investor's business daily", "stock titan",
    )
    private val usListing = rx("\\bADRs?\\b|\\bNYSE\\b|\\bNASDAQ\\s*:")
    private val usSession = rx(
        "\\b(US|U\\.S\\.|American) (stocks?|markets?|equities|futures|stock market|stock futures)\\b|\\bwall street\\b|" +
            "\\bdow jones\\b|\\bS&P 500\\b|\\bnasdaq\\b",
    )

    /**
     * True when a story does not belong to [market] even though a followed company was matched.
     * [inTitle] says whether the match was in the headline: a US market report that names an Indian company only
     * in its body is still US news.
     */
    fun isForeign(market: Market, title: String, publisher: String, inTitle: Boolean): Boolean {
        if (market != Market.India) return false
        val source = publisher.lowercase()
        if (usCommentary.any { source.contains(it) }) return true
        if (usListing.containsMatchIn(title)) return true
        return !inTitle && usSession.containsMatchIn(title)
    }

    private val forward = rx(
        "ahead of|board meeting|\\bto (announce|consider|report|declare|launch|invest|acquire|raise|buy|sell|hold|review|" +
            "set up|build|sign|list|watch)\\b|guidance|target price|price targets?|upcoming|tomorrow|" +
            "next (week|month|quarter)|results date|record date|in focus|set to|plans? to|trade setup",
    )
    private val companyEvents = setOf(
        "Board meeting", "Dividend", "Rating", "M&A", "Order win", "Regulatory", "Fundraise", "Block deal", "Management", "Guidance",
    )

    /** A headline that only says where the price went, with no cause and nothing scheduled. */
    fun isRecap(title: String): Boolean {
        if (!Sentiment.isBarePriceMove(title)) return false
        if (forward.containsMatchIn(title)) return false
        return EventTagger.tag(title, "") !in companyEvents
    }

    /** The tag of a story that must not count towards the outlook, or null for real news. */
    fun recapTag(title: String): String? = when {
        roundup.containsMatchIn(title) -> EventTagger.ROUNDUP
        isRecap(title) -> EventTagger.PRICE_MOVE
        else -> null
    }
}
