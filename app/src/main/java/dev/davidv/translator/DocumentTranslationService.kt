/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.system.measureTimeMillis

data class PdfPhaseProgress(
  // Text translation is a smooth fraction; the image and raster passes are
  // real, in-order item counts. `textTotal` (page count) is kept for the
  // combined-progress weighting and the page-count display.
  val textFraction: Float = 0f,
  val textTotal: Int,
  val imageCurrent: Int = 0,
  val imageTotal: Int,
  val rasterCurrent: Int = 0,
  val rasterTotal: Int,
)

data class DocumentTranslationServiceState(
  val taskId: Long,
  val fileName: String,
  val fileSizeBytes: Long,
  val outputPath: String? = null,
  val errorMessage: String? = null,
  @StringRes val progressLabelRes: Int = R.string.doc_progress_preparing,
  // Set once a PdfPlan event arrives. While non-null the UI renders
  // three labelled progress bars (text pages / images / raster
  // pages); each phase ticks its own counter. Null for non-PDF
  // (odt/txt) flows where the legacy single-bar fields drive the UI.
  val pdfPhases: PdfPhaseProgress? = null,
  // Non-PDF (txt/odt/epub) text-translation completion fraction in [0, 1].
  val progressFraction: Float? = null,
) {
  val isTranslating: Boolean
    get() = outputPath == null && errorMessage == null
}

class DocumentTranslationService : Service() {
  private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
  private var translationJob: Job? = null

  // The cancel flag of the run that started last. Each run keeps its own flag, so a run started
  // right after a cancel cannot clear the cancel an earlier run still has to see.
  @Volatile private var activeCancel: AtomicBoolean? = null

