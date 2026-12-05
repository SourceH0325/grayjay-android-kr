package com.futo.platformplayer.api.media.structures

import com.futo.platformplayer.api.media.models.contents.IPlatformContent
import kotlinx.coroutines.runBlocking
import java.time.OffsetDateTime


/**
 * A Content AsyncMultiPager that returns results based on a specified distribution
 * Unlike its non-async counterpart, this one uses parallel nextPage requests
 */
class MultiChronoContentParallelPager : MultiParallelPager<IPlatformContent> {
    private var _pickCounter = 0
    private val _lastPickedByAuthor = HashMap<String, Int>()

    constructor(pagers: List<IPager<IPlatformContent>>) : super(pagers)

    @Synchronized
    override fun selectItemIndex(options: Array<SelectionOption<IPlatformContent>>): Int {
        if (options.isEmpty()) return -1
        val now = OffsetDateTime.now()
        val allResults = runBlocking { options.map { Pair(it, it.item?.await()) } }

        var bestIndex = 0
        var bestBucket = MultiChronoContentPager.timeBucket(allResults[0].second?.datetime, now)
        var bestLastPicked = lastPickedOrder(allResults[0].second, 0)

        for (i in 1 until allResults.size) {
            val cur = allResults[i].second ?: continue
            val curBucket = MultiChronoContentPager.timeBucket(cur.datetime, now)
            val curLastPicked = lastPickedOrder(cur, i)
            if (curBucket > bestBucket || (curBucket == bestBucket && curLastPicked < bestLastPicked)) {
                bestIndex = i
                bestBucket = curBucket
                bestLastPicked = curLastPicked
            }
        }

        val chosen = allResults[bestIndex].second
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
}