package com.dotpmm.stocker.data

import com.dotpmm.stocker.data.db.StockerDb
import com.dotpmm.stocker.data.net.RawItem
import com.dotpmm.stocker.domain.model.Article
import com.dotpmm.stocker.domain.model.Market
import com.dotpmm.stocker.domain.model.Tone
import com.dotpmm.stocker.domain.model.WatchStock
import com.dotpmm.stocker.domain.nlp.EventExtractor
import com.dotpmm.stocker.domain.nlp.EventTagger
import com.dotpmm.stocker.domain.nlp.Linker
import com.dotpmm.stocker.domain.nlp.Sentiment
import com.dotpmm.stocker.domain.nlp.StoryFilter
import com.dotpmm.stocker.domain.nlp.StoryMatch
import com.dotpmm.stocker.domain.nlp.TextUtil

/** A fetched item with the context needed to ingest it. */
data class Candidate(
    val raw: RawItem,
    val sourceName: String,
    val credibility: Double,
    /** Ticker whose per-company query returned this item, if any. */
    val owner: String?,
    /** Market the feed or query covers. Stories are only filed under companies listed there. */
    val market: Market,
)

/**
 * The rule-based pipeline: normalise, link to companies, tag, score tone, cluster duplicates, store.
 * No AI is involved anywhere in this class.
 */
class Ingest(private val db: StockerDb) {
    private class Known(val cluster: String, val key: StoryMatch.Key, val publishedAt: Long)

    // Long enough to bridge a weekend, when the same Friday story is still being re-reported on Monday.
    private val dedupeWindowMs = 72L * 3_600_000L
    private val maxAgeMs = 14L * 24L * 3_600_000L

    /** Returns the number of new articles stored. */
    fun process(candidates: List<Candidate>, stocks: List<WatchStock>, now: Long): Int {
        if (candidates.isEmpty() || stocks.isEmpty()) return 0
        val linker = Linker(stocks)
        // Grouped by company: only stories about the same company can be the same story.
        val known = HashMap<String, ArrayList<Known>>()
        fun remember(tickers: Set<String>, k: Known) = tickers.forEach { known.getOrPut(it) { ArrayList() }.add(k) }
        for ((_, rows) in db.recentForDedupe(now - maxAgeMs - dedupeWindowMs).groupBy { it.id }) {
            val tickers = rows.map { it.ticker }.toSet()
            val named = rows.filter { it.strength >= 1.0 }.map { it.ticker }.toSet()
            val k = rows[0]
            remember(tickers, Known(k.cluster, StoryMatch.key(k.title, linker.nameWords(tickers), named), k.publishedAt))
        }
        var added = 0
        db.inTransaction {
            for (c in candidates.sortedBy { it.raw.publishedAt }) {
                val published = minOf(c.raw.publishedAt, now + 3_600_000L)
                if (now - published > maxAgeMs) continue

                val title = cleanTitle(TextUtil.stripHtml(c.raw.title), c.sourceName, c.raw.source)
                if (title.length < 15 || StoryFilter.isNotAStory(title)) continue
                val summary = cleanSummary(TextUtil.stripHtml(c.raw.summaryHtml), title)
                val links = HashMap(linker.link(title, summary, c.market))
                // Google pads a company query with unrelated results, so the company must at least be mentioned.
                if (c.owner != null && c.owner !in links && linker.mentions(c.owner, title)) links[c.owner] = 0.5
                links.entries.removeAll { StoryFilter.isForeign(c.market, title, c.sourceName, inTitle = it.value != SUMMARY_ONLY) }
                if (links.isEmpty()) continue

                val id = TextUtil.hash(TextUtil.canonicalUrl(c.raw.link))
                if (db.hasArticle(id)) {
                    for ((ticker, strength) in links) db.upsertLink(id, ticker, strength)
                    continue
                }

                val named = links.filterValues { it >= 1.0 }.keys.toSet()
                val key = StoryMatch.key(title, linker.nameWords(links.keys), named)
                val recapTag = StoryFilter.recapTag(title)
                var cluster = id
                var best = 0.0
                for (ticker in links.keys) {
                    for (k in known[ticker].orEmpty()) {
                        if (kotlin.math.abs(k.publishedAt - published) > dedupeWindowMs) continue
                        val score = StoryMatch.score(key, k.key)
                        if (score > best) {
                            best = score
                            cluster = k.cluster
                        }
                    }
                }
                // "X wins order from Reliance" is good news for X, not for Reliance.
                val aboutOthers = links.keys.all { linker.isCounterparty(it, title) }

                val article = Article(
                    id = id,
                    title = title,
                    summary = summary,
                    url = c.raw.link,
                    source = c.sourceName,
                    publishedAt = published,
                    tag = recapTag ?: EventTagger.tag(title, summary),
                    tone = if (recapTag != null || aboutOthers) Tone.Neutral else Sentiment.analyze(title, summary),
                    credibility = c.credibility,
                    cluster = cluster,
                )
                db.insertArticle(article, now)
                remember(links.keys.toSet(), Known(cluster, key, published))
                for ((ticker, strength) in links) {
                    db.upsertLink(id, ticker, strength)
                }
                val event = EventExtractor.extract(title, summary, published)
                if (event != null) {
                    // Attach the event to the strongest-linked company only.
                    val ticker = links.maxByOrNull { it.value }!!.key
                    db.upsertEvent(
                        id = TextUtil.hash("$ticker|${event.first}|${event.second}"),
                        ticker = ticker,
                        epochDay = event.second,
                        label = event.first,
                        articleId = id,
                    )
                }
                added++
            }
        }
        return added
    }

    /** Google News titles end with " - Publisher"; remove it so headlines match across outlets. */
    private fun cleanTitle(title: String, sourceName: String, rawSource: String?): String {
        var out = title
        for (suffix in listOfNotNull(rawSource, sourceName)) {
            for (separator in listOf(" - ", " | ", " – ", " — ")) {
                if (out.endsWith(separator + suffix, ignoreCase = true)) {
                    out = out.dropLast(separator.length + suffix.length).trim()
                }
            }
        }
        return out
    }

    /** Feeds often repeat the headline as the description; drop that. Cap length for storage. */
    private fun cleanSummary(summary: String, title: String): String {
        if (summary.isEmpty()) return ""
        val s = TextUtil.normalizeTitle(summary)
        val t = TextUtil.normalizeTitle(title)
        if (s.startsWith(t) && s.length < t.length + 40) return ""
        return if (summary.length > 700) summary.take(700).trimEnd() + "…" else summary
    }

    private companion object {
        /** Strength [Linker] gives a company that is named only in the summary. */
        const val SUMMARY_ONLY = 0.6
    }
}