  companion object {
    private const val ACTION_START = "dev.davidv.translator.action.START_DOCUMENT_TRANSLATION"
    private const val ACTION_CANCEL = "dev.davidv.translator.action.CANCEL_DOCUMENT_TRANSLATION"
    private const val EXTRA_TASK_ID = "task_id"
    private const val EXTRA_INPUT_PATH = "input_path"
    private const val EXTRA_OUTPUT_PATH = "output_path"
    private const val EXTRA_FILE_NAME = "file_name"
    private const val EXTRA_FILE_SIZE_BYTES = "file_size_bytes"
    private const val EXTRA_FROM_CODE = "from_code"
    private const val EXTRA_TO_CODE = "to_code"
    private const val EXTRA_DELETE_AFTER_LOAD = "delete_after_load"
    private const val EXTRA_TRANSLATE_PDF_IMAGES = "translate_pdf_images"
    private const val EXTRA_TXT_LAYOUT_REFLOW = "txt_layout_reflow"
    private const val EXTRA_TXT_WRAP_COLUMNS = "txt_wrap_columns"

    private const val CHANNEL_ID = "document_translation"
    private const val NOTIFICATION_ID = 1002

    private val _documentTranslationState = MutableStateFlow<DocumentTranslationServiceState?>(null)
    val documentTranslationState: StateFlow<DocumentTranslationServiceState?> = _documentTranslationState.asStateFlow()

    fun startTranslation(
      context: Context,
      inputPath: String,
      outputPath: String,
      displayName: String,
      sizeBytes: Long,
      from: Language,
      to: Language,
      deleteAfterLoad: Boolean,
      translatePdfImages: Boolean,
      txtLayout: TxtLayoutChoice,
    ) {
      val taskId = System.currentTimeMillis()
      _documentTranslationState.value =
        DocumentTranslationServiceState(
          taskId = taskId,
          fileName = displayName,
          fileSizeBytes = sizeBytes,
        )

      val intent =
        Intent(context, DocumentTranslationService::class.java).apply {
          action = ACTION_START
          putExtra(EXTRA_TASK_ID, taskId)
          putExtra(EXTRA_INPUT_PATH, inputPath)
          putExtra(EXTRA_OUTPUT_PATH, outputPath)
          putExtra(EXTRA_FILE_NAME, displayName)
          putExtra(EXTRA_FILE_SIZE_BYTES, sizeBytes)
          putExtra(EXTRA_FROM_CODE, from.code)
          putExtra(EXTRA_TO_CODE, to.code)
          putExtra(EXTRA_DELETE_AFTER_LOAD, deleteAfterLoad)
          putExtra(EXTRA_TRANSLATE_PDF_IMAGES, translatePdfImages)
          putExtra(EXTRA_TXT_LAYOUT_REFLOW, txtLayout is TxtLayoutChoice.Reflow)
          putExtra(EXTRA_TXT_WRAP_COLUMNS, (txtLayout as? TxtLayoutChoice.Reflow)?.wrapColumns ?: -1)
        }
      ContextCompat.startForegroundService(context, intent)
    }

    fun dismiss(context: Context) {
      _documentTranslationState.value = null
      NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    fun cancel(context: Context) {
      _documentTranslationState.value = null
      NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
      val intent =
        Intent(context, DocumentTranslationService::class.java).apply {
          action = ACTION_CANCEL
        }
      context.startService(intent)
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(
    intent: Intent?,
    flags: Int,
    startId: Int,
  ): Int {
    if (intent?.action == ACTION_CANCEL) {
      cancelDocumentTranslation()
      return START_NOT_STICKY
    }
    if (intent?.action != ACTION_START) return START_NOT_STICKY
    val request = intent.toTranslationRequest() ?: return START_NOT_STICKY

    ensureChannel()
    val cancelled = AtomicBoolean(false)
    activeCancel = cancelled
    startForegroundCompat(buildNotification(request.initialState()))

    translationJob?.cancel()
    translationJob =
      serviceScope.launch {
        translateDocument(request, cancelled)
      }

    return START_NOT_STICKY
  }

  override fun onDestroy() {
    translationJob?.cancel()
    serviceScope.cancel()
    super.onDestroy()
  }

  private suspend fun translateDocument(
    request: DocumentTranslationRequest,
    cancelRequested: AtomicBoolean,
  ) {
    val app = application as TranslatorApplication
    val inputFile = File(request.inputPath)
    val outputFile = File(request.outputPath)
    // The engine writes to a file of this run only; the output name is taken only on success, so
    // a cancelled or failed run never leaves part of a file there or replaces an earlier result.
    val partialFile = partialOutputFile(outputFile, request.taskId)
    try {
      val catalog = app.catalogRepository.catalog.value
      val from = catalog.languageByCode(request.fromCode) ?: throw IllegalStateException("Source language unavailable")
      val to = catalog.languageByCode(request.toCode) ?: throw IllegalStateException("Target language unavailable")

      updateState(request.taskId) {
        it.copy(progressLabelRes = R.string.doc_progress_preparing, progressFraction = null)
      }

      var result: Result<String>? = null
      val elapsedMs =
        measureTimeMillis {
          result =
            app.translationCoordinator.translateDocumentPath(
              inputPath = request.inputPath,
              outputPath = partialFile.absolutePath,
              from = from,
              to = to,
              translatePdfImages = request.translatePdfImages,
              txtLayout = request.txtLayout,
              onProgress = { progress ->
                updateProgress(request.taskId, progress)
              },
              isCancelled = { cancelRequested.get() },
            )
        }
      Log.i(
        "DocumentTranslationService",
        "${if (cancelRequested.get()) "Cancelled" else "Translated"} task ${request.taskId} from ${from.code} to ${to.code} in ${elapsedMs}ms",
      )

      if (cancelRequested.get()) return
      if (!coroutineContext.isActive) return

      requireNotNull(result)
        .mapCatching {
          publishOutput(partialFile, outputFile)?.absolutePath
            ?: throw IllegalStateException(getString(R.string.doc_translation_failed))
        }
        .onSuccess { outputPath ->
          updateState(request.taskId) {
            it.copy(
              outputPath = outputPath,
              errorMessage = null,
              progressLabelRes = R.string.doc_progress_translated,
              progressFraction = 1f,
              pdfPhases =
                it.pdfPhases?.let { p ->
                  p.copy(
                    textFraction = 1f,
                    imageCurrent = p.imageTotal,
                    rasterCurrent = p.rasterTotal,
                  )
                },
            )
          }
        }.onFailure { error ->
          // The engine's text may be English or name a file; it stays in the log.
          Log.e("DocumentTranslationService", "Document translation failed", error)
          updateState(request.taskId) {
            it.copy(errorMessage = getString(R.string.doc_translation_failed))
          }
        }
    } catch (e: Exception) {
      if (cancelRequested.get()) {
        Log.i("DocumentTranslationService", "Cancelled task ${request.taskId}")
        return
      }
      Log.e("DocumentTranslationService", "Document translation failed", e)
      updateState(request.taskId) {
        it.copy(errorMessage = getString(R.string.doc_translation_failed))
      }
    } finally {
      removeWorkFiles(inputFile, partialFile, request.deleteAfterLoad)
      documentTranslationState.value?.let { state ->
        if (state.taskId == request.taskId) {
          updateNotification(state)
        }
      }
      removeForegroundNotification()
      stopSelf()
    }
  }

  private fun cancelDocumentTranslation() {
    activeCancel?.set(true)
    // Push the cancel into the engine so slimt's workers abort the in-flight
    // single-batch translation within ~one batch (the `isCancelled` flag is
    // only polled at coarse pre-phase checkpoints now).
    (application as TranslatorApplication).translationCoordinator.cancelDocumentTranslation()
    _documentTranslationState.value = null
    removeForegroundNotification()
  }

  private fun updateProgress(
    taskId: Long,
    progress: DocumentTranslationProgress,
  ) {
    updateState(taskId) { current ->
      when (progress) {
        DocumentTranslationProgress.Preparing ->
          current.copy(
            progressLabelRes = R.string.doc_progress_preparing,
          )
        is DocumentTranslationProgress.PdfPlan ->
          current.copy(
            progressLabelRes = R.string.doc_progress_translating,
            pdfPhases =
              PdfPhaseProgress(
                textTotal = progress.textPages,
                imageTotal = progress.imageXobjects,
                rasterTotal = progress.rasterPages,
              ),
          )
        is DocumentTranslationProgress.TranslatingText ->
          if (current.pdfPhases != null) {
            current.copy(
              progressLabelRes = R.string.doc_progress_translating,
              pdfPhases = current.pdfPhases.copy(textFraction = progress.fraction),
            )
          } else {
            current.copy(
              progressLabelRes = R.string.doc_progress_translating,
              progressFraction = progress.fraction,
            )
          }
        is DocumentTranslationProgress.TranslatingImages ->
          current.copy(
            progressLabelRes = R.string.doc_progress_translating,
            pdfPhases =
              current.pdfPhases?.copy(
                imageCurrent = progress.current,
                imageTotal = progress.total,
              ),
          )
        is DocumentTranslationProgress.TranslatingRasterPages ->
          current.copy(
            progressLabelRes = R.string.doc_progress_translating,
            pdfPhases =
              current.pdfPhases?.copy(
                rasterCurrent = progress.current,
                rasterTotal = progress.total,
              ),
          )
        DocumentTranslationProgress.Writing ->
          current.copy(
            progressLabelRes = R.string.doc_progress_saving,
          )
      }
    }
  }

  private fun updateState(
    taskId: Long,
    transform: (DocumentTranslationServiceState) -> DocumentTranslationServiceState,
  ) {
    val current = documentTranslationState.value ?: return
    if (current.taskId != taskId) return
    val next = transform(current)
    _documentTranslationState.value = next
    updateNotification(next)
  }

  private fun buildNotification(state: DocumentTranslationServiceState): Notification {
    val openIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val openPendingIntent =
      PendingIntent.getActivity(
        this,
        0,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val notification =
      NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_translate_button)
        .setContentTitle(
          getString(
            if (state.isTranslating) R.string.doc_notif_translating else R.string.doc_notif_translated,
          ),
        )
        .setContentText(notificationText(state))
        .setContentIntent(openPendingIntent)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setOngoing(state.isTranslating)
        .setAutoCancel(!state.isTranslating)
        .setOnlyAlertOnce(true)

    if (state.isTranslating) {
      val phases = state.pdfPhases
      if (phases != null) {
        // Combine the three phases into one bar: the text pass contributes
        // `fraction × pages` page-equivalents alongside the real image/raster
        // counts.
        val total = phases.textTotal + phases.imageTotal + phases.rasterTotal
        if (total > 0) {
          val current =
            (phases.textFraction * phases.textTotal).toInt() +
              phases.imageCurrent +
              phases.rasterCurrent
          notification.setProgress(total, current.coerceIn(0, total), false)
        }
      } else {
        val fraction = state.progressFraction
        if (fraction != null) {
          notification.setProgress(1000, (fraction * 1000).toInt().coerceIn(0, 1000), false)
        }
      }
    }

    return notification.build()
  }

  private fun notificationText(state: DocumentTranslationServiceState): String {
    if (state.errorMessage != null) return state.errorMessage
    if (state.outputPath != null) return File(state.outputPath).name
    val phases = state.pdfPhases
    if (phases != null) {
      // One line with all three phases so pending work stays visible: text as
      // a percentage, image/raster as real counts.
      return listOf(
        getString(R.string.doc_notif_phase_text, (phases.textFraction * 100).toInt()),
        getString(R.string.doc_notif_phase_images, phases.imageCurrent, phases.imageTotal),
        getString(R.string.doc_notif_phase_raster, phases.rasterCurrent, phases.rasterTotal),
      ).joinToString("  •  ")
    }
    val fraction = state.progressFraction
    if (fraction != null) {
      return getString(R.string.doc_notif_progress_percent, (fraction * 100).toInt())
    }
    return getString(state.progressLabelRes)
  }

  private fun updateNotification(state: DocumentTranslationServiceState) {
    NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(state))
  }

  private fun startForegroundCompat(notification: Notification) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun removeForegroundNotification() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      stopForeground(STOP_FOREGROUND_REMOVE)
    } else {
      @Suppress("DEPRECATION")
      stopForeground(true)
    }
    NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
  }

