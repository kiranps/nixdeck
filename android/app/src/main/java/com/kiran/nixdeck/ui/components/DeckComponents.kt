package com.kiran.nixdeck.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kiran.nixdeck.data.DeviceStatus
import com.kiran.nixdeck.ui.theme.DeckBackground
import com.kiran.nixdeck.ui.theme.DeckBorder
import com.kiran.nixdeck.ui.theme.DeckCoral
import com.kiran.nixdeck.ui.theme.DeckInk
import com.kiran.nixdeck.ui.theme.DeckViolet
import com.kiran.nixdeck.ui.theme.DeckMuted
import com.kiran.nixdeck.ui.theme.DeckRaised
import com.kiran.nixdeck.ui.theme.DeckSurface

@Composable
fun DeckPanel(
    modifier: Modifier = Modifier,
    color: Color = DeckSurface,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val interactive = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    Surface(
        modifier = modifier.fillMaxWidth().padding(end = 4.dp, bottom = 4.dp)
            .drawBehind { drawRect(DeckBorder, topLeft = Offset(4.dp.toPx(), 4.dp.toPx()), size = size) },
        color = color,
        shape = RectangleShape,
        border = BorderStroke(1.5.dp, DeckBorder),
    ) {
        Column(
            modifier = interactive.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

@Composable
fun DeckButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    secondary: Boolean = false,
    destructive: Boolean = false,
) {
    val foreground = when { destructive -> DeckCoral; secondary -> DeckInk; else -> DeckBackground }
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 52.dp),
        enabled = enabled && !loading,
        shape = RectangleShape,
        border = BorderStroke(1.5.dp, when { destructive -> DeckCoral; secondary -> DeckBorder; else -> DeckViolet }),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (secondary || destructive) DeckSurface else DeckViolet,
            contentColor = foreground,
            disabledContainerColor = DeckRaised,
            disabledContentColor = DeckMuted,
        ),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (loading) CircularProgressIndicator(modifier = Modifier.size(18.dp), color = DeckViolet, strokeWidth = 2.dp)
            else if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
fun StatusBadge(status: DeviceStatus, checking: Boolean = false) {
    val online = status == DeviceStatus.Online
    val color = if (online) DeckViolet else DeckRaised
    val foreground = if (online) DeckBackground else DeckMuted
    Row(
        modifier = Modifier.background(color).border(1.dp, if (online) DeckViolet else DeckBorder)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(6.dp).background(foreground))
        Text(
            when (status) {
                DeviceStatus.Online -> "ONLINE"
                DeviceStatus.Standby -> "STANDBY"
                DeviceStatus.Offline -> "OFFLINE"
                DeviceStatus.Unknown -> if (checking) "CHECKING" else "UNCHECKED"
            },
            style = MaterialTheme.typography.labelSmall,
            color = foreground,
        )
    }
}

@Composable
fun SectionLabel(text: String, trailing: String? = null) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, modifier = Modifier.weight(1f), color = DeckMuted, style = MaterialTheme.typography.labelMedium)
        if (trailing != null) Text(trailing, color = DeckViolet, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun InfoPanel(title: String, description: String, error: Boolean = false, action: @Composable (() -> Unit)? = null) {
    DeckPanel(modifier = if (error) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier) {
        Text(title, color = if (error) DeckCoral else DeckInk, style = MaterialTheme.typography.titleSmall)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = DeckMuted)
        action?.invoke()
    }
}
