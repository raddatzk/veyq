package me.raddatz.veyq.mobile.android.apps.memories

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.raddatz.veyq.mobile.android.R
import me.raddatz.veyq.mobile.android.core.AppModel
import me.raddatz.veyq.mobile.android.core.LocalPalette
import me.raddatz.veyq.mobile.android.core.language
import me.raddatz.veyq.mobile.android.core.piece
import me.raddatz.veyq.mobile.android.core.role
import me.raddatz.veyq.mobile.android.core.say
import me.raddatz.veyq.mobile.memories.MediaTrash
import me.raddatz.veyq.mobile.words.Msg
import me.raddatz.veyq.mobile.words.Shown

/**
 * A Memory's or a chapter's media trash (ADR 0163 decisions 2 and 3; the web's *Trash* tab), drawn from core's [MediaTrash]
 * as a sheet the header's Trash opens: the trashed media newest deleted first as a grid of square tiles (the platform's
 * album grid, as the level's tiles) — a photo's or a video's thumbnail, a GPX track's or a music track's glyph with its
 * name —, each saying until which day it is kept (the server's window, `media_trash_until`). A tap selects a tile, a long
 * press offers *Restore* and *Delete forever* for that one; the bar under the grid acts on the selection. *Delete forever*
 * is asked first (core's `purging`); what core refused is named per reason above the grid until the sheet closes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaTrashSheet(trash: MediaTrash, model: AppModel, onClose: () -> Unit) {
    val palette = LocalPalette.current
    val st by trash.state.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp).testTag("media-trash")) {
            Text(stringResource(R.string.trash_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.padding(4.dp))
            Text(stringResource(R.string.media_trash_hint), style = MaterialTheme.typography.bodyMedium, color = role(palette.muted))
            Spacer(Modifier.padding(6.dp))
            // what the last restore or purge refused, one line per reason (core's `said`)
            for (line in st.said) Text(say(line), style = MaterialTheme.typography.bodySmall, color = role(palette.danger), modifier = Modifier.padding(bottom = 6.dp))
            val rows = st.rows
            when {
                st.failed && rows == null -> Text(stringResource(R.string.trash_load_failed), color = role(palette.danger))
                rows == null -> CircularProgressIndicator(Modifier.padding(16.dp).align(Alignment.CenterHorizontally))
                rows.isEmpty() -> Text(stringResource(R.string.trash_empty), color = role(palette.muted), modifier = Modifier.padding(vertical = 12.dp))
                else -> {
                    LazyVerticalGrid(
                        GridCells.Adaptive(TILE), Modifier.weight(1f, fill = false),
                        horizontalArrangement = Arrangement.spacedBy(GAP), verticalArrangement = Arrangement.spacedBy(GAP),
                    ) {
                        items(rows, key = { it.mediaId }) { row -> TrashTile(row, row.mediaId in st.selected, trash, model, enabled = !st.busy) }
                    }
                    SelectionBar(st, trash, model)
                }
            }
        }
    }
    st.purging?.let { ids ->
        AlertDialog(
            onDismissRequest = { trash.cancelPurge() },
            title = { Text(stringResource(R.string.trash_purge_confirm_title)) },
            text = { st.purgeQuestion?.let { Text(say(it)) } },
            confirmButton = {
                TextButton(onClick = { model.memories.mediaTrashAct { it.purge(ids) } }, modifier = Modifier.testTag("media-trash-purge-confirm")) {
                    Text(stringResource(R.string.trash_purge), color = role(palette.danger))
                }
            },
            dismissButton = { TextButton(onClick = { trash.cancelPurge() }) { Text(stringResource(R.string.trash_cancel)) } },
        )
    }
}

/** The bar under the grid: all or none selected, how many are, and *Restore* and *Delete forever* of the selection. */
@Composable
private fun SelectionBar(st: MediaTrash.State, trash: MediaTrash, model: AppModel) {
    val palette = LocalPalette.current
    val picked = st.selected.isNotEmpty() && !st.busy
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { trash.toggleAll() }, enabled = !st.busy) {
            Text(stringResource(if (st.allSelected) R.string.select_none else R.string.select_all))
        }
        if (st.selected.isNotEmpty()) Text(say(st.selectedCount), style = MaterialTheme.typography.bodySmall, color = role(palette.muted))
        Spacer(Modifier.weight(1f))
        if (st.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        TextButton(onClick = { model.memories.mediaTrashAct { it.restoreSelected() } }, enabled = picked, modifier = Modifier.testTag("media-trash-restore")) {
            Text(stringResource(R.string.trash_restore))
        }
        TextButton(onClick = { trash.askPurgeSelected() }, enabled = picked, modifier = Modifier.testTag("media-trash-purge")) {
            Text(stringResource(R.string.trash_purge), color = if (picked) role(palette.danger) else Color.Unspecified)
        }
    }
}

