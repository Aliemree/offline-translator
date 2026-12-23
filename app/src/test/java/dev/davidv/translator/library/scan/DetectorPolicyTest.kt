package dev.davidv.translator.library.scan

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
