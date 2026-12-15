package com.example.privacyguardian.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.privacyguardian.data.local.entities.AlertSeverity
import com.example.privacyguardian.data.local.entities.RiskCategory
import com.example.privacyguardian.domain.model.CapabilityItem
import com.example.privacyguardian.domain.model.FeatureStatus
import com.example.privacyguardian.ui.theme.RiskCritical
import com.example.privacyguardian.ui.theme.RiskLow
import com.example.privacyguardian.ui.theme.RiskMedium
import com.example.privacyguardian.ui.theme.color
import com.example.privacyguardian.ui.theme.label

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, accent: Color? = null) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.headlineSmall,
                color = accent ?: MaterialTheme.colorScheme.onSurface
            )
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, message: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(color.copy(alpha = 0.15f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 3.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SeverityPill(severity: AlertSeverity) {
    StatusPill(severity.name.lowercase().replaceFirstChar { it.uppercase() }, severity.color())
}

@Composable
fun RiskPill(category: RiskCategory, score: Int?) {
    StatusPill(if (score != null) "${category.label()} · $score" else category.label(), category.color())
}

@Composable
fun CapabilityRow(item: CapabilityItem, modifier: Modifier = Modifier) {
    val (icon, tint, label) = when (item.status) {
        FeatureStatus.AVAILABLE -> Triple(Icons.Outlined.CheckCircle, RiskLow, "Available")
        FeatureStatus.NEEDS_USER_ACTION -> Triple(Icons.Outlined.WarningAmber, RiskMedium, "Needs your action")
        FeatureStatus.DISABLED_BY_USER -> Triple(Icons.Outlined.PauseCircle, MaterialTheme.colorScheme.onSurfaceVariant, "Off")
        FeatureStatus.NOT_SUPPORTED -> Triple(Icons.Outlined.Block, RiskCritical, "Not supported")
        FeatureStatus.NOT_IMPLEMENTED -> Triple(Icons.Outlined.Construction, MaterialTheme.colorScheme.onSurfaceVariant, "Not in this build")
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(8.dp))
                StatusPill(label, tint)
            }
            Text(item.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Horizontal stacked bar of the risk distribution. Only drawn when real assessments exist. */
@Composable
fun RiskDistributionBar(counts: Map<RiskCategory, Int>, modifier: Modifier = Modifier) {
    val total = counts.values.sum()
    val description = RiskCategory.entries.joinToString { "${it.label()} ${counts[it] ?: 0}" }
    Column(modifier.semantics { contentDescription = "Risk distribution: $description" }) {
        Canvas(Modifier.fillMaxWidth().height(18.dp)) {
            if (total == 0) return@Canvas
            var x = 0f
            val gap = 3.dp.toPx()
            RiskCategory.entries.forEach { category ->
                val count = counts[category] ?: 0
                if (count == 0) return@forEach
                val w = size.width * count / total
                drawRoundRect(
                    color = category.color(),
                    topLeft = Offset(x, 0f),
                    size = Size((w - gap).coerceAtLeast(2f), size.height),
                    cornerRadius = CornerRadius(6.dp.toPx())
                )
                x += w
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            RiskCategory.entries.forEach { category ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(category.color(), CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text("${category.label()} ${counts[category] ?: 0}", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
