package dev.davidv.translator.library.scan

import dev.davidv.translator.SupportKind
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
   * No screen may use or install the detector pack on its own: every check of the installed pack
   * and every download plan for it, by the "doc_detect" name or by its constant, sits on a line
   * that goes through the policy (`useModel`) or hands the check to a view model that asks the
   * policy first (`detectPackInstalled`). The policy is off until the weights' licence is verified.
   */
  @Test
  fun everyUseOfTheDetectorPackGoesThroughThePolicy() {
    val root = listOf("src/main/java", "app/src/main/java").map(::File).first(File::isDirectory)
    val check = Regex("""(?:supportInstalledByKind|planSupportDownloadByKind)\(\s*(?:"doc_detect"|(?:\w+\.)?DOC_DETECT_KIND)""")
    val gated = Regex("""useModel\(|detectPackInstalled\s*=|offerPack\(""")
    val offenders =
      root
        .walkTopDown()
        .filter { it.extension == "kt" }
        .flatMap { file ->
          file.readLines().mapIndexedNotNull { i, line ->
            "${file.name}:${i + 1}".takeIf { check.containsMatchIn(line) && !gated.containsMatchIn(line) }
          }
        }
        .toList()
    assertTrue("Unchecked detector pack use at $offenders", offenders.isEmpty())
  }

  /**
   * The language manager installs support packs only through [SupportKind]; while the licence is
   * not verified the detector pack has no kind there, so no row or download path can offer it.
   */
  @Test
  fun theLanguageManagerHasNoDetectorPackWhileTheLicenceIsUnverified() {
    if (DetectorPolicy.DOC_ALIGNER_WEIGHTS_LICENSE_VERIFIED) return
    assertFalse(SupportKind.entries.any { it.wire == DetectorPolicy.DOC_DETECT_KIND })
  }
}
