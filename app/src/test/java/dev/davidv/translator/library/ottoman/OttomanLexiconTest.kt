package dev.davidv.translator.library.ottoman

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.bindings.OcrWordSpan
import uniffi.bindings.OtaSentence
import uniffi.bindings.QuoteKind
import uniffi.bindings.TokenOverride
import uniffi.bindings.UserLexEntry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** An engine that reads nothing and answers [hit] for every page. */
private class StubSentences(
  private val hit: Float = 0f,
) : OtaSentences {
  override fun sentence(
    text: String,
    ocr: List<OcrWordSpan>,
    overrides: List<TokenOverride>,
    quoteOff: Boolean,
  ): OtaSentence = OtaSentence(emptyList(), "", emptyList(), "", emptyList(), emptyList(), QuoteKind.NONE)

  override fun setUserLexicon(entries: List<UserLexEntry>) = Unit

  override val lexiconVersion: String = ""

  override fun hitRate(words: List<String>): Float = hit
}

class OttomanLexiconTest {
  private val base = File("unused")

  @Test
  fun anEngineOpenedAcrossAReloadIsNotKept() {
    val before = StubSentences() to LexiconState.MISSING
    val after = StubSentences() to LexiconState.INSTALLED
    val entered = CountDownLatch(1)
    val gate = CountDownLatch(1)
    var opens = 0
    val lexicon =
      OttomanLexicon(
        base,
        LexiconOpener {
          opens++
          if (opens == 1) {
            entered.countDown()
            gate.await(5, TimeUnit.SECONDS)
            before
          } else {
            after
          }
        },
      )
    var first: OtaSentences? = null
    val reader = thread { first = lexicon.engine() }
    assertTrue(entered.await(5, TimeUnit.SECONDS))

    lexicon.reload()
    gate.countDown()
    reader.join(5_000)

    assertSame(before.first, first)
    assertSame(after.first, lexicon.engine())
    assertEquals(LexiconState.INSTALLED, lexicon.state())
    assertEquals(2, opens)
  }

  @Test
  fun theGateHearsTheLexiconOnlyWhenAPackIsInstalled() {
    var state = LexiconState.MISSING
    val lexicon = OttomanLexicon(base, LexiconOpener { StubSentences(hit = 0.25f) to state })

    assertNull(lexicon.installedHitRate())

    state = LexiconState.INSTALLED
    lexicon.reload()
    val hitRate = lexicon.installedHitRate()

    assertNotNull(hitRate)
    assertEquals(0.25f, hitRate!!(listOf("کتاب")), 0f)
  }
}
