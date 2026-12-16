package com.serdarkavri.upchord.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.ContentFilter
import com.serdarkavri.upchord.data.settings.AppSettings

@Composable
internal fun ContentCountryPickerDialog(
    selectedCode: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.content_country_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = stringResource(R.string.content_country_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                ContentFilter.COUNTRIES.forEachIndexed { index, option ->
                    if (index > 0) HorizontalDivider(thickness = 0.5.dp)
                    val selected = selectedCode.equals(option.code, ignoreCase = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelect(option.code)
                                onDismiss()
                            }
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${option.flag}  ${option.displayName}",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.close))
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BlockedKeywordsDialog(
    onDismiss: () -> Unit,
) {
    val keywords by AppSettings.contentBlockedKeywords.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }

    fun addCurrent() {
        val cleaned = input.trim()
        if (cleaned.isNotEmpty()) {
            AppSettings.addContentBlockedKeyword(cleaned)
            input = ""
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.content_blocked_keywords_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.content_blocked_keywords_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.content_blocked_keywords_hint)) },
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = ::addCurrent,
                        enabled = input.isNotBlank(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = stringResource(R.string.add),
                        )
                    }
                }
                if (keywords.isEmpty()) {
                    Text(
                        text = stringResource(R.string.content_blocked_keywords_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        keywords.forEach { word ->
                            InputChip(
                                selected = true,
                                onClick = { AppSettings.removeContentBlockedKeyword(word) },
                                label = { Text(word) },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                addCurrent()
                onDismiss()
            }) {
                Text(stringResource(R.string.done))
            }
        },
        dismissButton = if (keywords.isNotEmpty()) {
            {
                TextButton(onClick = { AppSettings.clearContentBlockedKeywords() }) {
                    Text(stringResource(R.string.clear_all))
                }
            }
        } else {
            null
        },
    )
}


/**
 * Compact quick-filter row rendered inside the Search tab so listeners can toggle
 * AI track filtering, blocked keyword filtering, and inspect/change their active country
 * directly while searching.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchQuickFilterBar(
    onFilterChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val aiEnabled by AppSettings.rustAiBlockEnabled.collectAsStateWithLifecycle()
    val kwEnabled by AppSettings.contentKeywordFilterEnabled.collectAsStateWithLifecycle()
    val keywords by AppSettings.contentBlockedKeywords.collectAsStateWithLifecycle()
    val countryCode by AppSettings.contentCountryCode.collectAsStateWithLifecycle()
    var showCountry by remember { mutableStateOf(false) }
    var showKeywords by remember { mutableStateOf(false) }

    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "search:filter:ai") {
            FilterChip(
                selected = aiEnabled,
                onClick = {
                    AppSettings.setRustAiBlockEnabled(!aiEnabled)
                    onFilterChanged()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.search_chip_hide_ai)) },
            )
        }
        item(key = "search:filter:keywords") {
            val active = kwEnabled && keywords.isNotEmpty()
            FilterChip(
                selected = active,
                onClick = { showKeywords = true },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.FilterAlt,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = {
                    Text(
                        if (keywords.isEmpty()) {
                            stringResource(R.string.search_chip_keyword_filter)
                        } else {
                            stringResource(R.string.search_chip_keyword_filter_count, keywords.size)
                        },
                    )
                },
            )
        }
        item(key = "search:filter:country") {
            val effective = ContentFilter.effectiveRegionCode()
            FilterChip(
                selected = countryCode.isNotBlank(),
                onClick = { showCountry = true },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Language,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text(stringResource(R.string.search_chip_country, effective)) },
            )
        }
    }

    if (showCountry) {
        ContentCountryPickerDialog(
            selectedCode = countryCode,
            onSelect = {
                AppSettings.setContentCountryCode(it)
                onFilterChanged()
            },
            onDismiss = { showCountry = false },
        )
    }
    if (showKeywords) {
        BlockedKeywordsDialog(
            onDismiss = {
                showKeywords = false
                onFilterChanged()
            },
        )
    }
}
