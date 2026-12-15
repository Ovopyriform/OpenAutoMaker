/**
 * The one place the menus find out which Workspace commands can run right now.
 *
 * These commands act on what `<workspace-mode>` shows (its active project, printer and view), so the
 * mounted element registers itself here and withdraws on unmount — the same shape as
 * `project-undo.js`. Readers: `edit-focus.js` (menu enabled state), `app-root.js` (menu dispatch),
 * `menu-availability.js` (accelerators) (Rule L-7).
 *
 * @typedef {Object} WorkspaceCommand
 * @property {boolean} enabled
 * @property {() => unknown} run
 */

/** Every command id registered here — with no Workspace mounted, each is disabled. */
export const WORKSPACE_COMMAND_IDS = Object.freeze([
  'file.closeProject',
  'view.prepare', 'view.preview', 'view.monitor', 'view.togglePrinters',
  'project.addFromFile', 'project.addFromLibrary', 'project.arrange', 'project.slice', 'project.exportGcode',
  'printer.send', 'printer.pause', 'printer.resume', 'printer.cancel',
]);

/** @type {?Object<string, WorkspaceCommand>} */
let commands = null;

/** @type {Set<() => void>} */
const listeners = new Set();

/**
 * @param {string} id
 * @returns {?WorkspaceCommand} the registered command, or `null` when no Workspace offers it
 */
export function workspaceCommand(id) {
  return commands?.[id] ?? null;
}

/**
 * Registers (or, with `null`, withdraws) the commands. Listeners are told only when some command's
 * availability changed.
 *
 * @param {?Object<string, WorkspaceCommand>} next
 */
export function setWorkspaceCommands(next) {
  const changed = WORKSPACE_COMMAND_IDS.some((id) => !!commands?.[id]?.enabled !== !!next?.[id]?.enabled);
  commands = next;
  if (changed) for (const listener of listeners) listener();
}

/**
 * @param {() => void} listener called when a command's availability changes
 * @returns {() => void} unsubscribe
 */
export function onWorkspaceCommandsChange(listener) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}