  private fun ensureChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val nm = getSystemService(NotificationManager::class.java) ?: return
    if (nm.getNotificationChannel(CHANNEL_ID) != null) return
    val channel =
      NotificationChannel(
        CHANNEL_ID,
        getString(R.string.doc_notif_channel_name),
        NotificationManager.IMPORTANCE_LOW,
      ).apply {
        description = getString(R.string.doc_notif_channel_desc)
        setShowBadge(false)
      }
    nm.createNotificationChannel(channel)
  }

  private fun Intent.toTranslationRequest(): DocumentTranslationRequest? {
    val taskId = getLongExtra(EXTRA_TASK_ID, -1L)
    val inputPath = getStringExtra(EXTRA_INPUT_PATH)
    val outputPath = getStringExtra(EXTRA_OUTPUT_PATH)
    val fileName = getStringExtra(EXTRA_FILE_NAME)
    val fromCode = getStringExtra(EXTRA_FROM_CODE)
    val toCode = getStringExtra(EXTRA_TO_CODE)
    if (taskId < 0 || inputPath == null || outputPath == null || fileName == null || fromCode == null || toCode == null) {
      return null
    }
    val wrapColumns = getIntExtra(EXTRA_TXT_WRAP_COLUMNS, -1)
    val txtLayout =
      if (getBooleanExtra(EXTRA_TXT_LAYOUT_REFLOW, false)) {
        TxtLayoutChoice.Reflow(wrapColumns = wrapColumns.takeIf { it > 0 })
      } else {
        TxtLayoutChoice.Preserve
      }
    return DocumentTranslationRequest(
      taskId = taskId,
      inputPath = inputPath,
      outputPath = outputPath,
      fileName = fileName,
      fileSizeBytes = getLongExtra(EXTRA_FILE_SIZE_BYTES, -1L),
      fromCode = fromCode,
      toCode = toCode,
      deleteAfterLoad = getBooleanExtra(EXTRA_DELETE_AFTER_LOAD, false),
      translatePdfImages = getBooleanExtra(EXTRA_TRANSLATE_PDF_IMAGES, false),
      txtLayout = txtLayout,
    )
  }

  private fun DocumentTranslationRequest.initialState(): DocumentTranslationServiceState =
    DocumentTranslationServiceState(
      taskId = taskId,
      fileName = fileName,
      fileSizeBytes = fileSizeBytes,
    )
}

