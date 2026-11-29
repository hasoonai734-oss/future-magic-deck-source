package com.droiddeck.launcher.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.a11y.A11yCues
import com.droiddeck.launcher.session.Onboarding
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.storage.CompatLayers
import com.droiddeck.launcher.storage.CompatLayersState
import com.droiddeck.launcher.storage.CompatToolPrune
import com.droiddeck.launcher.storage.StorageState

/*
 * Future Magic Deck: Settings → Storage → Compatibility layers. Proton and Steam Linux Runtime versions can be
 * installed, removed or made the default on request; nothing is bundled or pre-installed silently.
 */

private fun gb(bytes: Long) = StorageState.format(bytes)

/** Speaks the outcome of the last install/remove/cleanup once (Jieshuo/TalkBack). */
@Composable
internal fun AnnounceCompatResults() {
    val context = LocalContext.current
    val view = LocalView.current
    val result = CompatLayersState.result
    val problem = CompatLayersState.problem
    val freed = CompatLayersState.lastFreed
    val storageFreed = StorageState.lastFreed
    LaunchedEffect(result, problem, freed) {
        val text = CompatLayersState.message(context)
            ?: freed?.let { context.getString(R.string.storage_freed, StorageState.format(it)) }
        if (!text.isNullOrBlank()) A11yCues.announce(view, text)
    }
    LaunchedEffect(storageFreed) {
        storageFreed?.let { A11yCues.announce(view, context.getString(R.string.storage_freed, StorageState.format(it))) }
    }
}

/** The Storage page entry: open the manager, and the auto-cleanup switch (off by default). */
@Composable
internal fun CompatLayersOverview(sessionRunning: Boolean, onOpen: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { CompatLayersState.refresh(context) }
    SettingsGroup(stringResource(R.string.compat_layers_title), detail = null) {
        PrimaryButton(stringResource(R.string.compat_layers_open), compact = true, onClick = onOpen)
        Spacer(Modifier.height(8.dp))
        var auto by remember { mutableStateOf(SessionPrefs.autoCleanupCompatTools(context)) }
        SettingsRow(stringResource(R.string.compat_auto_cleanup), stringResource(R.string.compat_auto_cleanup_hint), stacked = true) {
            ToggleSwitch(auto, label = stringResource(R.string.compat_auto_cleanup)) { on ->
                auto = on
                SessionPrefs.setAutoCleanupCompatTools(context, on)
                A11yCues.play(context, if (on) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
            }
        }
    }
}

/** "Remove old Proton & runtimes": the safe cleanup ([CompatToolPrune] keeps what is still needed). */
@Composable
internal fun CompatOldToolsAction(sessionRunning: Boolean) {
    val context = LocalContext.current
    val bytes = CompatLayersState.pruneBytes
    val enabled = !sessionRunning && CompatLayersState.busyId == null && bytes > 0 && !StorageState.busy
    SettingsRow(
        stringResource(R.string.compat_old_tools),
        if (bytes > 0) stringResource(R.string.compat_old_tools_hint, gb(bytes)) else stringResource(R.string.compat_old_tools_none),
        stacked = true,
    ) {
        PrimaryButton(stringResource(R.string.compat_old_tools), enabled = enabled, compact = true) {
            CompatLayersState.prune(context) {}
        }
    }
}

@Composable
internal fun CompatLayersView(sessionRunning: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { CompatLayersState.refresh(context) }
    AnnounceCompatResults()
    Column(Modifier.fillMaxWidth()) {
        SettingsRow(stringResource(R.string.compat_layers_title), stringResource(R.string.compat_layers_hint), stacked = true) {
            SecondaryButton(stringResource(R.string.common_back), compact = true, onClick = onBack)
        }
        val busy = CompatLayersState.busyId
        val stage = CompatLayersState.stage
        val percent = CompatLayersState.percent
        if (busy != null) {
            val status = when {
                stage != null && percent >= 0 -> stringResource(R.string.compat_layers_installing_pct, stage, percent)
                stage != null -> stringResource(R.string.compat_layers_installing, stage)
                else -> stringResource(R.string.compat_layers_installing, "")
            }
            val pal = LocalPalette.current
            Column(
                Modifier.fillMaxWidth().padding(top = 8.dp).clip(Shape14).background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, pal.line, Shape14).padding(12.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = status },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = pal.signal, strokeWidth = 2.dp)
                    Text(status, color = MaterialTheme.colorScheme.onBackground, fontSize = 13.sp)
                }
                if (percent >= 0) LinearProgressIndicator(
                    progress = { percent / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(4.dp),
                )
            }
        }
        CompatLayersState.message(context)?.let {
            Spacer(Modifier.height(8.dp))
            Note(it)
            Spacer(Modifier.height(8.dp))
        }
        val rows = CompatLayersState.rows
        SettingsGroup(stringResource(R.string.compat_layers_proton_group)) {
            rows.filter { it.kind == CompatToolPrune.Kind.PROTON }.forEach { LayerRow(it, sessionRunning) }
        }
        SettingsGroup(stringResource(R.string.compat_layers_runtime_group)) {
            rows.filter { it.kind == CompatToolPrune.Kind.RUNTIME }.forEach { LayerRow(it, sessionRunning) }
        }
    }
}

