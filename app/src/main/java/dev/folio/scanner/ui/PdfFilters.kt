package dev.folio.scanner.ui

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.folio.scanner.pdf.PdfUtility
import dev.folio.scanner.pdf.UtilityPage
import dev.folio.scanner.processing.Enhancement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Empty selection means every page. Draft settings never touch the session until Apply. */
@Composable
internal fun PdfFilters(
    id: String, pages: List<UtilityPage>, selected: Set<String>, utility: PdfUtility,
    dismiss: () -> Unit, apply: (List<UtilityPage>) -> Unit
) {
    val targets = remember(pages, selected) {
        pages.indices.filter { selected.isEmpty() || pages[it].id in selected }
    }
    if (targets.isEmpty()) {
        LaunchedEffect(Unit) { dismiss() }
        return
    }
    var all by rememberSaveable { mutableStateOf(targets.size == pages.size) }
    var index by rememberSaveable { mutableIntStateOf(targets.first()) }
    val indices = remember(all, targets, pages.size) { if (all) pages.indices.toList() else targets }
    val position = indices.indexOf(index).coerceAtLeast(0)
    val pageIndex = indices[position]
    val page = pages[pageIndex]
    val edits = rememberFilterEdits(id, pages[targets.first()].enhancement.encode())
    var before by rememberSaveable { mutableStateOf(false) }
    var adjust by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(edits.value) { before = false }
    val recipe = edits.settings
    val mixed = remember(pages, indices) {
        indices.any { pages[it].enhancement != pages[indices.first()].enhancement }
    }
    val count = indices.size
    val scope = when {
        count == 1 -> "page ${pageIndex + 1}"
        all -> "all $count pages"
        else -> "$count selected pages"
    }
    val density = LocalDensity.current
    var supported by remember(page.id) { mutableStateOf<Boolean?>(null) }
    var failed by remember(page.id) { mutableStateOf(false) }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        CompositionLocalProvider(LocalDensity provides density) {
        Scaffold(topBar = {
            FolioTopBar(title = { AdaptiveName("Filters", style = MaterialTheme.typography.titleLarge, lines = 1) },
                navigationIcon = { IconButton(dismiss) { Icon(Icons.Outlined.Close, "Cancel filters") } },
                actions = {
                    TextButton({ edits.apply(Enhancement()); before = false }) { Text("Reset") }
                    FilterHistoryControls(edits, enabled = true)
                })
        }) { padding ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                val landscape = maxWidth > maxHeight
                val preview = @Composable { modifier: Modifier ->
                    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.weight(1f).fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                            key(page.id) {
                                var image by remember { mutableStateOf<Bitmap?>(null) }
                                var loading by remember { mutableStateOf(false) }
                                val filter = if (before) Enhancement() else recipe
                                LaunchedEffect(filter) {
                                    supported = null
                                    failed = false
                                    loading = true
                                    // Coalesce dial drags and serialize with gallery rendering.
                                    if (image != null && adjust) delay(75)
                                    try {
                                        var changed = false
                                        image = utility.preview(id, page.copy(enhancement = filter), 1080, true) { changed = it }
                                        if (filter != Enhancement()) supported = changed
                                    } catch (cancel: CancellationException) { throw cancel }
                                    catch (_: Exception) { failed = true; image = null }
                                    loading = false
                                }
                                image?.let { Image(it.asImageBitmap(), "Filter preview page ${pageIndex+1}", Modifier.fillMaxSize()) }
                                if (loading) LinearProgressIndicator(Modifier.align(Alignment.BottomCenter))
                                if (failed) Text("Preview unavailable. Try another page or reset filters.")
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                            Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
                                if (count > 1) IconButton({ index = indices[position - 1] }, enabled = position > 0) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous preview")
                                }
                                Text("Page ${pageIndex + 1}", style = MaterialTheme.typography.labelLarge)
                                if (count > 1) IconButton({ index = indices[position + 1] }, enabled = position < count - 1) {
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next preview")
                                }
                            }
                            FilterChip(
                                selected = before,
                                onClick = { before = !before },
                                label = { Text(if (before) "After" else "Before") },
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                        }
                    }
                }
                val controls = @Composable { modifier: Modifier ->
                    Column(modifier, verticalArrangement = Arrangement.Bottom) {
                        FolioActionTray {
                            val scroll = key(adjust) { rememberScrollState() }
                            Column(Modifier.weight(1f, fill = false).filterScrollIndicator(scroll)
                                .verticalScroll(scroll).padding(horizontal = 4.dp)) {
                                if (adjust) EnhancementDials(edits, true)
                                else {
                                    FilterPicker(edits, showHistory = false, capsule = true)
                                    if (targets.size < pages.size) {
                                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                            value = all, role = Role.Checkbox, onValueChange = { all = it; index = targets.first() }
                                        ).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Checkbox(all, onCheckedChange = null)
                                            Text("Apply to all pages", style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                    if (recipe.activePresets.isNotEmpty()) {
                                        Text(recipe.activePresets.joinToString(" + "),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary)
                                    }
                                    val hint = when {
                                        supported == false -> "No matching images or colors on this page. It will stay unchanged."
                                        mixed -> "This replaces the different filters on $scope."
                                        else -> "Combine filters on scans. Black & White and Grayscale also adjust basic PDF colors."
                                    }
                                    Text(hint, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ adjust = !adjust; before = false; edits.commit() }) { Text(if (adjust) "Filters" else "Adjust") }
                                Button(enabled = !failed && (count > 1 || supported != false || page.enhancement != Enhancement()), onClick = {
                                    apply(pages.map { if (all || it.id in selected) it.copy(enhancement = recipe) else it })
                                }, modifier = Modifier.weight(1f)) { Text("Apply to $scope", textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                            }
                        }
                    }
                }
                if (landscape) Row(Modifier.fillMaxSize()) {
                    preview(Modifier.weight(1f))
                    controls(Modifier.weight(1f).fillMaxHeight())
                } else Column(Modifier.fillMaxSize()) {
                    preview(Modifier.weight(1f))
                    controls(Modifier.fillMaxWidth().heightIn(max = this@BoxWithConstraints.maxHeight * .55f))
                }
            }
        }
        }
    }
}
