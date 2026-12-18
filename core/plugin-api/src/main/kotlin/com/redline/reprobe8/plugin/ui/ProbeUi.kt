package com.redline.reprobe8.plugin.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redline.reprobe8.plugin.theme.ReProbeColors

@Composable
fun ProbeStatusPill(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.55f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontSize = 9.sp,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
        )
    }
}

@Composable
fun ProbeSectionTitle(title: String, detail: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.Crimson,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }
    Spacer(Modifier.height(7.dp))
}

@Composable
fun ProbeChoiceChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = if (selected) ReProbeColors.Crimson else ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, if (selected) ReProbeColors.Crimson else ReProbeColors.Border),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Color.White else ReProbeColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
        )
    }
}

@Composable
fun ProbeLinesDialog(
    title: String,
    lines: List<String>,
    onDismiss: () -> Unit,
    onSendToInference: (() -> Unit)? = null,
    onSaveToLocker: (() -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = title, style = MaterialTheme.typography.labelLarge)
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                lines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 16.sp,
                        ),
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(3.dp))
                }
            }
        },
        confirmButton = {
            Row {
                if (onSaveToLocker != null) {
                    TextButton(onClick = onSaveToLocker) {
                        Text(
                            "SAVE TO LOCKER",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                }
                if (onSendToInference != null) {
                    TextButton(onClick = onSendToInference) {
                        Text(
                            "SEND TO INFERENCE",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("CLOSE", style = MaterialTheme.typography.labelSmall)
                }
            }
        },
    )
}
