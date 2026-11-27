package com.yang.player.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.yang.player.ui.theme.LocalOverlaySurface
import com.yang.player.ui.theme.TextWhite

@Composable
internal fun YangDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    surface: Color = LocalOverlaySurface.current,
    content: @Composable ColumnScope.() -> Unit
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        shape = RoundedCornerShape(14.dp),
        containerColor = surface,
        tonalElevation = 0.dp,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, TextWhite.copy(alpha = .10f)),
        content = content
    )
}
