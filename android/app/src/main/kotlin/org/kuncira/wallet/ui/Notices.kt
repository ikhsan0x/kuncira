package org.kuncira.wallet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kuncira.core.Backup
import org.kuncira.wallet.R
import org.kuncira.wallet.WalletModel

/** What the wallet wants to tell, in the order in which it matters. */
enum class Notice {
    /** The only backup is on this phone. */
    ALONE,
    OFFLINE,
    /** A server does not answer. */
    SERVERS,
    /** There is a backup in the cloud, but none on paper. */
    PAPER;
    val urgent: Boolean get() = this != PAPER
}
val WalletModel.notices: List<Notice> get() = buildList {
    if (!data.paper && data.cloud != Backup.CLOUD) add(Notice.ALONE)
    if (!online) add(Notice.OFFLINE) else if (failing.isNotEmpty()) add(Notice.SERVERS)
    if (!data.paper && data.cloud == Backup.CLOUD) add(Notice.PAPER)
}

/** The bell on the green band, with the number of things that wait. */
@Composable
fun Bell(model: WalletModel, onClick: () -> Unit) = Box {
    val all = model.notices
    RoundAction(Icon.BELL, if (all.isEmpty()) say(R.string.notices) else say(R.string.notices_waiting, "n" to all.size), onClick, colors.onBand)
    if (all.isNotEmpty()) {
        // The label of the button says the number already.
        val urgent = all.any { it.urgent }
        Box(Modifier.align(Alignment.TopEnd).offset((-5).dp, 5.dp).background(colors.band, CircleShape).padding(2.dp).background(if (urgent) colors.dangerTint else colors.backupTint, CircleShape).sizeIn(18.dp, 18.dp).clearAndSetSemantics { }, Alignment.Center) {
            Say("${all.size}", style = Type.group.copy(fontSize = 12.sp, lineHeight = 16.sp), color = if (urgent) colors.danger else colors.backupText)
        }
    }
}

@Composable
fun Notices(model: WalletModel, go: (Screen) -> Unit, onBack: () -> Unit) = Page(say(R.string.notices), onBack) {
    val all = model.notices
    val known = model.oldest != null
    if (all.isEmpty()) Column(Modifier.padding(4.dp, 40.dp), Arrangement.spacedBy(12.dp)) {
        Glyph(Icon.CHECK, colors.link, 40.dp, 2.2f)
        Say(say(R.string.notices_none), Modifier.semantics { heading() }, Type.title.copy(fontSize = 24.sp, lineHeight = 30.sp))
        Say(say(R.string.notices_none_text), color = colors.textMuted)
    }
    for (notice in all) when (notice) {
        Notice.OFFLINE -> Note(say(if (known) R.string.offline else R.string.offline_empty), icon = Icon.OFF)
        Notice.SERVERS -> Note(say(R.string.rpc_failed, "networks" to listOfNames(model.failing.map { it.name })), bad = true) {
            TextAction(say(R.string.retry), { model.refresh() }, color = colors.danger)
            TextAction(say(R.string.change_server), { go(Screen.Servers) }, color = colors.danger)
        }
        Notice.ALONE, Notice.PAPER -> Note(say(if (notice == Notice.PAPER) R.string.paper_missing else R.string.paper_waiting), bad = notice.urgent, icon = Icon.LOCK) {
            TextAction(say(R.string.paper_go), { go(Screen.Seed) }, color = if (notice.urgent) colors.danger else colors.link)
        }
    }
}
