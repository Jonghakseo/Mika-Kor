// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.skills.ui

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.core.learn.skills.SkillFetch
import com.wangzan101.mika.core.learn.skills.SkillOrigin
import com.wangzan101.mika.memory.ui.MemoryViewModel
import com.wangzan101.mika.ui.components.*
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.settings.ui.models.edit

/**
 * Skill market: one source the user fills in (a GitHub repository `owner/repo[@tag]`, a link to a directory in a repository, or any zip link);
 * reading, choosing, previewing and adding all go through the same "Import a skill" flow; the repository's default branch is whatever GitHub reports, main is not hard-coded.
 */
@Composable
internal fun SkillMarketScreen(vm: MemoryViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("skill_market", Context.MODE_PRIVATE) }
    var repo by remember { mutableStateOf(prefs.getString("repo", null).orEmpty()) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }

    val sourceRow: @Composable () -> Unit = {
        GroupLabel(stringResource(R.string.market_source))
        GroupCard {
            ListRow(null, repo.ifEmpty { "owner/repository" }, first = true, onClick = { editing = true }) { RowChevron() }
        }
    }
    if (repo.isBlank()) {
        SubPage(stringResource(R.string.market_title), onBack) { sourceRow() }
    } else key(repo, refresh) {
        SkillImportScreen(vm, onBack, stringResource(R.string.market_title), autoSource = repo, autoKind = SkillOrigin.KIND_MARKET, header = sourceRow)
    }
    if (editing) {
        var value by rememberSaveable { mutableStateOf(repo) }
        MikaDialog(onDismissRequest = { editing = false }, title = { Text(stringResource(R.string.market_source)) },
            text = { MikaTextField(value, { value = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("GitHub") }, placeholder = { Text("owner/repository") }) },
            confirmButton = { TextButton({
                repo = value.trim()
                prefs.edit().putString("repo", repo).apply()
                editing = false
                refresh++
            }, enabled = validSource(value.trim())) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton({ editing = false }) { Text(stringResource(R.string.cancel)) } })
    }
}

private fun validSource(v: String) = SkillFetch.github(v) != null || v.startsWith("https://")
