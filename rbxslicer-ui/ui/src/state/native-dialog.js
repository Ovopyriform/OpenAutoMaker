/**
 * Whether a native file dialog (the OS's own open/save chooser, popped by Java) is open, so the page
 * can keep itself greyed out for as long as it is.
 *
 * The page cannot see a native dialog, and the command that opens one may settle long after the
 * dialog has closed (an import runs afterwards), so two things feed this:
 *
 * - `java-bridge.js` calls {@link beginNativeDialog} the moment it issues a dialog-opening command,
 *   so the grey is up in the same render pass an in-app chooser closes in, and
 *   {@link endNativeDialog} when that command settles — which covers a command refused before any
 *   dialog was shown.
 * - Java pushes `PUSH_NATIVE_DIALOG_CLOSED` the moment the dialog is dismissed, and `app-root.js`
 *   turns that into {@link nativeDialogDismissed}.
 *
 * Module state and a listener set, as `project-undo.js` does (Rule L-6).
 */

/** @type {number} id of the latest dialog-opening command, 0 when none has been issued */
let latest = 0;

/** @type {boolean} */
let open = false;

/** @type {Set<() => void>} */
const listeners = new Set();

function set(next) {
  if (open === next) return;
  open = next;
  for (const listener of listeners) listener();
}

/** @returns {boolean} true while a native file dialog is (or is about to be) showing */
export function isNativeDialogOpen() {
  return open;
}

/**
 * Marks a native dialog as opening.
 *
 * @returns {number} a token for {@link endNativeDialog}
 */
export function beginNativeDialog() {
  latest += 1;
  set(true);
  return latest;
}

/**
 * Ends the dialog {@link beginNativeDialog} opened, once its command has settled — but only if no
 * later dialog has begun since, so a slow earlier command can never un-grey a newer dialog.
 *
 * @param {number} token what {@link beginNativeDialog} returned
 */
export function endNativeDialog(token) {
  if (token === latest) set(false);
}

/** Java reports the dialog closed (chosen or cancelled). */
export function nativeDialogDismissed() {
  set(false);
}

/**
 * @param {() => void} listener called when the open state changes
 * @returns {() => void} unsubscribe
 */
export function onNativeDialogChange(listener) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}
