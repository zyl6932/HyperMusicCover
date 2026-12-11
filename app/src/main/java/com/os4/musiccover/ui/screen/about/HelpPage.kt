/*
 * Adapted from HyperLyric (https://github.com/limczhh/HyperLyric),
 * licensed under the GNU General Public License v3.0.
 *
 * Changes in HyperMusicCover: package and strings renamed, the configuration-steps section
 * removed, and the download tags reduced to the small card HyperLyric draws for them.
 */
package com.os4.musiccover.ui.screen.about

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.os4.musiccover.R
import com.os4.musiccover.ui.util.AppCard
import com.os4.musiccover.ui.util.PageScaffold
import com.os4.musiccover.ui.util.nextCard
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

private data class HelpDownload(val label: Int, val url: String)

private data class HelpSource(
    val name: String,
    val summary: Int,
    val downloads: List<HelpDownload>,
)

/**
 * The lyric-source half of HyperLyric's help page: what each source needs installed, and a
 * button to each module's releases. Its configuration-steps section is deliberately absent -
 * this module's settings page already says which source is in use, and the steps it listed were
 * HyperLyric's own.
 */
@Composable
fun HelpPageContent(
    onBack: () -> Unit,
    isBlurEnabled: Boolean = true,
) {
    val uriHandler = LocalUriHandler.current
    val sources = listOf(
        HelpSource(
            name = "Lyricon",
            summary = R.string.help_source_lyricon,
            downloads = listOf(
                HelpDownload(
                    R.string.help_download_lyricon,
                    "https://github.com/tomakino/lyricon/releases/tag/core",
                ),
                HelpDownload(
                    R.string.help_download_providers,
                    "https://github.com/proify/LyricProvider/releases",
                ),
            ),
        ),
        HelpSource(
            name = "SuperLyric",
            summary = R.string.help_source_superlyric,
            downloads = listOf(
                HelpDownload(
                    R.string.help_download_superlyric,
                    "https://github.com/HChenX/SuperLyric",
                ),
            ),
        ),
        HelpSource(
            name = "LyricInfo",
            summary = R.string.help_source_lyricinfo,
            downloads = listOf(
                HelpDownload(
                    R.string.help_download_lyricinfo,
                    "https://github.com/limczhh/LyricInfo",
                ),
            ),
        ),
    )

    PageScaffold(
        title = stringResource(R.string.help_title),
        isBlurEnabled = isBlurEnabled,
        onBack = onBack,
    ) {
        item(key = "sources_title") {
            SmallTitle(text = stringResource(R.string.help_lyric_sources))
        }
        sources.forEach { source ->
            item(key = source.name) {
                AppCard(modifier = Modifier.nextCard()) {
                    BasicComponent(
                        title = source.name,
                        summary = stringResource(source.summary),
                    )
                    HelpTagRow(source.downloads) { uriHandler.openUri(it) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HelpTagRow(
    downloads: List<HelpDownload>,
    open: (String) -> Unit,
) {
    FlowRow(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        downloads.forEach { download ->
            HelpTag(text = stringResource(download.label)) { open(download.url) }
        }
    }
}

/** HyperLyric's TagComponent: a small card that reads as a button under a source's summary. */
@Composable
private fun HelpTag(
    text: String,
    onClick: () -> Unit,
) {
    Card(
        colors = CardDefaults.defaultColors(color = MiuixTheme.colorScheme.surface),
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = onClick,
    ) {
        Text(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            text = text,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            fontWeight = FontWeight.Medium,
        )
    }
}
