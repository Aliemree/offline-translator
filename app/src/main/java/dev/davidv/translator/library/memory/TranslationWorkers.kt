package dev.davidv.translator.library.memory

import android.system.ErrnoException
import android.system.Os
import android.util.Log

/**
 * Number of slimt translation worker threads. Each worker keeps its own scratch memory for as long
 * as the translation session lives, about 70 MB after a book page (measured on an emulator:
 * native heap +186 MB with one worker, +257 MB with two, +404 MB with four for the same pages).
 * A page is one batch of sentences, so extra workers rarely speed up book translation.
 */
object TranslationWorkers {
  /** Environment variable the native translation engine reads once, when the catalog opens. */
  const val ENV = "TRANSLATOR_WORKERS"

  /** Devices with at most this much RAM run [LOW_RAM_WORKERS] workers. */
  const val LOW_RAM_LIMIT_BYTES = 6L * 1024L * MIB

  const val LOW_RAM_WORKERS = 2

  /** Worker count for a device with [totalMemBytes] of RAM, or null to keep the engine default (4). */
  fun workersFor(totalMemBytes: Long): Int? = if (totalMemBytes in 1..LOW_RAM_LIMIT_BYTES) LOW_RAM_WORKERS else null

  /**
   * Sets [ENV] for a device with [totalMemBytes] of RAM. Must run before the catalog opens; a
   * value already present in the environment is kept.
   */
  fun limitFor(totalMemBytes: Long) {
    val workers = workersFor(totalMemBytes) ?: return
    try {
      Os.setenv(ENV, workers.toString(), false)
    } catch (e: ErrnoException) {
      // Without the limit the engine runs its default worker count; translation still works.
      Log.w("TranslationWorkers", "Could not limit translation workers", e)
    }
  }
}
