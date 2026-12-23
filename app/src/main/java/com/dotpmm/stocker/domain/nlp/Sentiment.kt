package com.dotpmm.stocker.domain.nlp

import com.dotpmm.stocker.domain.model.Tone

/**
 * Rule-based outlook of a story (no AI): is this something that should help or hurt the company from here on?
 *
 * What the share price already did is deliberately worth nothing. "Shares slump 5%" is yesterday's news, while
 * "profit slumps 5%", "wins order" and "regulator opens probe" are reasons for the next move. So a direction word
 * only counts when the thing that moved is a business metric. It can be wrong; the UI shows a tone, not advice.
 */
object Sentiment {
    private fun words(text: String): Set<String> = text.split(' ', '\n').filter { it.isNotBlank() }.toSet()

    private val up = words(
        "rise rises rose rising jump jumps jumped surge surges surged surging soar soars soared grow grows grew growing " +
            "climb climbs climbed gain gains gained increase increases increased improve improves improved up higher " +
            "double doubles doubled triple triples tripled strong stronger robust healthy record raise raises raised " +
            "hike hikes hiked lift lifts lifted boost boosts boosted beat beats tops topped exceeds exceeded " +
            "accelerates recover recovers recovered rebound rebounds rebounded widen widens widened zooms zoomed " +
            "rally rallies rallied expands expanded advances advanced",
    )
    private val down = words(
        "fall falls fell falling drop drops dropped decline declines declined slump slumps slumped plunge plunges " +
            "plunged slip slips slipped slide slides slid sliding tumble tumbles tumbled down lower lowers lowered cut " +
            "cuts cutting weak weaker weakens shrink shrinks shrank contracted miss misses missed narrow narrows " +
            "narrowed halves halved erodes sink sinks sank dip dips dipped slow slows slowed reduce reduces reduced " +
            "trim trims trimmed softens tanks tanked sheds shed crash crashes crashed skids cracks eases eased",
    )

    /** Direction words that describe a trading move when no business metric is attached to them. */
    private val movement = (up + down) - words(
        "strong stronger robust healthy record raise raises raised hike hikes hiked lift lifts lifted boost boosts " +
            "boosted beat beats tops topped exceeds exceeded cut cuts cutting reduce reduces reduced trim trims " +
            "trimmed miss misses missed weak weaker lower lowers lowered higher expands expanded double doubles " +
            "doubled triple triples tripled narrow narrows narrowed widen widens widened slow slows slowed advanced",
    )

    /** More of these is good for the company. */
    private val goodMetrics = words(
        "profit profits pat revenue revenues sales income margin margins ebitda earnings orderbook demand guidance " +
            "outlook forecast volumes volume dispatches deliveries dividend target targets rating growth nii deposits " +
            "production output estimates estimate expectations eps topline bottomline arpu marketshare bookings exports",
    )

    /** More of these is bad for the company. */
    private val badMetrics = words(
        "loss losses debt npa npas cost costs expenses provisions slippages attrition delinquencies tariff tariffs",
    )

    private val priceSubjects = words("share shares stock stocks scrip nifty sensex index indices market markets nasdaq dow")

    private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private const val WIN = "\\b(wins?|won|bags?|bagged|bagging|secures?|secured|receives?|gets?|awarded|lands?)\\b"
    private const val WORK = "\\b(orders?|contracts?|deals?|projects?|tender|mandate)\\b"

