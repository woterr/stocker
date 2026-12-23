package com.dotpmm.stocker.data

import com.dotpmm.stocker.data.db.LinkedArticle
import com.dotpmm.stocker.domain.model.Market
import com.dotpmm.stocker.domain.model.NewsItem
import com.dotpmm.stocker.domain.model.Tone
import com.dotpmm.stocker.domain.model.ToneCounts
import com.dotpmm.stocker.domain.nlp.Impact
import java.time.Instant
import java.time.ZoneId

/** Turns stored articles into the stories the UI shows: one entry per event, however many outlets ran it. */
object Stories {
    private val india: ZoneId = ZoneId.of("Asia/Kolkata")
    private val newYork: ZoneId = ZoneId.of("America/New_York")

    /**
     * Price-move reports and stock lists fold into one entry each per company per day, whatever the outlets called them.
     * With [cluster] off every other article stands alone.
     */
    fun collapse(rows: List<LinkedArticle>, now: Long, markets: Map<String, Market>, cluster: Boolean = true): List<NewsItem> {
        val byArticle = LinkedHashMap<String, MutableList<LinkedArticle>>()
        for (r in rows) byArticle.getOrPut(r.article.id) { ArrayList() }.add(r)
        val groups = LinkedHashMap<String, MutableList<List<LinkedArticle>>>()
        for (links in byArticle.values) {
            val a = links[0].article
            val key = when {
                a.isRecap -> {
                    val main = links.maxWith(compareBy<LinkedArticle> { it.strength }.thenByDescending { it.ticker }).ticker
                    val zone = if (markets[main] == Market.US) newYork else india
                    "${a.tag}|$main|${Instant.ofEpochMilli(a.publishedAt).atZone(zone).toLocalDate()}"
                }
                cluster -> a.cluster
                else -> a.id
            }
            groups.getOrPut(key) { ArrayList() }.add(links)
        }
        return groups.values.map { group ->
            val tone = groupTone(group.map { it[0].article.tone })
            // Lead with a headline that carries the agreed tone, so the marker always matches the words next to it.
            val rep = group.maxWith(
                compareBy<List<LinkedArticle>>(
                    { it[0].article.tone == tone }, { it[0].article.credibility }, { it[0].article.publishedAt },
                ),
            )
            val a = rep[0].article.copy(tone = tone)
            val sources = group.map { it[0].article.source }.distinct().filter { it != a.source }
            val tickers = group.flatMap { g -> g.map { it.ticker } }.distinct()
            val impact = Impact.score(a.credibility, rep.maxOf { it.strength }, a.publishedAt, now, a.tone, sources.size)
            NewsItem(
                article = a,
                tickers = tickers,
                extraSources = sources,
                impact = if (a.isRecap) impact * 0.2 else impact,
                markets = tickers.mapNotNull { markets[it] }.toSet(),
            )
        }.sortedByDescending { it.article.publishedAt }
    }

    /** The outlets vote: one excited headline among ten factual ones does not make a story good news. */
    private fun groupTone(tones: List<Tone>): Tone {
        val net = tones.count { it == Tone.Positive } - tones.count { it == Tone.Negative }
        return when {
            net > 0 && net * 3 >= tones.size -> Tone.Positive
            net < 0 && -net * 3 >= tones.size -> Tone.Negative
            else -> Tone.Neutral
        }
    }

    /** Each story counts once. Reports of past price moves say nothing about what comes next, so they are left out. */
    fun toneCounts(items: List<NewsItem>, sinceMs: Long): ToneCounts {
        val counted = items.filter { it.article.publishedAt >= sinceMs && !it.article.isRecap }
        return ToneCounts(
            positive = counted.count { it.article.tone == Tone.Positive },
            neutral = counted.count { it.article.tone == Tone.Neutral },
            negative = counted.count { it.article.tone == Tone.Negative },
        )
    }
}
