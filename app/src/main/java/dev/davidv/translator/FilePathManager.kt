package dev.davidv.translator

import android.content.Context
import android.os.Build
import android.os.Environment
import dev.davidv.translator.storage.scratchDir
import kotlinx.coroutines.flow.StateFlow
import java.io.File

class FilePathManager(
  val context: Context,
  private val settingsFlow: StateFlow<AppSettings>,
) {
  private val baseDir: File
    get() =
      if (settingsFlow.value.useExternalStorage) {
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
          val ext = context.getExternalFilesDir(null)
          ext ?: context.filesDir
        } else {
          val documentsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
          File(documentsDir, context.packageName).also { dir ->
            if (!dir.exists()) {
              dir.mkdirs()
            }
          }
        }
      } else {
        context.filesDir
      }

  fun currentBaseDir(): File = baseDir

  /** Under the shareable scratch directory, so "Open" can hand the file to a viewer app. */
  fun getTranslatedDocumentsDir(): File =
    File(scratchDir(context), "translated_documents").also { dir ->
      if (!dir.exists()) {
        dir.mkdirs()
      }
    }

  fun getDataDir(): File = File(baseDir, "bin")

  fun getDictionariesDir(): File = File(baseDir, "dictionaries")

  fun getAdblockDir(): File = File(baseDir, "adblock")

  fun getDictionaryFile(language: Language): File = File(getDictionariesDir(), "${language.dictionaryCode}.dict")

  fun getCatalogFile(): File = File(baseDir, "index_v7.json")

  fun getMucabFile(): File = File(getDataDir(), "mucab.bin")
}
