package com.niro.chat.ui.settings

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.niro.chat.R
import com.niro.chat.ui.components.NiroDivider
import com.niro.chat.ui.components.NiroIconButton
import com.niro.chat.ui.components.NiroRow
import com.niro.chat.ui.components.NiroTonalButton
import com.niro.chat.ui.theme.NiroSpacing
import com.niro.chat.ui.theme.NiroTypography
import com.niro.tool.builtin.SkillLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Skills Manager: what is installed, what each one says, and where the instructions stop.
 *
 * The list never loads a body; opening one reads that one file. Import accepts a SKILL.md, checks it
 * through [SkillLibrary.install], and refuses anything without a name. Nothing on this screen runs a
 * script from a skill directory, and no tool can either.
 */
@Composable
fun SkillsManagerScreen(
    library: SkillLibrary,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var skills by remember { mutableStateOf(library.skills()) }
    var opened by remember { mutableStateOf<Pair<String, String>?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) { readDocument(context, uri) }
            if (text == null) {
                snackbar.showSnackbar(context.getString(R.string.niro_skills_read_error))
            } else {
                val result = withContext(Dispatchers.IO) { library.install(text) }
                result.fold(
                    onSuccess = { skill ->
                        skills = library.skills()
                        snackbar.showSnackbar(context.getString(R.string.niro_skills_installed_snack, skill.name))
                    },
                    onFailure = { error ->
                        snackbar.showSnackbar(error.message ?: context.getString(R.string.niro_skills_invalid_doc))
                    },
                )
            }
        }
    }

    SettingsPageScaffold(
        title = stringResource(R.string.niro_settings_skills),
        onBack = onBack,
        snackbar = snackbar,
        testTag = "settings.skills",
    ) {
        SettingsGroup(stringResource(R.string.niro_skills_installed_header, skills.size)) {
            if (skills.isEmpty()) {
                Text(
                    text = stringResource(R.string.niro_skills_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(NiroSpacing.lg),
                )
            } else {
                val noDesc = stringResource(R.string.niro_skills_no_desc)
                skills.forEachIndexed { index, skill ->
                    if (index > 0) NiroDivider()
                    NiroRow(
                        title = skill.name,
                        supporting = skill.description.ifBlank { noDesc },
                        leadingIcon = Icons.Filled.Extension,
                        trailing = {
                            NiroIconButton(
                                icon = Icons.Filled.Delete,
                                contentDescription = stringResource(R.string.niro_skills_remove_desc, skill.name),
                                onClick = {
                                    if (library.remove(skill.name)) {
                                        skills = library.skills()
                                        if (opened?.first == skill.name) opened = null
                                        scope.launch {
                                            snackbar.showSnackbar(context.getString(R.string.niro_skills_removed_snack, skill.name))
                                        }
                                    } else {
                                        scope.launch {
                                            snackbar.showSnackbar(context.getString(R.string.niro_skills_remove_error, skill.name))
                                        }
                                    }
                                },
                            )
                        },
                        onClick = {
                            val body = when (val read = library.body(skill.name)) {
                                is SkillLibrary.Body.Refused -> read.reason
                                is SkillLibrary.Body.Text -> read.markdown
                            }
                            opened = if (opened?.first == skill.name) null else skill.name to body.take(MAX_PREVIEW)
                        },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(NiroSpacing.lg),
                horizontalArrangement = Arrangement.spacedBy(NiroSpacing.md),
            ) {
                NiroTonalButton(
                    text = stringResource(R.string.niro_skills_import_button),
                    onClick = { picker.launch(arrayOf("*/*")) },
                )
            }
        }

        SettingsGroup(stringResource(R.string.niro_skills_instructions_header)) {
            val preview = opened
            if (preview == null) {
                Text(
                    text = stringResource(R.string.niro_skills_instructions_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(NiroSpacing.lg),
                )
            } else {
                Column(modifier = Modifier.padding(NiroSpacing.lg)) {
                    Text(
                        text = preview.first,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = preview.second,
                        style = NiroTypography.toolOutput,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = NiroSpacing.sm),
                    )
                }
            }
        }
    }
}

private const val MAX_PREVIEW = 4_000

private const val MAX_SKILL_BYTES = 256 * 1024

/** Reads a picked document as UTF-8 text, capped so a mistake cannot load a whole disk image. */
private fun readDocument(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { stream ->
        val bytes = stream.readNBytesCompat(MAX_SKILL_BYTES)
        if (bytes.isEmpty()) null else String(bytes, Charsets.UTF_8)
    }
}.getOrNull()

private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(8 * 1024)
    var total = 0
    while (true) {
        val read = read(chunk)
        if (read < 0) break
        total += read
        if (total > limit) break
        out.write(chunk, 0, read)
    }
    return out.toByteArray()
}
