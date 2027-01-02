// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 BG5GEB <bg5geb@misakanet.team>
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU Affero General Public License as published
// by the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU Affero General Public License for more details.
//
// You should have received a copy of the GNU Affero General Public License
// along with this program.  If not, see <https://www.gnu.org/licenses/>.

package com.bg5geb.usbmobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.DeviceSession
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.qso.Ft8QsoSession
import com.bg5geb.usbmobile.shared.reception.MessageEntry
import com.bg5geb.usbmobile.shared.radio.RadioFrequencySession
import com.bg5geb.usbmobile.shared.reception.ReceptionSession

private enum class Tab(val title: Int, val icon: Int) {
    DEVICE(R.string.device, R.drawable.ic_device),
    SPECTRUM(R.string.spectrum, R.drawable.ic_spectrum),
    DECODE(R.string.decode, R.drawable.ic_decode),
    QSO(R.string.qso, R.drawable.ic_qso),
    SETTINGS(R.string.settings, R.drawable.ic_settings);

    val showsReceptionHeader get() = this == SPECTRUM || this == DECODE || this == QSO
}

@Composable
internal fun StationBridgeApp(
    state: SessionState,
    preferences: AppPreferences,
    permissionDenied: Boolean,
    connect: () -> Unit,
    disconnect: () -> Unit,
    session: DeviceSession,
    logbook: LogbookViewModel,
    radio: RadioFrequencySession,
    reception: ReceptionSession,
    qso: Ft8QsoSession,
) {
    var tab by rememberSaveable { mutableStateOf(Tab.DEVICE) }
    var source by rememberSaveable { mutableStateOf<Tab?>(null) }
    val pages = rememberSaveableStateHolder()
    val invalidInputs = remember { mutableStateMapOf<Any, String>() }
    val receptionState by reception.state.collectAsState()
    val contact by qso.state.collectAsState()
    val rig by radio.state.collectAsState()
    fun select(destination: Tab) {
        if (!destination.showsReceptionHeader) qso.stop()
        source = null
        tab = destination
    }
    fun openDevice() {
        qso.stop()
        source = tab
        tab = Tab.DEVICE
    }

    fun reply(row: MessageEntry, start: Boolean) {
        if (contact.armed) return
        val next = qso.prepare(row.message ?: return, row.utcMillis, preferences.tuning)
        if (next != null) preferences.tuning = next
        if (start || next == null) select(Tab.QSO)
        if (start && next != null) qso.start(next)
    }

    DisposableEffect(qso, preferences) {
        val follow = qso.observeDx({ preferences.tuning }) { preferences.tuning = it }
        onDispose { follow.cancel() }
    }
    LaunchedEffect(preferences.callsign, preferences.grid, qso) {
        qso.setStation(preferences.callsign, preferences.grid)
    }
    LaunchedEffect(tab.showsReceptionHeader, reception) {
        if (tab.showsReceptionHeader) reception.activate()
    }
    // NOTE: 带选频入口的页面之间切换时保持串口会话，避免中断正在进行的写频回读。
    val showFrequency = tab.showsReceptionHeader && receptionState.activeIsFt8
    LaunchedEffect(showFrequency, radio) {
        if (showFrequency) radio.start() else radio.stop()
    }
    LaunchedEffect(preferences.callsign, preferences.noiseReduction, preferences.decodeDepth, reception) {
        reception.updatePreferences(
            ownCallsign = preferences.callsign,
            noiseReduction = preferences.noiseReduction,
            decodeDepth = preferences.decodeDepth,
        )
    }
    val tuning = preferences.tuning
    LaunchedEffect(tuning, reception) {
        reception.setTxFreqHz(tuning.txHz)
    }

    // NOTE: 只有从接收页主动前往连接时才返回。手动选栏或取消连接即撤销此次跳转。
    LaunchedEffect(state.connection, source) {
        if (state.connection == Connection.CONNECTED) source?.let(::select)
    }
    BackHandler(tab != Tab.DEVICE || source != null) { select(source ?: Tab.DEVICE) }

    SaveFeedback(state, session)
    Scaffold(
        floatingActionButton = {
            if (tab == Tab.DEVICE) ConfigActions(state, session, invalidInputs.values.firstOrNull())
        },
        modifier = if (preferences.keepAwake && state.receivingAudio) Modifier.keepScreenOn() else Modifier,
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { item ->
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = { select(item) },
                        icon = { Icon(painterResource(item.icon), contentDescription = null) },
                        label = {
                            Text(
                                stringResource(item.title),
                                maxLines = 1,
                                autoSize = TextAutoSize.StepBased(minFontSize = 5.sp, maxFontSize = 12.sp),
                            )
                        },
                    )
                }
            }
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f)) {
                    pages.SaveableStateProvider(tab.name) {
                        when (tab) {
                            Tab.DEVICE -> ConnectionScreen(state, permissionDenied, connect, session, invalidInputs) {
                                source = null
                                disconnect()
                            }
                            Tab.SPECTRUM -> SpectrumScreen(
                                state, receptionState, preferences, reception, ::openDevice, rig, radio::selectFrequency,
                                locked = contact.armed,
                            )
                            Tab.DECODE -> DecodeScreen(
                                state, receptionState, preferences, reception, ::openDevice,
                                rig, radio::selectFrequency, logbook.workedIndex, if (contact.armed) null else ::reply,
                            )
                            Tab.QSO -> QsoScreen(
                                state, receptionState, preferences, reception, rig, radio::selectFrequency,
                                logbook.workedIndex, qso, contact, ::reply,
                            )
                            Tab.SETTINGS -> SettingsScreen(preferences, logbook)
                        }
                    }
                }
                if (tab != Tab.QSO && tab.showsReceptionHeader && receptionState.activeIsFt8 &&
                    (contact.armed || tab == Tab.DECODE && contact.dxCall.isNotEmpty())
                ) {
                    ContactActions(contact, state, qso, preferences)
                }
            }
        }
    }
}

@Composable
internal fun Page(
    title: Int,
    back: (() -> Unit)? = null,
    floating: Boolean = false,
    scroll: ScrollState = rememberScrollState(),
    backLabel: Int = R.string.device,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.widthIn(max = 600.dp).fillMaxWidth()
            .padding(bottom = if (floating) 84.dp else 0.dp)
            .verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (back != null) {
                IconButton(onClick = back) {
                    Icon(painterResource(R.drawable.ic_chevron), stringResource(backLabel), Modifier.rotate(180f))
                }
            }
            Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
        }
        content()
    }
}

@Composable
internal fun Section(title: Int? = null, content: @Composable ColumnScope.() -> Unit) {
    Section(title?.let { stringResource(it) }, content)
}

@Composable
internal fun Section(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) Text(
            title,
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(vertical = 4.dp), content = content)
        }
    }
}
