package com.serdarkavri.upchord

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.serdarkavri.upchord.playback.MusicLink
import com.serdarkavri.upchord.playback.PlayerDeepLink

/**
 * The launcher icon's long-press menu: Continue playing, Search, Library and
 * Downloads.
 *
 * Published at runtime rather than declared in `res/xml/shortcuts.xml`: a
 * static shortcut names its target by a literal package, and the dev flavor
 * installs under another application id, where those shortcuts would point at
 * an app that is not there. Publishing from the running app also relabels them
 * in the current language each launch.
 *
 * Each one is an intent to [MainActivity] with one of [MusicLink]'s shortcut
 * actions, served through the same relay as a shared link, so a cold start and
 * a warm one land the same way.
 */
object AppShortcuts {

    private class Entry(
        val id: String,
        val action: String,
        @StringRes val label: Int,
        @DrawableRes val icon: Int,
        val openPlayer: Boolean = false,
    )

    private val ENTRIES = listOf(
        Entry("resume", MusicLink.ACTION_SHORTCUT_RESUME, R.string.shortcut_continue_playing, R.drawable.ic_shortcut_resume, openPlayer = true),
        Entry("search", MusicLink.ACTION_SHORTCUT_SEARCH, R.string.search, R.drawable.ic_shortcut_search),
        Entry("library", MusicLink.ACTION_SHORTCUT_LIBRARY, R.string.library, R.drawable.ic_shortcut_library),
        Entry("downloads", MusicLink.ACTION_SHORTCUT_DOWNLOADS, R.string.downloads, R.drawable.ic_shortcut_downloads),
    )

    /** Replaces the published set. Cheap, and safe to call on every launch. */
    fun publish(context: Context) {
        val limit = runCatching { ShortcutManagerCompat.getMaxShortcutCountPerActivity(context) }
            .getOrDefault(ENTRIES.size)
            .coerceAtLeast(1)
        val shortcuts = ENTRIES.take(limit).mapIndexed { rank, entry ->
            val label = context.getString(entry.label)
            val intent = Intent(context, MainActivity::class.java)
                .setAction(entry.action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (entry.openPlayer) intent.putExtra(PlayerDeepLink.EXTRA_OPEN_PLAYER, true)
            ShortcutInfoCompat.Builder(context, entry.id)
                .setShortLabel(label)
                .setLongLabel(label)
                .setIcon(IconCompat.createWithResource(context, entry.icon))
                .setIntent(intent)
                .setRank(rank)
                .build()
        }
        runCatching { ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts) }
            .onFailure { Log.w("UpChord", "Could not publish launcher shortcuts", it) }
    }
}