@Composable
private fun LayerRow(layer: CompatLayers.Layer, sessionRunning: Boolean) {
    val context = LocalContext.current
    val busy = CompatLayersState.busyId != null
    val detail = buildString {
        append(stringResource(if (layer.installed) R.string.compat_layers_installed else R.string.compat_layers_available, gb(layer.bytes)))
        if (layer.isDefault) append(" · ").append(stringResource(R.string.compat_layers_default))
        if (layer.recommended) append(" · ").append(stringResource(R.string.compat_layers_recommended_tag))
    }
    val spoken = "${layer.display}. $detail"
    SettingsRow(layer.display, detail, hintLines = 3, stacked = true) {
        Row(Modifier.semantics { contentDescription = spoken }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (layer.installed) {
                if (layer.kind == CompatToolPrune.Kind.PROTON && !layer.isDefault) {
                    SecondaryButton(stringResource(R.string.compat_layers_set_default), enabled = !busy, compact = true) {
                        val problem = CompatLayersState.setDefault(context, layer.id)
                        if (problem == null) { CompatLayersState.result = layer.id; CompatLayersState.problem = null }
                        else CompatLayersState.problem = problem
                    }
                }
                SecondaryButton(stringResource(R.string.compat_layers_remove), enabled = !busy && !sessionRunning, compact = true) {
                    CompatLayersState.remove(context, layer.id)
                }
            } else {
                PrimaryButton(stringResource(R.string.compat_layers_install), enabled = !busy, compact = true) {
                    CompatLayersState.install(context, layer.id)
                }
            }
        }
    }
}

/** Asked before a game starts when the Proton it uses (or the runtime that Proton needs) is missing. */
@Composable
internal fun CompatMissingDialog() {
    val prompt = CompatLayersState.prompt ?: return
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val pal = LocalPalette.current
    val names = prompt.missing.map { it.layer.display }.distinct()
    val body = stringResource(R.string.compat_missing_body, prompt.gameName, names.firstOrNull().orEmpty())
    val dependency = prompt.missing.firstOrNull { it.becauseOf != null }?.layer
    GlideAlertDialog(
        onDismissRequest = { CompatLayersState.dismissPrompt(false, context) },
        confirmButton = { FocusText(stringResource(R.string.compat_missing_install), pal.signal) { CompatLayersState.dismissPrompt(true, context) } },
        dismissButton = { FocusText(stringResource(R.string.compat_missing_cancel), colors.onBackground) { CompatLayersState.dismissPrompt(false, context) } },
        title = { Text(stringResource(R.string.compat_missing_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(body, color = colors.onBackground, fontSize = 14.sp)
                if (dependency != null) Text(stringResource(R.string.compat_missing_dep, dependency.display), color = colors.onSurfaceVariant, fontSize = 13.sp)
            }
        },
    )
}

/** First-run step: "Install recommended" (ARM64 Proton + sniper) or "Skip for now"; nothing is installed silently. */
@Composable
internal fun OnboardingRecommendedActions() {
    val context = LocalContext.current
    if (Onboarding.facts.value.proton) return
    val busy = CompatLayersState.busyId != null
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.onboarding_install_recommended_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(stringResource(R.string.onboarding_install_recommended), enabled = !busy, compact = true) {
                CompatLayersState.refresh(context)
                CompatLayersState.installRecommended(context) { error ->
                    if (error == null) { Onboarding.finish(Onboarding.Step.PROTON); Onboarding.recheck(context) } else Onboarding.fail(Onboarding.Step.PROTON, error)
                }
            }
            SecondaryButton(stringResource(R.string.onboarding_skip_proton), enabled = !busy, compact = true) {
                CompatLayers.setSkipped(context, true)
                Onboarding.recheck(context)
            }
        }
        val percent = CompatLayersState.percent
        val stage = CompatLayersState.stage
        LaunchedEffect(busy, stage, percent) { if (busy && stage != null) Onboarding.report(Onboarding.Step.PROTON, stage, percent) }
        if (busy && stage != null) {
            val status = if (percent >= 0) stringResource(R.string.compat_layers_installing_pct, stage, percent)
            else stringResource(R.string.compat_layers_installing, stage)
            Text(status, color = MaterialTheme.colorScheme.onBackground, fontSize = 13.sp,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite; contentDescription = status })
        }
    }
}