    private val positiveEvents: List<Pair<Regex, Int>> = listOf(
        rx("$WIN.{0,60}$WORK") to 2,
        rx("\\b(gets?|receives?|secures?|wins?|grants?|granted|obtains?)\\b.{0,40}\\b(approval|nod|clearance|licen[cs]e)\\b") to 2,
        rx("\\b(us ?fda|fda|cci|sebi|rbi|government|govt|cabinet|nclt)\\b.{0,25}\\b(approves?|clears?|approval|nod)\\b") to 2,
        rx("\\b(upgrades|upgraded)\\b|\\b(rating|broker\\w*|analyst) upgrade\\b|\\bupgrade to (buy|outperform|overweight|add)\\b") to 2,
        rx("\\b(raises?|raised|hikes?|hiked|lifts?|lifted|increases?)\\b.{0,40}\\b(guidance|outlook|forecast)\\b") to 2,
        rx("\\b(maintains?|retains?|reaffirms?|reiterates?)\\b.{0,40}\\b(guidance|growth target|outlook|forecast)\\b") to 1,
        rx("\\b(maintains?|reiterates?|initiates?|retains?|assigns?)\\b.{0,40}\\b(buy|outperform|overweight|accumulate)\\b") to 1,
        rx("\\bupside\\b") to 1,
        rx("\\b(approves?|announces?|declares?|to consider|launches)\\b.{0,40}\\b(buy-?back|bonus (issue|shares?)|special dividend)\\b") to 1,
        rx("\\b(swings?|returns?|turns?) to (a )?(net )?profit|\\bturnaround\\b|\\bturns? profitable|\\bdebt.free\\b") to 2,
        rx("\\b(signs?|signed|inks?|inked)\\b.{0,60}\\b(deal|pact|agreement|contract|mou|partnership)\\b|\\bpartners? with\\b") to 1,
        rx("\\b(commissions|commences|to invest|to expand|new plant|adds? capacity|capacity expansion|expansion)\\b") to 1,
        rx("\\b(gst|duty|tax) cut\\b|\\bcuts? (repo|interest rates?|gst|import duty)\\b") to 1,
        rx("\\bclean chit\\b|\\b(quash|annul)(s|es|ed)\\b|\\bgets? relief\\b") to 3,
        rx("\\bno (net )?loss\\b") to 1,
    )

    private val negativeEvents: List<Pair<Regex, Int>> = listOf(
        rx("\\b(fraud|scam|insolvency|bankruptcy|embezzle\\w*|money laundering|short.?seller|data breach|cyber ?attack)\\b") to 2,
        rx("\\b(probes?|raids?|raided|investigat(es?|ion|ing)|show.?cause|bans?|banned|bars|barred|antitrust)\\b") to 2,
        rx("\\bdefault(s|ed)? on\\b|\\b(loan|debt|payment) default") to 2,
        rx("\\bdowngrade[sd]?\\b") to 2,
        rx("\\b(cuts?|lowers?|lowered|trims?|trimmed|slash(es|ed)|reduces?|withdraws?)\\b.{0,40}\\b(guidance|outlook|forecast)\\b") to 2,
        rx("\\b(penalty|penalties|fined|lawsuit|sues|sued|(tax|gst|duty) (demand|notice|order))\\b") to 2,
        rx("\\b(resigns?|resigned|resignation|quits|steps? down)\\b") to 1,
        rx("\\b(recalls|recalled|product recall|strike|layoffs?|lays off|job cuts|shutdown|halts?|halted|suspends?|suspended|delays?|delayed)\\b") to 1,
        rx("\\b(loses?|lost)\\b.{0,50}\\b(orders?|contract|deal|client|licen[cs]e)\\b") to 3,
        rx("\\b(cancel(s|led|lation)?|terminat(es?|ed|ion)|scraps?|scrapped)\\b.{0,50}$WORK|$WORK.{0,20}\\b(cancelled|terminated|scrapped)\\b") to 3,
        rx("\\b(maintains?|reiterates?|initiates?|retains?|assigns?)\\b.{0,40}\\b(sell|underperform|underweight)\\b") to 1,
        rx("\\bdownside\\b|\\bheadwinds?\\b|\\bshortfall\\b|\\btough (q[1-4]|quarter|year)\\b|\\bdisappoint\\w*|\\bslowdown\\b") to 1,
        rx("\\b(warns|profit warning|fails? to)\\b") to 1,
        rx("\\bpromoters?\\b.{0,30}\\b(sells?|sold|offloads?|pledges?|trims?)\\b|\\bstake sale\\b") to 1,
        rx("\\b(swings?|slips?|turns?) (in)?to (a )?(net )?loss|\\b(reports?|posts?|posted|reported) (an? )?((net|quarterly|operating|consolidated) )*loss\\b") to 2,
        rx("\\b(hikes?|raises?) (repo|interest rates?|gst|import duty)\\b") to 1,
    )

