package dev.davidv.translator.library.ottoman.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.ottoman.OtaMeaning
import uniffi.bindings.LexEntryView
import uniffi.bindings.Origin

/**
 * The origins of [entries] as the card names them, in record order: "Mixed origin" only when no
 * record names a single language, so an Arabic record and a mixed one read "Arabic", not
 * "Arabic + Mixed origin". An unknown origin is left out.
 */
internal fun cardOrigins(entries: List<LexEntryView>): List<Int> {
  val named = entries.mapNotNull { originName(it.origin) }.distinct()
  val single = named.filter { it != R.string.ota_origin_mix }
  return single.ifEmpty { named }
}

/** Source name of OkumaHane's own list of common words, as the engine names it. */
internal const val CLOSED_CLASS_SOURCE = "OkumaHane closed-class list"

/** The resource naming [origin], or null for an unknown origin, which the card leaves out. */
internal fun originName(origin: Origin): Int? =
  when (origin) {
    Origin.AR -> R.string.ota_origin_ar
    Origin.FA -> R.string.ota_origin_fa
    Origin.TR -> R.string.ota_origin_tr
    Origin.MIX -> R.string.ota_origin_mix
    Origin.UNKNOWN -> null
  }

/**
 * What the dictionary says about one word, as a bottom sheet: the word as written ([original],
 * right to left) with a close button, its Latin reading ([form]), and from [meaning]:
 * - [OtaMeaning.Found]: the stem the reading used when the word is no headword itself, the
 *   present-day words, the origin (several records join theirs, "Arabic + Persian"), each meaning
 *   and the sources by name; a record not checked against its source says so.
 * - [OtaMeaning.NotFound]: "Not in the dictionary", or, when no lexicon pack is installed, that the
 *   dictionary is missing, with [onGetPack] to get it when the pack is published.
 * - [OtaMeaning.Failed]: that the dictionary could not be read.
 * No meaning is made up. "Correct the reading" and "Change the equivalent" open the correction
 * sheet for the Latin or the present-day layer.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MeaningCard(
  form: String,
  original: String,
  meaning: OtaMeaning,
  onFixReading: () -> Unit,
  onChangeModern: () -> Unit,
  onDismiss: () -> Unit,
  onGetPack: (() -> Unit)? = null,
) {
  val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, modifier = Modifier.testTag("ota-meaning-card")) {
    Column(
      Modifier
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp)
        .padding(bottom = 16.dp)
        .navigationBarsPadding(),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
          original,
          style =
            MaterialTheme.typography.headlineSmall.copy(
              fontSize = MaterialTheme.typography.headlineSmall.fontSize * LocalOttomanScale.current,
              textDirection = TextDirection.Rtl,
              localeList = LocaleList("ar"),
            ),
          modifier = Modifier.weight(1f).semantics { heading() }.testTag("ota-card-original"),
        )
        IconButton(onClick = onDismiss, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("ota-card-close")) {
          Icon(Icons.Default.Close, contentDescription = stringResource(R.string.common_close))
        }
      }
      CardLine(stringResource(R.string.ota_card_latin), form, "ota-card-latin", turkish = true)
      when (meaning) {
        is OtaMeaning.Found -> Entries(meaning)
        is OtaMeaning.NotFound ->
          if (meaning.packMissing) {
            Note(stringResource(R.string.ota_card_no_pack), "ota-card-no-pack")
            if (onGetPack != null) {
              OutlinedButton(onClick = onGetPack, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-card-get-pack")) {
                Text(stringResource(R.string.ota_card_get_pack))
              }
            }
          } else {
            Note(stringResource(R.string.ota_card_missing), "ota-card-missing")
          }
        OtaMeaning.Failed -> Note(stringResource(R.string.ota_card_failed), "ota-card-failed")
      }
      FlowRow(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        OutlinedButton(onClick = onFixReading, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-card-fix")) {
          Text(stringResource(R.string.ota_fix_reading))
        }
        OutlinedButton(onClick = onChangeModern, modifier = Modifier.heightIn(min = 48.dp).testTag("ota-card-change-modern")) {
          Text(stringResource(R.string.ota_change_modern))
        }
      }
    }
  }
}

/** The lines of a found word: stem read by, present-day words, origin, meanings, sources. */
@Composable
private fun Entries(meaning: OtaMeaning.Found) {
  val entries = meaning.entries
  meaning.readAs?.let {
    val label = if (meaning.phrase) R.string.ota_card_read_in_phrase else R.string.ota_card_read_as
    CardLine(stringResource(label), it, "ota-card-read-as", turkish = true)
  }
  val modern = entries.flatMap { it.modern }.distinct()
  if (modern.isNotEmpty()) {
    CardLine(stringResource(R.string.ota_card_modern), modern.joinToString(", "), "ota-card-modern", turkish = true)
  }
  val origins = cardOrigins(entries).map { stringResource(it) }
  if (origins.isNotEmpty()) CardLine(stringResource(R.string.ota_card_origin), origins.joinToString(" + "), "ota-card-origin")
  val glosses = entries.map { it.gloss.trim() }.filter { it.isNotEmpty() }.distinct()
  glosses.forEachIndexed { i, gloss ->
    val text = if (glosses.size > 1) "${i + 1}. $gloss" else gloss
    CardLine(stringResource(R.string.ota_card_meaning), text, "ota-card-meaning-$i", turkish = true)
  }
  val closedClass = stringResource(R.string.ota_source_closed_class)
  val sources = entries.flatMap { it.sources }.distinct().map { if (it == CLOSED_CLASS_SOURCE) closedClass else it }
  if (sources.isNotEmpty()) CardLine(stringResource(R.string.ota_card_source), sources.joinToString(", "), "ota-card-source")
  if (entries.any {
      it.unverified
    }
  ) {
    Note(stringResource(R.string.ota_card_unverified), "ota-card-unverified", MaterialTheme.typography.bodyMedium)
  }
}

/** A plain note line of the card. */
@Composable
private fun Note(
  text: String,
  tag: String,
  style: TextStyle = MaterialTheme.typography.bodyLarge,
) {
  Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(tag))
}

/** "Label: value" on one wrapping line; a Turkish value is read by TalkBack in Turkish. */
@Composable
private fun CardLine(
  label: String,
  value: String,
  tag: String,
  turkish: Boolean = false,
) {
  Text(
    buildAnnotatedString {
      withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(label) }
      append(": ")
      if (turkish) withStyle(SpanStyle(localeList = LocaleList("tr"))) { append(value) } else append(value)
    },
    style = MaterialTheme.typography.bodyLarge,
    modifier = Modifier.fillMaxWidth().testTag(tag),
  )
}
