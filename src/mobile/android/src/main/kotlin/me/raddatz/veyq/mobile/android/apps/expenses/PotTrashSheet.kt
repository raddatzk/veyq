package me.raddatz.veyq.mobile.android.apps.expenses

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.raddatz.veyq.mobile.android.R
import me.raddatz.veyq.mobile.android.core.AppModel
import me.raddatz.veyq.mobile.android.core.LocalPalette
import me.raddatz.veyq.mobile.android.core.joined
import me.raddatz.veyq.mobile.android.core.language
import me.raddatz.veyq.mobile.android.core.money
import me.raddatz.veyq.mobile.android.core.piece
import me.raddatz.veyq.mobile.android.core.role
import me.raddatz.veyq.mobile.android.core.say
import me.raddatz.veyq.mobile.expenses.PotModel
import me.raddatz.veyq.mobile.expenses.PotTrash
import me.raddatz.veyq.mobile.expenses.PotView
import me.raddatz.veyq.mobile.words.Shown

/**
 * A Pot's trash (ADR 0163 decision 4; the web's `PotTrashPanel`), drawn from core's [PotTrash] as a sheet the header's
 * Trash opens: its deleted entries newest deleted first, each with its line and amount, the day it was deleted and until
 * which day it can be restored — or that it no longer can (days, not moments: cr-object-trash decision 5e). *Restore* sits
 * on the row where core offers it (a writer, within the window); a `READ` guest sees the rows without it. It erases
 * nothing: no *Delete forever*. Tapping a row opens the entry with its history ([DeletedEntrySheet]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PotTrashSheet(trash: PotTrash, view: PotView, pot: PotModel.State, model: AppModel, onClose: () -> Unit) {
    val palette = LocalPalette.current
    val st by trash.state.collectAsStateWithLifecycle()
    var viewing by remember { mutableStateOf<PotTrash.Row?>(null) }
    val language = language()
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).testTag("pot-trash")) {
            Text(stringResource(R.string.trash_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.padding(4.dp))
            Text(say(st.hint), style = MaterialTheme.typography.bodyMedium, color = role(palette.muted))
            Spacer(Modifier.padding(6.dp))
            val rows = st.rows
            when {
                st.failed -> Text(stringResource(R.string.trash_load_failed), color = role(palette.danger))
                rows == null -> CircularProgressIndicator(Modifier.padding(16.dp).align(Alignment.CenterHorizontally))
                rows.isEmpty() -> Text(stringResource(R.string.trash_empty), color = role(palette.muted), modifier = Modifier.padding(vertical = 12.dp))
                else -> LazyColumn {
                    items(rows, key = { it.id }) { r ->
                        val e = r.entry.row
                        Column(Modifier.fillMaxWidth().clickable { viewing = r }.padding(vertical = 10.dp).testTag("pot-trash-row")) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(e.title ?: stringResource(R.string.pot_transfer), fontWeight = FontWeight.SemiBold)
                                    Text(r.entry.line.map { piece(it) }.joined(), style = MaterialTheme.typography.bodySmall, color = role(palette.muted))
                                }
                                e.amount?.let { Text(money(it, view.currency, view.minorUnits), fontWeight = FontWeight.SemiBold) }
                            }
                            // the day it was deleted, then until when it can be restored or that it no longer can
                            val window = listOfNotNull(
                                r.deletedAt?.let { stringResource(R.string.trash_deleted_on, Shown.dayOf(it, language)) },
                                r.window?.let { w -> r.purgeAfter?.let { say(w, Shown.dayOf(it, language)) } },
                            )
                            if (window.isNotEmpty()) Text(window.joined(), style = MaterialTheme.typography.bodySmall, color = role(palette.muted))
                            if (st.errorRow == r.id) st.error?.let { Text(say(it), style = MaterialTheme.typography.bodySmall, color = role(palette.danger)) }
                            if (r.restorable) Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                TextButton(onClick = { model.expenses.restoreFromTrash(r.id) }, enabled = st.busy == null) {
                                    Text(stringResource(R.string.trash_restore))
                                }
                            }
                        }
                        HorizontalDivider(color = role(palette.line))
                    }
                }
            }
        }
    }
    viewing?.let { r -> DeletedEntrySheet(view, pot, model, r.entry.row, r.expired) { viewing = null } }
}
