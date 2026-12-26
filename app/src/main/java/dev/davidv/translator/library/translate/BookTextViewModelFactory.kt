package dev.davidv.translator.library.translate

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.ottoman.BookOttomanPane
import dev.davidv.translator.library.ottoman.OttomanDetectNote
import dev.davidv.translator.library.ottoman.OttomanPreferences
import dev.davidv.translator.library.reader.ReaderPreferences
import dev.davidv.translator.library.scan.recognize.Availability
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.runningFold
import uniffi.bindings.classifySentence

/**
 * Factory of the pane view model of [bookId] with [pageCount] pages; the pane starts on
 * [initialPage], the page the reader opens on. Page text, translation and
 * language come from the application's shared [dev.davidv.translator.library.BookTextServices];
 * the quality pack and the packs the pane offers are fetched through the download manager, whose
 * finished downloads tell the view model that installed packs changed.
 */
fun BookTextViewModel.Companion.factory(
  bookId: String,
  pageCount: Int,
  initialPage: Int = 0,
): ViewModelProvider.Factory =
  viewModelFactory {
    initializer {
      val app = this[APPLICATION_KEY] as TranslatorApplication
      val preferences = ReaderPreferences(app)
      val ottomanNote = OttomanDetectNote(app)
      BookTextViewModel(
        bookId = bookId,
        pageCount = pageCount,
        initialPage = initialPage,
        text = app.bookText.access(bookId),
        settingsDao = OkumaHaneDatabase.get(app).bookSettingsDao(),
        enqueueOcrQualityPack = { app.downloadManager.enqueue(DownloadRequest.OcrQuality) },
        ocrQualityInstalled = { app.ocrQualityModels() != null },
        ocrEngineReady = { app.bookEngine.ocrReady() },
        ocrPromptDone = { preferences.ocrPromptDone(bookId) },
        markOcrPromptDone = { preferences.markOcrPromptDone(bookId) },
        savedStateHandle = createSavedStateHandle(),
        packChanges = finishedDownloads(app.downloadManager.state),
        packs = CatalogPanePacks({ app.catalogRepository.catalog.value }, app.downloadManager),
        ottomanNoteShown = { ottomanNote.shown(bookId) },
        markOttomanNoteShown = { ottomanNote.markShown(bookId) },
        ottomanOcrMissing = { app.ottomanRecognizer.availability() != Availability.Ready },
        enqueueOttomanOcrPack = { app.downloadManager.enqueue(DownloadRequest.OttomanOcr) },
        quoteKind = { text -> classifySentence(text) },
        ottoman = BookOttomanPane(bookId, app.ottomanLayers, app.ottomanFixes, app.ottomanLexicon, app.ottomanLexiconChanges),
        ottomanPreferences = OttomanPreferences.of(app),
        madeByScanner = {
          val origin = OkumaHaneDatabase.get(app).bookDao().getById(bookId)?.origin?.let(BookOrigin::of)
          origin == BookOrigin.SCAN || origin == BookOrigin.HANDWRITING
        },
      )
    }
  }

/** Emits whenever a download leaves [state], that is once it has finished, failed or been cancelled. */
internal fun finishedDownloads(state: Flow<Map<DownloadId, DownloadStatus>>): Flow<Unit> =
  state
    .map { it.keys }
    .distinctUntilChanged()
    .runningFold(emptySet<DownloadId>() to emptySet<DownloadId>()) { (_, previous), now -> previous to now }
    .filter { (previous, now) -> (previous - now).isNotEmpty() }
    .map { }
