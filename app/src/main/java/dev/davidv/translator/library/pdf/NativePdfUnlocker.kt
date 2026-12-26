package dev.davidv.translator.library.pdf

import android.os.ParcelFileDescriptor
import android.util.Log
import uniffi.bindings.BookExtractException
import uniffi.bindings.PdfUnlockException
import uniffi.bindings.pdfNeedsPassword
import uniffi.bindings.pdfUnlock
import java.io.File

/**
 * [PdfUnlocker] on MuPDF. The decrypted copy is a file in [scratchDir] whose name is removed as
 * soon as it is written, so nothing names it and the kernel frees it when its descriptor closes
 * or the process ends. The descriptor is held by a [ParcelFileDescriptor], and every reader opens
 * the copy again through `/proc/self/fd/<fd>`, which the platform renderer and MuPDF both accept
 * as a file path. [scratchDir] lies in the app's private storage, which the device encrypts.
 */
class NativePdfUnlocker(
  private val scratchDir: File,
) : PdfUnlocker {
  override fun needsPassword(file: File): Boolean =
    try {
      pdfNeedsPassword(file.path)
    } catch (e: BookExtractException) {
      false
    }

  override fun unlock(
    file: File,
    password: String,
  ): UnlockResult =
    try {
      scratchDir.mkdirs()
      val descriptor = ParcelFileDescriptor.adoptFd(pdfUnlock(file.path, password, scratchDir.path))
      UnlockResult.Unlocked(DescriptorCopy(descriptor))
    } catch (e: PdfUnlockException.WrongPassword) {
      UnlockResult.WrongPassword
    } catch (e: PdfUnlockException) {
      // The reason names no password; it may name the file, which is the app's own book id.
      Log.w(TAG, "Password-protected PDF could not be opened: ${e.javaClass.simpleName}")
      UnlockResult.Failed
    }

  private class DescriptorCopy(
    private val descriptor: ParcelFileDescriptor,
  ) : UnlockedPdf {
    override val path: File = File("/proc/self/fd/${descriptor.fd}")

    override fun close() = descriptor.close()
  }

  private companion object {
    const val TAG = "NativePdfUnlocker"
  }
}
