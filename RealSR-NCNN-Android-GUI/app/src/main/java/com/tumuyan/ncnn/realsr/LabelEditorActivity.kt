package com.tumuyan.ncnn.realsr

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.tumuyan.ncnn.realsr.ui.AppTheme
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.SnackbarResult
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.CallOutMenu
import top.yukonga.miuix.kmp.menu.OverlayIconDropdownMenu
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** One editable name is shared by every command variant of a model. */
data class ModelGroupItem(
    val model: String,
    val repItem: LabelItem,
    val fingerprints: List<String>,
    val customLabel: String,
)

private val LabelDraftSaver = mapSaver<Map<String, String>>(
    save = { it },
    restore = { saved -> saved.mapValues { (_, value) -> value as String } },
)

class LabelEditorActivity : ComponentActivity() {
    private lateinit var sp: SharedPreferences
    private val snackbarHostState = SnackbarHostState()

    private fun showSnackbar(text: String) {
        lifecycleScope.launch { snackbarHostState.showSnackbar(text) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        sp = getSharedPreferences("config", Activity.MODE_PRIVATE)
        val themeMode = sp.getInt("themeMode", 0)
        setContent { AppTheme(colorMode = themeMode) { LabelEditorScreen() } }
    }

    @Composable
    fun LabelEditorScreen() {
        val focusManager = LocalFocusManager.current
        val clm = remember {
            val extraPath = (sp.getString("extraPath", "") ?: "").trim()
            val extraCommand = (sp.getString("extraCommand", "") ?: "").trim()
            val classicalFilters = sp.getString("classicalFilters", getString(R.string.default_classical_filters)) ?: ""
            val magickFilters = sp.getString("magickFilters", getString(R.string.default_magick_filters)) ?: ""
            val presetLabels = resources.getStringArray(R.array.style_array)
            CommandListManager(
                presetLabels,
                extraPath,
                extraCommand,
                classicalFilters.split(Regex("\\s+")).toTypedArray(),
                magickFilters.split(Regex("\\s+")).toTypedArray(),
            ).also { it.loadCustomLabels(sp.getString("customLabels", "")) }
        }

        // 按模型名去重: 同一模型(不同倍率/参数)共享一条备注, 消除冗余
        val items = remember(clm) {
            val customMap = clm.getCustomLabelMap()
            val grouped = linkedMapOf<String, MutableList<LabelItem>>()
            for (i in 0 until clm.getCommandCount()) {
                val cmd = clm.getCommandAt(i)
                val fp = CommandListManager.commandFingerprint(cmd)
                val label = clm.defaultLabels[i]
                // 解析模型名(与主页三维选择一致), 同一模型的命令归为一组
                val model = parseLabelDims(label, cmd).first
                grouped.getOrPut(model) { mutableListOf() }
                    .add(LabelItem(cmd, fp, label, customMap[fp] ?: ""))
            }
            grouped.map { (model, list) ->
                val first = list.first()
                val note = list.firstNotNullOfOrNull { it.customLabel.ifEmpty { null } } ?: ""
                ModelGroupItem(model, first, list.map { it.fingerprint }, note)
            }
        }
        val initialLabels = remember(items) { items.associate { it.model to it.customLabel } }
        var edits by rememberSaveable(stateSaver = LabelDraftSaver) { mutableStateOf(initialLabels) }
        var baseline by rememberSaveable(stateSaver = LabelDraftSaver) { mutableStateOf(initialLabels) }
        var clearedLabels by rememberSaveable(stateSaver = LabelDraftSaver) {
            mutableStateOf<Map<String, String>>(emptyMap())
        }
        var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
        val dirty = edits != baseline
        val changedCount = items.count { edits[it.model] != baseline[it.model] }
        val requestClose: () -> Unit = {
            if (dirty) showDiscardDialog = true else finish()
        }
        BackHandler(enabled = dirty && !showDiscardDialog) { showDiscardDialog = true }

        fun expandedLabels(): Map<String, String> = buildMap {
            items.forEach { group ->
                val note = edits[group.model].orEmpty()
                if (note.isNotEmpty()) group.fingerprints.forEach { put(it, note) }
            }
        }
        val saveLabels: () -> Unit = {
            clm.setCustomLabelMap(expandedLabels())
            sp.edit().putString("customLabels", clm.toCustomLabelJson()).apply()
            baseline = edits.toMap()
            clearedLabels = emptyMap()
            focusManager.clearFocus()
            showSnackbar(getString(R.string.save_succeed))
        }
        val undoClear: () -> Unit = {
            if (clearedLabels.isNotEmpty()) {
                edits = clearedLabels
                clearedLabels = emptyMap()
            }
        }
        val copyAll: () -> Unit = {
            clm.setCustomLabelMap(expandedLabels())
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("label_config", clm.exportAllText()))
            showSnackbar(getString(R.string.label_copied))
        }
        val pasteAll: () -> Unit = {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()
            if (text.isNullOrBlank()) {
                showSnackbar(getString(R.string.label_clipboard_empty))
            } else {
                clm.setCustomLabelMap(expandedLabels())
                val count = clm.importFromText(text)
                val newMap = clm.getCustomLabelMap()
                edits = items.associate { group ->
                    group.model to (group.fingerprints.firstNotNullOfOrNull { fingerprint ->
                        newMap[fingerprint]?.takeIf { it.isNotEmpty() }
                    } ?: "")
                }
                clearedLabels = emptyMap()
                showSnackbar(resources.getQuantityString(R.plurals.label_imported, count, count))
            }
        }
        val clearAll: () -> Unit = {
            if (edits.values.any { it.isNotEmpty() }) {
                val previous = edits.toMap()
                val cleared = items.associate { it.model to "" }
                clearedLabels = previous
                edits = cleared
                lifecycleScope.launch {
                    val result = snackbarHostState.showSnackbar(
                        message = getString(R.string.label_cleared),
                        actionLabel = getString(R.string.ui_undo),
                    )
                    if (result == SnackbarResult.ActionPerformed && edits == cleared && clearedLabels == previous) {
                        undoClear()
                    }
                }
            }
        }

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = getString(R.string.label_editor_title),
                    navigationIcon = {
                        IconButton(onClick = requestClose) {
                            Symbol(MiuixIcons.Symbol.Back, getString(R.string.ui_back), tint = MiuixTheme.colorScheme.onBackground)
                        }
                    },
                    actions = {
                        OverlayIconDropdownMenu(
                            entry = DropdownEntry(
                                items = buildList {
                                    add(DropdownItem(text = getString(R.string.label_copy_all), onClick = copyAll))
                                    add(DropdownItem(text = getString(R.string.label_paste_all), onClick = pasteAll))
                                    add(DropdownItem(text = getString(R.string.label_clear_all), onClick = clearAll))
                                    add(DropdownItem(text = getString(R.string.ui_undo_clear), enabled = clearedLabels.isNotEmpty(), onClick = undoClear))
                                },
                            ),
                        ) {
                            Symbol(MiuixIcons.Symbol.CallOutMenu, getString(R.string.ui_label_actions), tint = MiuixTheme.colorScheme.onBackground)
                        }
                    },
                )
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(max = 840.dp)
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(bottom = 12.dp),
                    ) {
                        item(key = "description") {
                            SmallTitle(getString(R.string.label_editor_desc))
                            Text(
                                text = resources.getQuantityString(
                                    R.plurals.ui_labels_changed,
                                    changedCount,
                                    changedCount,
                                ),
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                            )
                        }
                        items(items, key = { it.model }) { item ->
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),
                            ) {
                                Text(
                                    text = item.model,
                                    style = MiuixTheme.textStyles.footnote1,
                                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp),
                                )
                                TextField(
                                    value = edits[item.model].orEmpty(),
                                    onValueChange = {
                                        edits = edits + (item.model to it)
                                        clearedLabels = emptyMap()
                                    },
                                    label = getString(R.string.label_custom_hint),
                                    useLabelAsPlaceholder = false,
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                )
                            }
                        }
                    }
                    Button(
                        onClick = saveLabels,
                        enabled = dirty,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                    ) { Text(getString(R.string.save)) }
                }
            }
            OverlayDialog(
                show = showDiscardDialog,
                title = getString(R.string.ui_unsaved_labels),
                summary = getString(R.string.ui_unsaved_labels_hint),
                onDismissRequest = { showDiscardDialog = false },
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    TextButton(
                        text = getString(R.string.ui_keep_editing),
                        onClick = { showDiscardDialog = false },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = getString(R.string.ui_discard),
                        onClick = { showDiscardDialog = false; finish() },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                    )
                }
            }
        }
    }
}
