package com.fanqie.media.ui.phone
import androidx.annotation.StringRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.res.stringResource
import com.fanqie.media.R
import com.fanqie.media.ui.theme.*
private enum class AgreementBlockStyle { SECTION, PARAGRAPH, ITEM }
private data class AgreementBlock(@StringRes val text: Int, val style: AgreementBlockStyle)
private val AgreementBlocks = listOf(
    AgreementBlock(R.string.agreement_section_disclaimer, AgreementBlockStyle.SECTION),
    AgreementBlock(R.string.agreement_terms_1_1, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_terms_1_2, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_terms_1_3, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_terms_1_4, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_terms_1_5, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_section_privacy, AgreementBlockStyle.SECTION),
    AgreementBlock(R.string.agreement_terms_2_1, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_terms_2_2, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_terms_2_2_1, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_2_2, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_2_3, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_2_4, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_2_5, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_3, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_terms_2_3_一, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_3_二, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_3_三, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_3_四, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_3_五, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_3_六, AgreementBlockStyle.ITEM),
    AgreementBlock(R.string.agreement_terms_2_4, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_section_source, AgreementBlockStyle.SECTION),
    AgreementBlock(R.string.agreement_terms_3_1, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_terms_3_2, AgreementBlockStyle.PARAGRAPH),
    AgreementBlock(R.string.agreement_terms_3_3, AgreementBlockStyle.PARAGRAPH),)
@Composable fun AgreementScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = Space.s, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(imageVector = Icons.Rounded.ArrowBack, contentDescription = stringResource(R.string.back), tint = FanqieColors.OnSurface)
            }
            Text(text = stringResource(R.string.agreement_title), style = MaterialTheme.typography.titleLarge, color = FanqieColors.OnSurface)
        }
        SelectionContainer {
            Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.l)) {
                AgreementBlocks.forEach { block ->
                    when (block.style) {
                        AgreementBlockStyle.SECTION -> Text(
                            text = stringResource(block.text), style = MaterialTheme.typography.titleMedium, color = FanqieColors.OnSurface,
                            modifier = Modifier.padding(top = Space.l, bottom = Space.s))
                        AgreementBlockStyle.PARAGRAPH -> Text(
                            text = stringResource(block.text), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant,
                            modifier = Modifier.padding(bottom = Space.s))
                        AgreementBlockStyle.ITEM -> Text(
                            text = stringResource(block.text), style = MaterialTheme.typography.bodyMedium, color = FanqieColors.OnSurfaceVariant,
                            modifier = Modifier.padding(start = Space.l, bottom = Space.xs))
                    }
                }
                Spacer(Modifier.height(Space.xxl))
            }
        }
    }
}
