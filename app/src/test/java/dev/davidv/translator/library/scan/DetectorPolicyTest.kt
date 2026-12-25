package dev.davidv.translator.library.scan

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DetectorPolicyTest {
  @Test
  fun verifiedLicenseUsesModelOnlyWhenPackIsInstalled() {
    val policy = DetectorPolicy(weightsLicenseVerified = true)
    assertTrue(policy.useModel(packInstalled = true))
    assertFalse(policy.useModel(packInstalled = false))
    assertTrue(policy.offerPack())
  }

  @Test
  fun unverifiedLicenseNeverUsesModelOrOffersPack() {
    val policy = DetectorPolicy(weightsLicenseVerified = false)
    assertFalse(policy.useModel(packInstalled = true))
    assertFalse(policy.useModel(packInstalled = false))
    assertFalse(policy.offerPack())
  }

  @Test
  fun productionPolicyFollowsTheRecordedLicenseDecision() {
    assertFalse(DetectorPolicy.DOC_ALIGNER_WEIGHTS_LICENSE_VERIFIED)
    assertFalse(DetectorPolicy.PRODUCTION.offerPack())
    assertFalse(DetectorPolicy.PRODUCTION.useModel(packInstalled = true))
  }

  /**
   * The detector pack has no row in the language manager, so no screen may use or offer it on
   * its own: every check of the installed pack goes through the policy, which is off until the
   * weights' licence is verified.
   */
  @Test
  fun everyUseOfTheDetectorPackGoesThroughThePolicy() {
    val root = listOf("src/main/java", "app/src/main/java").map(::File).first(File::isDirectory)
    val raw = Regex("""supportInstalledByKind\(\s*"doc_detect"""")
    val offenders =
      root
        .walkTopDown()
        .filter { it.extension == "kt" }
        .filter { raw.containsMatchIn(it.readText()) }
        .map { it.name }
        .toList()
    assertTrue("Unchecked detector pack use in $offenders", offenders.isEmpty())
  }
}
