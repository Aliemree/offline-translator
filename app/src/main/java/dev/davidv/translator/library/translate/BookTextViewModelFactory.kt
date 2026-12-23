package dev.davidv.translator.library.translate

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.reader.ReaderPreferences
import dev.davidv.translator.library.text.OcrQualityPack
import java.io.File

/**
 * Factory of the pane view model of [bookId] with [pageCount] pages. Page text, translation and
 * language come from the application's shared [dev.davidv.translator.library.BookTextServices];
 * the quality pack is fetched through the download manager.
 */
fun BookTextViewModel.Companion.factory(
  bookId: String,
  pageCount: Int,
): ViewModelProvider.Factory =
  viewModelFactory {
    initializer {
      val app = this[APPLICATION_KEY] as TranslatorApplication
      val preferences = ReaderPreferences(app)
      val catalog = app.catalogRepository
      BookTextViewModel(
        bookId = bookId,
        pageCount = pageCount,
        text = app.bookText.access(bookId),
        settingsDao = OkumaHaneDatabase.get(app).bookSettingsDao(),
        enqueueOcrQualityPack = { app.downloadManager.enqueue(DownloadRequest.OcrQuality) },
        ocrQualityInstalled = { OcrQualityPack.models(catalog.currentIndexJson(), File(catalog.catalog.value.baseDir)) != null },
        ocrPromptDone = { preferences.ocrPromptDone(bookId) },
        markOcrPromptDone = { preferences.markOcrPromptDone(bookId) },
        savedStateHandle = createSavedStateHandle(),
      )
    }
  }
