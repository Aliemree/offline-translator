package dev.davidv.translator.library.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The home pack card: it offers the pair and the voice before a pair is installed; once the pair
 * the user downloaded from it is installed, it says so and keeps the Turkish voice offer until
 * the user closes it.
 */
class HomePackOfferTest {
  private val pair = PackDownload(30_000_000L)
  private val voice = PackDownload(63_000_000L)

  @Test
  fun beforeAPairIsInstalledBothOffersShow() {
    assertEquals(PackOffer(pair, voice), homePackOffer(pairReady = false, pair, voice, pairInstalledHere = false))
  }

  @Test
  fun pairInstalledFromTheCardConfirmsAndKeepsTheVoiceOffer() {
    assertEquals(
      PackOffer(pair = null, voice = voice, installed = true),
      homePackOffer(pairReady = true, pair, voice, pairInstalledHere = true),
    )
    // With a Turkish voice already installed the card still confirms the pair.
    assertEquals(
      PackOffer(pair = null, voice = null, installed = true),
      homePackOffer(pairReady = true, pair, null, pairInstalledHere = true),
    )
  }

  @Test
  fun aPairInstalledElsewhereShowsOnlyAVoiceDownloadInProgress() {
    assertNull(homePackOffer(pairReady = true, pair, voice, pairInstalledHere = false))
    val running = voice.copy(progress = 0.4f)
    assertEquals(PackOffer(pair = null, voice = running), homePackOffer(pairReady = true, pair, running, pairInstalledHere = false))
  }
}
