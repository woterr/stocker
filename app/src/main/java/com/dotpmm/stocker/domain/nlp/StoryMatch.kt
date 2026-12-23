package com.dotpmm.stocker.domain.nlp

/**
 * Decides whether two headlines about the same company report the same event.
 *
 * Outlets reword headlines freely ("RIL signs Venezuela oil pact" / "Reliance, ONGC, Repsol in PDVSA deal"), so plain
 * word overlap misses most copies. Company names and market filler are removed, verbs are folded to one form, and what
 * is left (the parties, the amounts, the subject) has to agree.
 */
object StoryMatch {
    class Key(
        val words: Set<String>,
        val amounts: Set<String>,
        val quarters: Set<String>,
        /** An event a company has only one of at a time: a quarter's results, a rating cut, a tax order. */
        val event: String?,
        /** Companies named in the headline. */
        val named: Set<String>,
    )

    private val filler = (
        "the a an and or of for with from that this its it is are was were be been will would has have had at by to in on as " +
            "into over under amid after before says said say new may can could not but you your his her their our how why " +
            "what who which when where all out about than more most news live here heres check know key details detail " +
            "should need need investors investor shareholders should full list latest update updates today share shares " +
            "stock stocks price prices ltd limited company co corp inc group india indian nse bse rs inr rupee rupees crore " +
            "cr crores lakh million mn billion bn usd us percent per cent pc market markets exchange filing data focus vs via " +
            "january february march april june july august september october november december jan feb mar apr jun jul aug sep " +
            "oct nov dec monday tuesday wednesday thursday friday weekly week month year years " +
            "one two three top big major up s t"
        ).split(' ').toSet()

    private val folded: Map<String, String> = buildMap {
        fun fold(to: String, words: String) = words.split(' ').forEach { put(it, to) }
        fold("acquire", "acquires acquire acquired acquisition buys buy bought takes take takeover consolidate consolidates transfer transfers")
        fold("deal", "deal deals pact agreement contract contracts sign signs signed inks inked mou")
        fold("win", "wins win won bags bag bagged bagging secures secure secured receives receive received gets get awarded")
        fold("rise", "rises rise rose jumps jump jumped surges surge surged soars gains gain gained climbs climb grows grew higher")
        fold("fall", "falls fall fell drops drop dropped declines decline declined slumps slump slips slip slipped slides plunges tumbles lower")
        fold("results", "results result earnings")
        fold("approve", "approves approve approved approval nod clearance clears")
        fold("penalty", "penalty penalties fine fined")
        fold("resign", "resigns resign resigned resignation quits quit")
        fold("order", "order orders")
        fold("downgrade", "downgrade downgrades downgraded")
        fold("direct", "directly")
        fold("join", "joins join joined enters enter entered")
    }

    /** Long words that turn up in any company's news, so sharing them proves nothing. */
    private val ordinary: Set<String> = folded.values.toSet() + (
        "target profit revenue dividend quarter outlook growth record analyst rating brokerage management business " +
            "company margin demand announce report report earning global sector strong target expansion investment invest " +
            "annual consolidated financial launch project partnership approval board meeting interim decline increase"
        ).split(' ')

    private val ratingCut = Regex("\\bdowngrade[sd]?\\b|\\b(cuts?|lowers?|lowered)\\b.*\\brating|\\brating (cut|lowered)\\b")
    private val taxOrder = Regex("\\b(gst|tax)\\b.*\\b(order|penalty|demand|notice)\\b")
    private val token = Regex("[a-z]+[0-9]*|[0-9]+(?:\\.[0-9]+)?")
    private val quarter = Regex("q[1-4]")
    private val fiscalYear = Regex("fy[0-9]*|q[1-4]fy[0-9]*")
    private val quarterWithYear = Regex("\\b(q[1-4])\\s*fy\\s*'?\\d*")
    private val resultWords = Regex("\\b(results?|earnings|net profit|net loss|profit|revenue|pat)\\b")
    private val previewWords = Regex("\\b(preview|dates?|schedule|when|ahead|expect\\w*|estimates? for|to (announce|report|declare|consider)|board|what to)\\b")

    fun key(title: String, names: Set<String>, named: Set<String>): Key {
        val lower = quarterWithYear.replace(title.lowercase().replace(Regex("(?<=\\d),(?=\\d)"), ""), "$1")
        val words = HashSet<String>()
        val amounts = HashSet<String>()
        val quarters = HashSet<String>()
        for (match in token.findAll(lower)) {
            val t = match.value
            if (t in filler || t in names || fiscalYear.matches(t)) continue
            if (quarter.matches(t)) quarters.add(t)
            if (t[0].isDigit()) {
                val value = t.toDoubleOrNull() ?: continue
                // Days and years say when, not what.
                if (value > 31 && value !in 1990.0..2100.0 || '.' in t) {
                    // Outlets round: 661.5, 661.50 and 662 are the same sum.
                    val sum = if (value >= 100) Math.round(value).toString() else value.toString()
                    amounts.add(sum)
                    words.add(sum)
                    continue
                }
            }
            words.add(folded[t] ?: if (t.length > 4) t.removeSuffix("s") else t)
        }
        val event = when {
            quarters.size == 1 && resultWords.containsMatchIn(lower) ->
                quarters.first() + if (previewWords.containsMatchIn(lower)) "|preview" else "|actual"
            ratingCut.containsMatchIn(lower) -> "rating cut"
            taxOrder.containsMatchIn(lower) -> "tax order"
            else -> null
        }
        return Key(words, amounts, quarters, event, named)
    }

    /** Strength of the match from 0 (different stories) to 1. */
    fun score(a: Key, b: Key): Double {
        if (a.quarters.isNotEmpty() && b.quarters.isNotEmpty() && a.quarters.none { it in b.quarters }) return 0.0
        if (a.words.isNotEmpty() && a.words == b.words) return 1.0
        // One company reports a quarter once, however many angles the outlets take on it.
        if (a.event != null && a.event == b.event && a.named.isNotEmpty() && a.named == b.named) return 0.9
        val smaller = minOf(a.words.size, b.words.size)
        if (smaller < 2) return 0.0
        val shared = a.words.filter { it in b.words }
        val overlap = shared.size.toDouble() / smaller
        // The same sum, or two telling words such as "Venezuela" and "Repsol", identify a story even in short headlines.
        if (shared.size >= 2 && a.amounts.any { it in b.amounts && it.toDouble() >= 100 }) return maxOf(overlap, 0.5)
        if (overlap >= 0.4 && shared.count { it.length >= 6 && it !in ordinary } >= 2) return maxOf(overlap, 0.45)
        if (shared.size < 3) return 0.0
        // Two orders of different size are two orders.
        val amountsDiffer = a.amounts.isNotEmpty() && b.amounts.isNotEmpty() && a.amounts.none { it in b.amounts }
        return if (overlap >= (if (amountsDiffer) 0.75 else 0.5)) overlap else 0.0
    }
}