/**
 * One trashed medium: its thumbnail cropped to the square (a video marked as one), or the glyph of its kind with its name
 * where it has no picture of its own or the operator blocked it; selected, it is outlined and ticked. Under it the day it
 * is erased.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrashTile(row: MediaTrash.Row, selected: Boolean, trash: MediaTrash, model: AppModel, enabled: Boolean) {
    val palette = LocalPalette.current
    val picture by produceState<ImageBitmap?>(null, row.tile) {
        value = row.tile?.let { blob -> model.memories.mediaPicture(blob) { trash.tile(row.mediaId) } }
    }
    var menu by remember { mutableStateOf(false) }
    val title = piece(row.title)
    val shape = MaterialTheme.shapes.small
    Column(Modifier.testTag("media-trash-tile")) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).background(role(palette.line))
                .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
                .semantics { this.selected = selected }
                .combinedClickable(
                    enabled = enabled, onClickLabel = title, onClick = { trash.toggle(row.mediaId) },
                    onLongClickLabel = stringResource(R.string.node_more), onLongClick = { menu = true },
                ),
            contentAlignment = Alignment.Center,
        ) {
            val p = picture
            if (p != null) {
                Image(p, title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                if (row.kind == MediaTrash.Kind.VIDEO) Icon(Icons.Outlined.PlayCircle, null, tint = Color.White, modifier = Modifier.size(28.dp))
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(8.dp)) {
                    Icon(glyph(row), say(row.kind.word), tint = role(palette.muted))
                    // a medium without a picture says what it is called (its sealed name, else its kind's word)
                    if (!row.hasPicture) Text(
                        title, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
            if (selected) Icon(
                Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).background(MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.extraLarge),
            )
            DropdownMenu(menu, { menu = false }) {
                if (row.restorable) DropdownMenuItem(
                    text = { Text(stringResource(R.string.trash_restore)) },
                    onClick = { menu = false; model.memories.mediaTrashAct { it.restore(listOf(row.mediaId)) } },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.trash_purge), color = role(palette.danger)) },
                    onClick = { menu = false; trash.askPurge(listOf(row.mediaId)) },
                )
            }
        }
        row.purgeAfter?.let { until ->
            Text(
                say(Msg.MEDIA_TRASH_UNTIL, Shown.dayOf(until, language())), style = MaterialTheme.typography.labelSmall,
                color = role(palette.muted), maxLines = 1, modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** The glyph a tile without its picture shows: a track's route, a music track's note, a blocked medium's sign, else a picture. */
private fun glyph(row: MediaTrash.Row) = when {
    row.blocked -> Icons.Outlined.Block
    row.kind == MediaTrash.Kind.TRACK -> Icons.Outlined.Route
    row.kind == MediaTrash.Kind.MUSIC -> Icons.Outlined.MusicNote
    else -> Icons.Outlined.Image
}

/** A tile's least width in the trash's grid: three across on a phone, more on a wider screen. */
private val TILE = 104.dp
private val GAP = 6.dp
