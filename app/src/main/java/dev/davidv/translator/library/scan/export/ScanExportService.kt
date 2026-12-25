package dev.davidv.translator.library.scan.export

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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * Foreground service (`dataSync`) that keeps a long scan export alive while the user leaves the
 * app. The export itself runs in [ScanExportRunner]; this service only follows its progress in a
 * notification with a Cancel action and, when the export ends, replaces it with a notification
 * that says the PDF is ready or could not be made. A cancelled export leaves no notification: the
 * user asked for it.
 *
 * The service stops itself once every export it follows has ended. If the process dies meanwhile,
 * the session returns to a draft at the next start and nothing is restarted (`START_NOT_STICKY`).
 */
class ScanExportService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val followed = LinkedHashMap<String, Job>()
  private var inForeground = false

  private val runner: ScanExportRunner get() = (application as TranslatorApplication).scanExports

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(
    intent: Intent?,
    flags: Int,
    startId: Int,
  ): Int {
    val sessionId = intent?.getStringExtra(EXTRA_SESSION)
    when {
      sessionId == null -> stopIfIdle()
      intent.action == ACTION_CANCEL -> cancel(runner, sessionId)
      else -> follow(sessionId)
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  private fun follow(sessionId: String) {
    ensureChannel(this)
    // startForegroundService requires startForeground soon, whatever the export's state is.
    val first = runner.current(sessionId) as? ExportProgress.Page ?: ExportProgress.Page(0, 0, ExportStage.PROCESSING)
    startInForeground(progressNotification(sessionId, first))
    if (followed[sessionId]?.isActive == true) return
    followed[sessionId] =
      scope.launch {
        val last =
          runner
            .progress(sessionId)
            .filterNotNull()
            .onEach { progress ->
              if (progress is ExportProgress.Page) notify(this@ScanExportService, foregroundId(), progressNotification(sessionId, progress))
            }.first { it !is ExportProgress.Page }
        finished(sessionId, last)
      }
  }

  private fun finished(
    sessionId: String,
    last: ExportProgress,
  ) {
    followed.remove(sessionId)
    resultNotification(this, last)?.let { notify(this, resultId(sessionId), it) }
    stopIfIdle()
  }

  private fun stopIfIdle() {
    if (followed.values.any { it.isActive }) return
    if (inForeground) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        stopForeground(STOP_FOREGROUND_REMOVE)
      } else {
        @Suppress("DEPRECATION")
        stopForeground(true)
      }
      inForeground = false
    }
    stopSelf()
  }

  private fun startInForeground(notification: Notification) {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        startForeground(foregroundId(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
      } else {
        startForeground(foregroundId(), notification)
      }
      inForeground = true
    } catch (e: RuntimeException) {
      // The system may refuse a foreground start (for example from the background on newer
      // releases); the export still runs in the app and its screen still shows the progress.
      Log.w(TAG, "Foreground start refused: ${e.javaClass.simpleName}")
    }
  }

  private fun progressNotification(
    sessionId: String,
    progress: ExportProgress.Page,
  ): Notification {
    val stage =
      getString(
        when (progress.stage) {
          ExportStage.PROCESSING -> R.string.scan_stage_processing
          ExportStage.RECOGNIZING -> R.string.scan_stage_recognizing
          ExportStage.WRITING -> R.string.scan_stage_writing
          ExportStage.VERIFYING -> R.string.scan_stage_verifying
        },
      )
    val builder =
      NotificationCompat
        .Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.document_scanner)
        .setContentTitle(getString(R.string.scan_export_notification))
        .setContentIntent(openApp(this))
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
    if (progress.cancelling) {
      // Stopping waits for the native step in progress; the notification says so and offers no
      // second Cancel.
      builder.setContentText(getString(R.string.scan_export_cancelling)).setProgress(0, 0, true)
    } else if (progress.total > 0) {
      val shown = (progress.index + 1).coerceAtMost(progress.total)
      builder.setContentText(getString(R.string.scan_progress, shown, progress.total, stage))
      builder.setProgress(progress.total, progress.index.coerceIn(0, progress.total), false)
    } else {
      builder.setContentText(stage).setProgress(0, 0, true)
    }
    // Once the PDF is being checked or added to the library, or the export is stopping, Cancel is gone.
    if (ScanExportRunner.stoppable(progress)) {
      val cancel =
        PendingIntent.getService(
          this,
          sessionId.hashCode(),
          Intent(this, ScanExportService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_SESSION, sessionId),
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
      builder.addAction(0, getString(R.string.scan_cancel), cancel)
    }
    return builder.build()
  }

  companion object {
    private const val TAG = "ScanExportService"
    private const val CHANNEL_ID = "scan_export"
    private const val ACTION_FOLLOW = "dev.davidv.translator.action.FOLLOW_SCAN_EXPORT"
    private const val ACTION_CANCEL = "dev.davidv.translator.action.CANCEL_SCAN_EXPORT"
    private const val EXTRA_SESSION = "session_id"
    private const val FOREGROUND_ID = 1004
    private const val RESULT_ID_BASE = 0x5CA0000

    /** Starts the service for the running export of [sessionId]; see [ExportForeground]. */
    fun foreground(context: Context): ExportForeground =
      ExportForeground { sessionId ->
        val intent = Intent(context, ScanExportService::class.java).setAction(ACTION_FOLLOW).putExtra(EXTRA_SESSION, sessionId)
        try {
          ContextCompat.startForegroundService(context, intent)
          true
        } catch (e: RuntimeException) {
          // Refused while the app is in the background; the export goes on in the app and the
          // runner tries again with its next progress.
          Log.w(TAG, "Scan export service not started: ${e.javaClass.simpleName}")
          false
        }
      }

    /**
     * What the notification's Cancel action does: stops the export of [sessionId] in [runner], so
     * the session returns to a draft with its pages. Returns whether it was stopped.
     */
    fun cancel(
      runner: ScanExportRunner,
      sessionId: String,
    ): Boolean = runner.cancel(sessionId)

    /**
     * The notification shown when an export followed by the service ended with [last]: the PDF is
     * ready or could not be made. Null for a cancelled export. The book title can name a private
     * paper, so on a locked screen only a version without the title shows.
     */
    internal fun resultNotification(
      context: Context,
      last: ExportProgress,
    ): Notification? {
      val (title, text) =
        when (last) {
          is ExportProgress.Done -> {
            val result = last.result
            val text =
              when {
                result.alreadyInLibrary -> context.getString(R.string.scan_already_in_library)
                result.bookId != null -> context.getString(R.string.scan_export_in_library, result.title)
                else -> context.getString(R.string.scan_export_file_only)
              }
            context.getString(R.string.scan_export_ready) to text
          }
          is ExportProgress.Failed ->
            if (last.reason == ExportFailure.CANCELLED) return null else context.getString(R.string.scan_export_failed) to null
          is ExportProgress.Page -> return null
        }
      ensureChannel(context)
      val public =
        NotificationCompat
          .Builder(context, CHANNEL_ID)
          .setSmallIcon(R.drawable.document_scanner)
          .setContentTitle(title)
          .build()
      return NotificationCompat
        .Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.document_scanner)
        .setContentTitle(title)
        .apply { text?.let { setContentText(it).setStyle(NotificationCompat.BigTextStyle().bigText(it)) } }
        .setContentIntent(openApp(context))
        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setPublicVersion(public)
        .setAutoCancel(true)
        .build()
    }

    private fun foregroundId(): Int = FOREGROUND_ID

    private fun resultId(sessionId: String): Int = RESULT_ID_BASE + (sessionId.hashCode() and 0xFFFF)

    /** Brings the app's task to the front as it was left, so the export screen shows its result. */
    private fun openApp(context: Context): PendingIntent {
      val launch =
        context.packageManager.getLaunchIntentForPackage(context.packageName)
          ?: Intent().setPackage(context.packageName)
      launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      return PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun notify(
      context: Context,
      id: Int,
      notification: Notification,
    ) {
      try {
        NotificationManagerCompat.from(context).notify(id, notification)
      } catch (e: SecurityException) {
        // Notifications are not allowed; the export screen still shows the progress and result.
        Log.w(TAG, "Notification not shown: ${e.javaClass.simpleName}")
      }
    }

    private fun ensureChannel(context: Context) {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
      val manager = context.getSystemService(NotificationManager::class.java) ?: return
      if (manager.getNotificationChannel(CHANNEL_ID) != null) return
      manager.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, context.getString(R.string.scan_export_channel), NotificationManager.IMPORTANCE_LOW).apply {
          setShowBadge(false)
        },
      )
    }
  }
}
