package dev.davidv.translator.ui.screens

import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R

/**
 * The language manager's title bar: the screen's name and a back arrow, so the screen can be left
 * without the system Back gesture, which not every reader knows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanguageManagerTopBar(onBack: () -> Unit) {
  TopAppBar(
    title = { Text(stringResource(R.string.settings_language_packs), maxLines = 2, overflow = TextOverflow.Ellipsis) },
    navigationIcon = {
      IconButton(
        onClick = onBack,
        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("language-manager-back"),
      ) {
        Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back))
      }
    },
    modifier = Modifier.testTag("language-manager-top-bar"),
  )
}