    /** A denied or dismissed accusation is not bad news. */
    private val denial = rx("\\b(den(y|ies|ied)|refutes?|dismisses|rejects? (reports?|claims?)|clarifies)\\b")

    /** Tax or penalty "orders" are not order wins. */
    private val legalOrder = rx("\\b(tax|gst|penalty|demand|court|tribunal|assessment|adjudication|duty)\\b.{0,20}\\borders?\\b")

    private val tradingPhrases = rx(
        "52.week (high|low)|(all.time|record|lifetime|multi.year) (high|low)|(upper|lower) circuit|" +
            "(out|under)performs? (the )?(market|competitors|sector|index|peers)|gainers|losers|market wrap|closing bell|" +
            "market (highlights|closing)|\\bends? (flat|higher|lower|in (the )?(red|green))|sell.?off|share price today|" +
            "\\b(weekly|daily) recap|trades? (flat|higher|lower)|opens? (flat|higher|lower)|volatile|mayhem|\\bdrag\\b|moving average",
    )

    // Commas split only before a space, so "8,000" stays whole.
    private val clauseBreak = rx(
        ",\\s|[;:|!?()—–]|\\s-\\s|\\b(as|after|on|but|despite|amid|while|following|and|since|with|even though|though|because|due to|led by|ahead of|before)\\b",
    )
    private val tokenBreak = Regex("[^a-z0-9.%]+")

    private data class Reading(val score: Int, val tradingMove: Boolean)

    private fun read(text: String): Reading {
        if (text.isBlank()) return Reading(0, false)
        val lower = text.lowercase()
            .replace("market share", "marketshare").replace("order book", "orderbook")
            .replace(Regex("(all.time|record|lifetime) (high|low)"), "tradingextreme")
        var score = 0
        var tradingMove = tradingPhrases.containsMatchIn(text)
        for (clause in lower.split(clauseBreak)) {
            val tokens = clause.split(tokenBreak).filter { it.isNotEmpty() }
            val usedMetrics = HashSet<Int>()
            for (i in tokens.indices) {
                // "Ties up with" and "claim up to $95" are not moves; "up 12%" is.
                if ((tokens[i] == "up" || tokens[i] == "down") && tokens.getOrNull(i + 1)?.first()?.isDigit() != true) continue
                val direction = if (tokens[i] in up) 1 else if (tokens[i] in down) -1 else continue
                val subject = nearestSubject(tokens, i)
                when {
                    subject != null && tokens[subject] !in priceSubjects -> if (usedMetrics.add(subject)) {
                        score += if (tokens[subject] in goodMetrics) direction else -direction
                    }
                    subject != null || tokens[i] in movement -> tradingMove = true
                }
            }
        }
        val legal = legalOrder.containsMatchIn(lower)
        for ((index, rule) in positiveEvents.withIndex()) {
            if (index == 0 && legal) continue
            if (rule.first.containsMatchIn(lower)) score += rule.second
        }
        if (!denial.containsMatchIn(lower)) {
            for ((regex, weight) in negativeEvents) if (regex.containsMatchIn(lower)) score -= weight
        }
        return Reading(score.coerceIn(-6, 6), tradingMove)
    }

    /** Index of the metric or price word closest to the direction word at [i]; the earlier one wins a tie. */
    private fun nearestSubject(tokens: List<String>, i: Int): Int? {
        for (distance in 1..5) {
            for (j in intArrayOf(i - distance, i + distance)) {
                val token = tokens.getOrNull(j) ?: continue
                if (token in goodMetrics || token in badMetrics || token in priceSubjects) return j
            }
        }
        return null
    }

    fun analyze(title: String, summary: String): Tone {
        val score = 2 * read(title).score + read(summary).score
        return when {
            score >= 2 -> Tone.Positive
            score <= -2 -> Tone.Negative
            else -> Tone.Neutral
        }
    }

    /** True when the headline reports a trading move and gives no business reason for it. */
    fun isBarePriceMove(title: String): Boolean = read(title).let { it.tradingMove && it.score == 0 }
}
