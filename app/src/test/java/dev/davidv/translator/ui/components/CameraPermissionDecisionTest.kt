package dev.davidv.translator.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraPermissionDecisionTest {
  @Test
  fun everyStateMapsToItsScreen() {
    val table =
      listOf(
        Triple(true, false, false) to CameraPermissionUi.GRANTED,
        Triple(true, true, true) to CameraPermissionUi.GRANTED,
        Triple(true, false, true) to CameraPermissionUi.GRANTED,
        Triple(false, false, false) to CameraPermissionUi.REQUEST,
        Triple(false, true, false) to CameraPermissionUi.RATIONALE,
        Triple(false, true, true) to CameraPermissionUi.RATIONALE,
        Triple(false, false, true) to CameraPermissionUi.SETTINGS_ONLY,
      )
    for ((input, expected) in table) {
      val (granted, rationale, askedBefore) = input
      assertEquals(
        "granted=$granted rationale=$rationale asked=$askedBefore",
        expected,
        cameraPermissionUi(granted, rationale, askedBefore),
      )
    }
  }

  @Test
  fun allowStaysAvailableInEveryDeniedState() {
    assertEquals(listOf(CameraGateAction.ALLOW), cameraGateActions(CameraPermissionUi.REQUEST))
    assertEquals(listOf(CameraGateAction.ALLOW, CameraGateAction.OPEN_SETTINGS), cameraGateActions(CameraPermissionUi.RATIONALE))
    assertEquals(listOf(CameraGateAction.ALLOW, CameraGateAction.OPEN_SETTINGS), cameraGateActions(CameraPermissionUi.SETTINGS_ONLY))
    assertEquals(emptyList<CameraGateAction>(), cameraGateActions(CameraPermissionUi.GRANTED))
  }
}
