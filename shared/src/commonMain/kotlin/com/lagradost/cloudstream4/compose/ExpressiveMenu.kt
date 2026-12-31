package com.lagradost.cloudstream4.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream4.haptics.HapticEvent
import com.lagradost.cloudstream4.haptics.rememberAppHaptics

/**
 * Returns the grouped MD3e pill shape for a menu row at [index] in a list of [count] items.
 * Matches the Android View `UIHelper.showExpressivePopupMenu` geometry exactly.
 */
fun expressiveMenuItemShape(index: Int, count: Int): RoundedCornerShape {
    val outer = 18.dp
    val inner = 6.dp
    return when {
        count <= 1 -> RoundedCornerShape(outer)
        index == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
        index == count - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
        else -> RoundedCornerShape(inner)
    }
}

/**
 * Solid-opaque, text-only, symmetrical Material 3 Expressive grouped overflow/dropdown menu.
 */
@Composable
fun ExpressiveDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    items: List<Pair<String, () -> Unit>>,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 8.dp),
) {
    val haptics = rememberAppHaptics()
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 1f)
    val itemBg = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 1f)
    val textColor = MaterialTheme.colorScheme.onSurface

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        offset = offset,
        shape = RoundedCornerShape(26.dp),
        containerColor = containerColor,
        tonalElevation = 0.dp,
        shadowElevation = 10.dp,
        modifier = modifier.widthIn(min = 200.dp),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            items.forEachIndexed { index, (label, onClick) ->
                ExpressiveMenuRow(
                    text = label,
                    shape = expressiveMenuItemShape(index, items.size),
                    backgroundColor = itemBg,
                    textColor = textColor,
                    onClick = {
                        haptics.perform(HapticEvent.PRESS)
                        onClick()
                    },
                )
            }
        }
    }
}

@Composable
fun ExpressiveMenuRow(
    text: String,
    shape: RoundedCornerShape,
    backgroundColor: Color,
    textColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(shape)
            .background(backgroundColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
