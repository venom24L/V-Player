package com.vplayer.core.designsystem.components

import androidx.annotation.DrawableRes
import com.vplayer.core.designsystem.R as DsR

/**
 * Single canonical set of non-mirrored (`autoMirrored = false`) monochrome transport vector icons.
 * Every icon shares a 24x24 viewport, equal 16dp visual height (`y=4..20`), and uniform 1.8 stroke weight.
 */
object VPlayerTransportIcons {
    @DrawableRes
    val Previous: Int = DsR.drawable.ic_transport_previous

    @DrawableRes
    val Next: Int = DsR.drawable.ic_transport_next

    @DrawableRes
    val Play: Int = DsR.drawable.ic_transport_play

    @DrawableRes
    val Pause: Int = DsR.drawable.ic_transport_pause

    @DrawableRes
    val Repeat: Int = DsR.drawable.ic_transport_repeat

    @DrawableRes
    val Repeat1: Int = DsR.drawable.ic_transport_repeat_1

    @DrawableRes
    val Repeat2: Int = DsR.drawable.ic_transport_repeat_2

    @DrawableRes
    val Repeat3: Int = DsR.drawable.ic_transport_repeat_3

    @DrawableRes
    val RepeatInfinite: Int = DsR.drawable.ic_transport_repeat_infinite

    @DrawableRes
    val Shuffle: Int = DsR.drawable.ic_transport_shuffle

    @DrawableRes
    fun repeatForCount(count: Int): Int = when {
        count < 1 -> RepeatInfinite
        count == 1 -> Repeat1
        count == 2 -> Repeat2
        count == 3 -> Repeat3
        else -> Repeat
    }
}
