package dev.davidv.translator.audit

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.davidv.translator.audit.LayoutRules.descendants
import dev.davidv.translator.audit.LayoutRules.label

/** What a screen reader user meets on one node. */
enum class A11yRule {
  /**
   * A control whose layout slot is under 48 × 48 dp: the larger of its semantic bounds and its
   * layout node's size. The layout size counts every outer modifier, padding included, so the rule
   * proves the slot a control takes, not its touch area; a small clickable inside outer padding
   * passes. Material's minimum interactive size is such a slot, and Compose extends the touch area
   * into it.
   */
  TOUCH_TARGET_UNDER_48DP,

  /** A control a screen reader reaches but cannot name: no text, no description. */
  MISSING_LABEL,

  /** A control that cannot be used but is not marked as disabled, so it is announced as usable. */
  DISABLED_STATE_MISSING,
}

data class A11yFinding(
  val node: String,
  val rule: A11yRule,
)

/**
 * Accessibility rules checked on a merged semantics tree, the tree a screen reader walks: every
 * control is one node that carries the text and description of its children.
 *
 * A control is a node a screen reader can act on: clickable, long-clickable, toggleable,
 * editable or adjustable. It must take at least 48 × 48 dp of the layout: its own size, or the
 * space its layout node reserves around a smaller drawn control (Material's minimum interactive
 * size), which Compose's touch handling extends the control's touch area into. It must also have a
 * name. A node that announces itself as a control (a
 * button, checkbox, switch, radio button, tab or list role, or a toggle state) but offers no action
 * must be marked disabled, or the reader says it can be used and a double tap does nothing.
 */
object A11yAudit {
  private const val MIN_TOUCH_DP = 48f

  /** Rounding a measured size may lose before it counts as under the minimum. */
  private const val TOLERANCE_DP = 0.5f

  fun check(root: SemanticsNode): List<A11yFinding> {
    val density = root.layoutInfo.density.density
    return root.descendants().flatMap { node -> check(node, density) }
  }

  private fun check(
    node: SemanticsNode,
    density: Float,
  ): List<A11yFinding> {
    val c = node.config
    val out = mutableListOf<A11yFinding>()
    val disabled = c.contains(SemanticsProperties.Disabled)
    val acts = node.isControl()
    if (acts && !disabled && node.isShown() && node.isSmall(density)) {
      out += A11yFinding("${node.describe()} ${node.sizeDp(density)}", A11yRule.TOUCH_TARGET_UNDER_48DP)
    }
    if ((acts || node.claimsControl()) && !node.hasName()) {
      out += A11yFinding(node.describe(), A11yRule.MISSING_LABEL)
    }
    if (node.claimsControl() && !acts && !disabled) {
      out += A11yFinding(node.describe(), A11yRule.DISABLED_STATE_MISSING)
    }
    return out
  }

  private fun SemanticsNode.isControl(): Boolean {
    val c = config
    return c.contains(SemanticsActions.OnClick) ||
      c.contains(SemanticsActions.OnLongClick) ||
      c.contains(SemanticsActions.SetProgress) ||
      c.contains(SemanticsProperties.EditableText)
  }

  /** The node says it is a control: a control role or a toggle state. */
  private fun SemanticsNode.claimsControl(): Boolean {
    val c = config
    val role = c.getOrNull(SemanticsProperties.Role)
    return role in CONTROL_ROLES || c.contains(SemanticsProperties.ToggleableState)
  }

  private fun SemanticsNode.hasName(): Boolean {
    val c = config
    val text = c.getOrNull(SemanticsProperties.Text)?.any { it.text.isNotBlank() } == true
    val description = c.getOrNull(SemanticsProperties.ContentDescription)?.any { it.isNotBlank() } == true
    val edit = c.getOrNull(SemanticsProperties.EditableText)?.text?.isNotBlank() == true
    return text || description || edit
  }

  /** At least part of the node is drawn; a node scrolled fully away is checked where it shows. */
  private fun SemanticsNode.isShown(): Boolean = boundsInWindow.width > 0f && boundsInWindow.height > 0f

  /** The layout slot rule of [A11yRule.TOUCH_TARGET_UNDER_48DP]; outer padding counts toward the slot. */
  private fun SemanticsNode.isSmall(density: Float): Boolean {
    val min = (MIN_TOUCH_DP - TOLERANCE_DP) * density
    val width = maxOf(size.width, layoutInfo.width)
    val height = maxOf(size.height, layoutInfo.height)
    return width < min || height < min
  }

  private fun SemanticsNode.sizeDp(density: Float): String {
    val width = maxOf(size.width, layoutInfo.width) / density
    val height = maxOf(size.height, layoutInfo.height) / density
    return "${width.toInt()}×${height.toInt()} dp"
  }

  /** The node's label, or for a node without one its role, state and place, to find it by. */
  private fun SemanticsNode.describe(): String {
    val name = label()
    if (hasName() || config.contains(SemanticsProperties.TestTag)) return name
    val role = config.getOrNull(SemanticsProperties.Role)
    val state = config.getOrNull(SemanticsProperties.ToggleableState)
    val progress = config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
    val b = boundsInWindow
    val parts = listOfNotNull(name, role?.let { "rol=$it" }, state?.let { "durum=$it" }, progress?.let { "aralık=${it.range}" })
    val keys = config.map { it.key.name }.sorted().joinToString(",")
    return parts.joinToString(" ") + " @(${b.left.toInt()},${b.top.toInt()}) {$keys}"
  }

  private val CONTROL_ROLES =
    setOf(Role.Button, Role.Checkbox, Role.Switch, Role.RadioButton, Role.Tab, Role.DropdownList)
}
