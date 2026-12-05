package com.futo.platformplayer.api.media.structures

import com.futo.platformplayer.api.media.models.contents.IPlatformContent
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

/**
 * A PlatformContent MultiPager that orders the results of a page based on the datetime of a content item,
 * interleaving channels fairly when items share the same relative time bucket or lack a datetime.
 */
class MultiChronoContentPager : MultiPager<IPlatformContent> {
    private var _pickCounter = 0
    private val _lastPickedByAuthor = HashMap<String, Int>()

    constructor(pagers : Array<IPager<IPlatformContent>>, allowFailure: Boolean = false, pageSize: Int = 9) : super(pagers.map { it }.toList(), allowFailure, pageSize) {}
    constructor(pagers : List<IPager<IPlatformContent>>, allowFailure: Boolean = false, pageSize: Int = 9) : super(pagers, allowFailure, pageSize) {}

    @Synchronized
    override fun selectItemIndex(options: Array<SelectionOption<IPlatformContent>>): Int {
        if (options.isEmpty()) return -1
        val now = OffsetDateTime.now()
        var bestIndex = 0
        var bestBucket = timeBucket(options[0].item?.datetime, now)
        var bestLastPicked = lastPickedOrder(options[0].item, 0)

        for (i in 1 until options.size) {
            val cur = options[i].item ?: continue
            val curBucket = timeBucket(cur.datetime, now)
            val curLastPicked = lastPickedOrder(cur, i)

            if (curBucket > bestBucket || (curBucket == bestBucket && curLastPicked < bestLastPicked)) {
                bestIndex = i
                bestBucket = curBucket
                bestLastPicked = curLastPicked
            }
        }

        val chosen = options[bestIndex].item
        if (chosen != null) {
            _lastPickedByAuthor[authorKey(chosen, bestIndex)] = ++_pickCounter
        }
        return bestIndex
    }

    private fun authorKey(item: IPlatformContent, fallbackIndex: Int): String {
        val url = item.author.url
        if (url.isNotBlank()) return url
        val name = item.author.name
        if (name.isNotBlank()) return name
        return "#$fallbackIndex"
    }

    private fun lastPickedOrder(item: IPlatformContent?, fallbackIndex: Int): Int {
        if (item == null) return Int.MAX_VALUE
        return _lastPickedByAuthor[authorKey(item, fallbackIndex)] ?: 0
    }

    companion object {
        internal fun timeBucket(datetime: OffsetDateTime?, now: OffsetDateTime): Long {
            if (datetime == null || datetime == OffsetDateTime.MIN) return Long.MIN_VALUE
            val epoch = datetime.toEpochSecond()
            val ageSec = ChronoUnit.SECONDS.between(datetime, now)
            return when {
                ageSec < 3600L -> epoch / 60L
                ageSec < 86400L -> epoch / 3600L * 60L
                ageSec < 7L * 86400L -> epoch / 86400L * 1440L
                ageSec < 30L * 86400L -> epoch / (7L * 86400L) * (7L * 1440L)
                else -> epoch / (30L * 86400L) * (30L * 1440L)
            }
        }
    }
}