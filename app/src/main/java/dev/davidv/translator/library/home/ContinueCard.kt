package dev.davidv.translator.library.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.ui.Cover

/**
 * The last book read, with its progress and one large "Continue reading" button. At large type
 * ([compact]) the cover and the small "Continue" label go, the title keeps two lines and the
 * button comes before the progress, so the button stays on the first screen. The button's
 * accessible name adds the title, so a screen reader tells it apart from the narration bar's.
 */
@Composable
fun ContinueCard(
  book: ContinueBook,
  compact: Boolean,
  onContinue: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  val progressText = stringResource(R.string.library_pages_progress, book.pageLabel, book.pageCount, book.progressPercent)
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    modifier = modifier.fillMaxWidth().testTag("home-continue-card"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      if (compact) {
        Title(book.title)
        ContinueButton(book, onContinue)
        Progress(progressText, book.progressPercent)
      } else {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
          Cover(book.coverFile, Modifier.size(72.dp, 104.dp))
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
              stringResource(R.string.home_continue),
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
            )
            Title(book.title)
            Progress(progressText, book.progressPercent)
          }
        }
        ContinueButton(book, onContinue)
      }
    }
  }
}

@Composable
private fun Title(title: String) {
  Text(
    title,
    style = MaterialTheme.typography.titleLarge,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
    modifier = Modifier.semantics { heading() },
  )
}

@Composable
private fun Progress(
  text: String,
  percent: Int,
) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(text, style = MaterialTheme.typography.titleMedium)
    // The text above says the same; the bar is decoration for sighted readers.
    LinearProgressIndicator(
      progress = { percent / 100f },
      modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
    )
  }
}

@Composable
private fun ContinueButton(
  book: ContinueBook,
  onContinue: (String) -> Unit,
) {
  val label = stringResource(R.string.home_continue_reading)
  val name = stringResource(R.string.home_continue_reading_named, book.title)
  Button(
    onClick = { onContinue(book.bookId) },
    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("home-continue"),
  ) {
    Icon(painterResource(R.drawable.play_arrow), contentDescription = null)
    Spacer(Modifier.width(8.dp))
    Text(
      label,
      style = MaterialTheme.typography.titleMedium,
      modifier = Modifier.clearAndSetSemantics { contentDescription = name },
    )
  }
}
