package dev.davidv.translator.library.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.ui.components.FittingAlertDialog

/**
 * Asks for the password of a protected book. The typed password lives only in this dialog's state
 * and goes to [onSubmit]; it is not saved, so the dialog keeps it across neither process death nor
 * a new opening. [wrongPassword] shows that the last password did not open the book, until the
 * reader types again. While [checking], the buttons wait and a progress mark shows.
 *
 * The field accepts paste, so a password manager's copy works. Every button is at least 48 dp.
 */
@Composable
fun PasswordDialog(
  wrongPassword: Boolean,
  checking: Boolean,
  onSubmit: (String) -> Unit,
  onCancel: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var password by remember { mutableStateOf("") }
  var visible by remember { mutableStateOf(false) }
  // The wrong-password message belongs to the password that was tried; editing it hides the message.
  var tried by remember { mutableStateOf<String?>(null) }
  val showWrong = wrongPassword && password == tried
  val focus = remember { FocusRequester() }
  val submit = {
    if (!checking && password.isNotEmpty()) {
      tried = password
      onSubmit(password)
    }
  }
  val wrongText = stringResource(R.string.password_wrong)

  FittingAlertDialog(
    onDismissRequest = { if (!checking) onCancel() },
    title = stringResource(R.string.password_dialog_title),
    text = {
      Text(stringResource(R.string.password_dialog_message))
      OutlinedTextField(
        value = password,
        onValueChange = { password = it },
        label = { Text(stringResource(R.string.password_field_label)) },
        singleLine = true,
        enabled = !checking,
        isError = showWrong,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { submit() }),
        trailingIcon = {
          val label = stringResource(if (visible) R.string.password_hide else R.string.password_show)
          IconButton(
            onClick = { visible = !visible },
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("password-visibility"),
          ) {
            Icon(painterResource(if (visible) R.drawable.visibility_off else R.drawable.visibility), contentDescription = label)
          }
        },
        supportingText =
          if (showWrong) {
            {
              Text(
                wrongText,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }.testTag("password-wrong"),
              )
            }
          } else {
            null
          },
        modifier =
          Modifier
            .fillMaxWidth()
            .focusRequester(focus)
            .testTag("password-field")
            .semantics { if (showWrong) error(wrongText) },
      )
      // Asked here, where the field is part of the dialog window already composed.
      LaunchedEffect(Unit) { focus.requestFocus() }
      Text(stringResource(R.string.password_dialog_note), style = MaterialTheme.typography.bodySmall)
    },
    buttons = {
      TextButton(
        onClick = onCancel,
        enabled = !checking,
        modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("password-cancel"),
      ) { Text(stringResource(R.string.common_cancel)) }
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (checking) {
          val checkingText = stringResource(R.string.password_checking)
          CircularProgressIndicator(
            Modifier
              .size(24.dp)
              .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = checkingText
              }.testTag("password-checking"),
            strokeWidth = 3.dp,
          )
        }
        TextButton(
          onClick = submit,
          enabled = !checking && password.isNotEmpty(),
          modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("password-open"),
        ) { Text(stringResource(R.string.password_open)) }
      }
    },
    modifier = modifier.testTag("password-dialog"),
  )
}
