package dev.blazskufca.railyard.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.blazskufca.railyard.R
import dev.blazskufca.railyard.bridge.KernelState

// What several screens have in common.

/** A signal: green while the kernel runs, amber on the way there or back, red when it failed. */
@Composable
fun StateDot(state: KernelState) {
    val colors = MaterialTheme.colorScheme
    val dot = Modifier.size(10.dp)
    when (state) {
        KernelState.Running -> Box(dot.background(colors.secondary, CircleShape))
        KernelState.Booting, KernelState.Stopping -> Box(dot.background(colors.tertiary, CircleShape))
        KernelState.Failed, KernelState.Broken -> Box(dot.background(colors.error, CircleShape))
        KernelState.Stopped -> Box(dot.border(2.dp, colors.outline, CircleShape))
    }
}

@Composable
fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    help: String = "",
    contentPadding: PaddingValues = PaddingValues(),
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .toggleable(checked, enabled, Role.Switch, onValueChange = onCheckedChange)
            .padding(contentPadding),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge)
            if (help.isNotEmpty()) HelpText(help)
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

/** A card with settings that belong together. */
@Composable
fun LabeledSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) { content() }
        }
    }
}

@Composable
fun HelpText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Something that the user should know, with an icon before it and maybe buttons after it. */
@Composable
fun MessageCard(
    text: String,
    icon: Int,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.secondaryContainer,
    buttons: @Composable () -> Unit = {},
) {
    Surface(color = color, shape = MaterialTheme.shapes.large, modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp)) {
            Icon(painterResource(icon), contentDescription = null, Modifier.size(20.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(12.dp),
            )
            buttons()
        }
    }
}

@Composable
fun ErrorCard(text: String, modifier: Modifier = Modifier) =
    MessageCard(text, R.drawable.ic_warning, modifier, MaterialTheme.colorScheme.errorContainer)

/** For a screen with nothing else on it. */
@Composable
fun CenteredMessage(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit = {},
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
    ) {
        AppMark()
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 16.dp),
        )
        action()
    }
}

/** The app's icon. */
@Composable
fun AppMark() {
    val shape = RoundedCornerShape(24.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(88.dp)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xFF1F2A3A), Color(0xFF0D1117)))),
    ) {
        // Launchers cut a third off the drawing's width, and so does this.
        Image(
            painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.requiredSize(132.dp),
        )
    }
}
