package dev.player.tv.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.media.tv.TvContract.WatchNextPrograms
import android.net.Uri
import android.util.Log

/**
 * Continue Watching on the TV's own home screen: the system's Watch Next list, which the home
 * screen shows in its "Continue watching" row. Each card is one of ours (a show or a film), kept
 * in step with the app's Continue Watching; selecting it starts the player straight away.
 */
object WatchNext {
    /** One card for the home screen. */
    data class Card(
        /** Our card's identity (the show or film), so the same card is updated, not added again. */
        val id: String,
        val title: String,
        /** The episode's name, for a show. */
        val episodeTitle: String?,
        val episode: EpisodeNumber?,
        /** Resume this one, or start the next episode. */
        val isNext: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val watchedAt: Long,
        val pictureUrl: String?,
        /** What selecting the card opens, written out ([Intent.toUri]) so cards compare by value. */
        val intentUri: String,
    )

    private val columns = arrayOf(WatchNextPrograms._ID, WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID)

    /**
     * Makes the home screen's list match [cards]: changed cards are updated, new ones added, and
     * ours that are gone (finished, removed) taken away. The system only shows this app its own
     * cards, so nothing of another app's is touched. Blocking: run it off the main thread.
     */
    fun publish(context: Context, cards: List<Card>) {
        val resolver = context.contentResolver
        try {
            val existing = HashMap<String, Long>()
            resolver.query(TvContract.WatchNextPrograms.CONTENT_URI, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val key = c.getString(1) ?: continue
                    existing[key] = c.getLong(0)
                }
            }
            for (card in cards) {
                val values = values(context, card)
                val row = existing.remove(card.id)
                if (row != null) {
                    resolver.update(TvContract.buildWatchNextProgramUri(row), values, null, null)
                } else {
                    resolver.insert(TvContract.WatchNextPrograms.CONTENT_URI, values)
                }
            }
            for (row in existing.values) resolver.delete(TvContract.buildWatchNextProgramUri(row), null, null)
            Log.i("WatchNext", "${cards.size} cards on the home screen (${existing.size} taken away)")
        } catch (e: Exception) {
            // A TV without the system's TV store, or one that refuses this app: the home screen
            // simply has no cards from us.
            Log.w("WatchNext", "couldn't update the home screen's Continue watching", e)
        }
    }

    private fun values(context: Context, card: Card) = ContentValues().apply {
        put(WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, card.id)
        put(WatchNextPrograms.COLUMN_TYPE,
            if (card.episode != null) TvContract.PreviewPrograms.TYPE_TV_EPISODE else TvContract.PreviewPrograms.TYPE_MOVIE)
        put(WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
            if (card.isNext) WatchNextPrograms.WATCH_NEXT_TYPE_NEXT else WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
        put(WatchNextPrograms.COLUMN_TITLE, card.title)
        card.episodeTitle?.let { put(WatchNextPrograms.COLUMN_EPISODE_TITLE, it) }
        card.episode?.let {
            put(WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, it.season.toString())
            put(WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, it.episode.toString())
        }
        // The show's picture; without one, the app's banner (the home screen wants a picture).
        val picture = card.pictureUrl
            ?: Uri.parse("android.resource://${context.packageName}/drawable/banner").toString()
        put(WatchNextPrograms.COLUMN_POSTER_ART_URI, picture)
        put(WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, WatchNextPrograms.ASPECT_RATIO_16_9)
        if (card.durationMs > 0) {
            put(WatchNextPrograms.COLUMN_DURATION_MILLIS, card.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            put(WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, card.positionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
        put(WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, card.watchedAt)
        put(WatchNextPrograms.COLUMN_INTENT_URI, card.intentUri)
    }
}
