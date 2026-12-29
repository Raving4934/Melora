package com.leyu.melora.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.leyu.melora.R
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import org.json.JSONObject

internal val LocalOpenSimilarSongs = compositionLocalOf<((OnlineSong) -> Unit)?> { null }
internal const val SIMILAR_SONGS_QUEUE_PREFIX = "discover.similar:"

internal fun OnlineSong.canSeedSimilarSongs(): Boolean =
    Recommender.similarArtists(this).isNotEmpty()

/** 只恢复候选查询参数，保留来源与曲目编号供跨源去重。 */
internal fun OnlineSong.savedSimilarSeed(): JSONObject = JSONObject()
    .put("source", source)
    .put("songmid", songmid)
    .put("name", name)
    .put("singer", singer)
    .put("albumName", albumName)
    .put("interval", interval)
    .put("year", year)
    .put("isBookChapter", isBookChapter)

internal fun restoreSimilarSong(raw: JSONObject): OnlineSong? =
    OnlineSong.from(raw)?.takeIf(OnlineSong::canSeedSimilarSongs)

internal val SimilarSongSaver = Saver<OnlineSong?, String>(
    save = { it?.savedSimilarSeed()?.toString() },
    restore = { runCatching { restoreSimilarSong(JSONObject(it)) }.getOrNull() },
)

@Composable
internal fun SimilarSongsPage(song: OnlineSong, onBack: () -> Unit) {
    val context = LocalContext.current
    OnlineSongsPage(
        title = stringResource(R.string.recommendation_similar_title),
        subtitle = stringResource(R.string.recommendation_similar_seed, song.name),
        queueId = SIMILAR_SONGS_QUEUE_PREFIX + song.audioUid,
        onBack = onBack,
        emptyMessage = stringResource(R.string.recommendation_similar_empty),
        fetchSongs = { Recommender.similar(context, song) },
    )
}
