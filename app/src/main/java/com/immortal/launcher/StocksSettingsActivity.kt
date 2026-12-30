/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.immortal.launcher.ui.theme.PortalPrimeTheme



class StocksSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val account = intent.getStringExtra(APPROVED_SETTINGS_PAGE) == "alpaca"
        setContent {
            PortalPrimeTheme(darkTheme = false) {
                val onBack = rememberApprovedSettingsBack()
                SettingsScaffold(title = if (account) "Alpaca account" else "Stocks", onBack = onBack) {
                    if (account) {
                        if (rememberApprovedAdvanced()) ApprovedEditorsAlpacaForm(onCancel = onBack)
                        else ApprovedSettingsAdvancedGate(LocalApprovedEnableAdvanced.current)
                    } else StocksSettingsContent()
                }
            }
        }
    }
}

private val TICKER_SUGGESTIONS = listOf("AAPL", "MSFT", "NVDA", "GOOGL", "AMZN", "TSLA", "SPY", "QQQ")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StocksSettingsContent() {
    val context = LocalContext.current
    val onBack = rememberApprovedSettingsBack()
    var tickers by remember { mutableStateOf(StocksConfig.load(context)) }
    var manual by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var removal by remember { mutableStateOf<String?>(null) }
    val selected = remember(tickers) { tickers.toSet() }
    fun refresh() { tickers = StocksConfig.load(context) }
    Column {
        ApprovedEditorsCollection("Your stocks", tickers, key = { it }) { ticker ->
            ApprovedEditorsCollectionRow(ticker, onRemove = { removal = ticker })
        }
        ApprovedEditorsForm("Add a stock", actions = {
            ApprovedEditorsActions(error = error, onCancel = {
                manual = ""; error = null; onBack()
            }) {
                if (manual.isBlank()) error = "Enter a symbol."
                else if (!StocksConfig.add(context, manual)) error = TickerSymbol.HELP
                else { manual = ""; error = null; refresh() }
            }
        }) {
            ApprovedEditorsField("Symbol", manual, { manual = it; error = null })
        }
        // Always here: without an account no price ever shows, and the Stocks widget sends people to this page to
        // connect one. The account page itself offers to turn on Advanced settings.
        SectionLabel("Prices")
        AlpacaCredentialsCard()
        SectionLabel("Popular choices")
        Card {
            FlowRow(Modifier.padding(horizontal = SettingsSpacing.TEXT_INSET_DP.dp, vertical = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TICKER_SUGGESTIONS.forEach { symbol ->
                    val added = symbol in selected
                    ApprovedEditorsButton(if (added) "$symbol ✓" else symbol, enabled = !added) {
                        StocksConfig.add(context, symbol); refresh()
                    }
                }
            }
        }
    }
    removal?.let { ticker ->
        ApprovedEditorsRemoveDialog(ticker, onCancel = { removal = null }) {
            StocksConfig.remove(context, ticker); removal = null; refresh()
        }
    }
}

/** Opening the credentials editor uses the current Settings host and never mutates the saved pair. */
@Composable
internal fun AlpacaCredentialsCard() {
    val context = LocalContext.current
    val navigate = rememberApprovedSettingsNavigator()
    Card {
        NavRow("Alpaca account", value = if (AlpacaConfig.isConfigured(context)) "Credentials saved" else "Set up") {
            navigate(approvedSettingsRoute("alpaca"))
        }
    }
}
