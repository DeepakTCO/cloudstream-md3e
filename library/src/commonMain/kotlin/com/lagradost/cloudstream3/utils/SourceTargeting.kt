package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.InternalAPI
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Optional hook attached to a link-extraction coroutine so [loadExtractor] can
 * prioritize user-selected top sources ahead of other extractors and record
 * learned extractor/host -> source mappings.
 */
@InternalAPI
interface SourceTargetHook {
    /**
     * Returns `0..2` when the extractor call matches one of the top-3 prioritized sources
     * for the active extension, or `-1` otherwise.
     */
    fun matchTopPriority(extractorName: String, inputUrl: String, mainUrl: String): Int

    /** Called immediately before a top-3 extractor starts running. */
    fun onExtractorStart(inputUrl: String, extractorName: String, priorityIndex: Int)

    /** Called whenever an extractor emits an [ExtractorLink]. */
    fun onExtractorLink(inputUrl: String, extractorName: String, link: ExtractorLink)

    /** Called when a top-3 extractor finishes (normally or with error). */
    fun onExtractorFinish(
        inputUrl: String,
        extractorName: String,
        priorityIndex: Int,
        emittedCount: Int,
    )

    /**
     * Called before running a non-top-3 extractor. May briefly suspend so top-3
     * extractors finish first without starvation. Must always return safely.
     */
    suspend fun awaitPriorityGate()
}

@InternalAPI
class SourceTargetContext(
    val apiName: String,
    val hook: SourceTargetHook,
) : AbstractCoroutineContextElement(SourceTargetContext) {
    @InternalAPI
    companion object Key : CoroutineContext.Key<SourceTargetContext>
}