private data class DocumentTranslationRequest(
  val taskId: Long,
  val inputPath: String,
  val outputPath: String,
  val fileName: String,
  val fileSizeBytes: Long,
  val fromCode: String,
  val toCode: String,
  val deleteAfterLoad: Boolean,
  val translatePdfImages: Boolean,
  val txtLayout: TxtLayoutChoice,
)

/**
 * The file run [taskId] writes before its result becomes [output]: beside it, with the same
 * extension, and a name no other run uses.
 */
internal fun partialOutputFile(
  output: File,
  taskId: Long,
): File {
  val name = if (output.extension.isEmpty()) "${output.name}.part-$taskId" else "${output.nameWithoutExtension}.part-$taskId.${output.extension}"
  return File(output.parentFile, name)
}

/**
 * Moves a finished run's [partial] file to [output] in one rename, replacing an earlier result of
 * that name, and returns [output]; null when the rename failed. Both are in one folder, so the
 * rename is atomic on Android's file systems.
 */
internal fun publishOutput(
  partial: File,
  output: File,
): File? = output.takeIf { partial.renameTo(it) }

/**
 * Removes what a document translation leaves behind however it ended: the scratch copy of the
 * input when it was made for this run, and the run's [partial] output, which only a successful
 * run has already moved to its final name.
 */
internal fun removeWorkFiles(
  input: File,
  partial: File,
  deleteInput: Boolean,
) {
  if (deleteInput) input.delete()
  partial.delete()
}
