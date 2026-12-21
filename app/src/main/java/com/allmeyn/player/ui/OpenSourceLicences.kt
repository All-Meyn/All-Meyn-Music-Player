package com.allmeyn.player.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Settings → Open-source licences (both apps): the app's licence, what it's built from, then the
 * full GPL-3.0 text. [licenceText] is the bundled LICENSE.txt (null if it couldn't be read);
 * [platform] is OpenSourceNotices.android or .windows.
 */
@Composable
fun OpenSourceLicencesDialog(licenceText: String?, platform: List<OpenSourceNotices.Notice>, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().padding(16.dp).widthIn(max = 760.dp), shape = MaterialTheme.shapes.large, tonalElevation = 6.dp) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Open-source licences", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    NoticeItem(OpenSourceNotices.app)
                    HorizontalDivider()
                    Text("Built with", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    (OpenSourceNotices.shared + platform).forEach { NoticeItem(it) }
                    HorizontalDivider()
                    Text("GNU General Public License, version 3", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    SelectionContainer {
                        Text(
                            licenceText ?: "The licence text is missing from this build: see https://www.gnu.org/licenses/gpl-3.0.txt",
                            style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NoticeItem(n: OpenSourceNotices.Notice) {
    val uri = LocalUriHandler.current
    Column {
        Text("${n.name} · ${n.licence}", fontWeight = FontWeight.Medium)
        Text(n.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            n.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable { runCatching { uri.openUri(n.url) } },
        )
    }
}
