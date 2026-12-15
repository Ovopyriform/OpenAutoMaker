/**
 * Single module encapsulating all Java bridge calls (Rule B-5).
 *
 * No component calls window.javaCall directly — all bridge traffic
 * goes through the functions exported from this module. This is the
 * sole abstraction boundary, making it straightforward to swap in a
 * mock during unit tests (Rule TE-2).
 *
 * All calls return a Promise (Rule B-1). Java resolves or rejects
 * asynchronously; never block either thread waiting for the other.
 */

import { beginNativeDialog, endNativeDialog } from '../state/native-dialog.js';
import {
  BRIDGE_VERSION,
  CMD_HANDSHAKE,
  CMD_GET_APP_STATE,
  CMD_SET_MENU_STATE,
  CMD_REQUEST_QUIT,
  CMD_SHOW_ABOUT,
  CMD_EDIT,
  CMD_GET_TITLE_BAR,
  CMD_SET_TITLE_BAR_HOTSPOTS,
  CMD_SET_WINDOW_BACKGROUND,
  CMD_GET_MATERIALS,
  CMD_GET_PRINT_HEADS,
  CMD_SAVE_MATERIAL,
  CMD_DELETE_MATERIAL,
  CMD_GET_MATERIAL_TYPES,
  CMD_ADD_MATERIAL,
  CMD_SET_FAVOURITE,
  CMD_GET_MODEL_LIBRARIES,
  CMD_SET_MODEL_FAVOURITE,
  CMD_SAVE_MODEL,
  CMD_SAVE_LIBRARY,
  CMD_CLOSE_LIBRARY,
  CMD_REVEAL_LIBRARY,
  CMD_OPEN_LIBRARY,
  CMD_CREATE_LIBRARY,
  CMD_ADD_MODEL,
  CMD_SAVE_MODEL_THUMBNAIL,
  CMD_GET_LIBRARY_PREFERENCES,
  CMD_SET_LIBRARY_PREFERENCE,
  CMD_OPEN_EXTERNAL_URL,
  CMD_START_PRINTER_DISCOVERY,
  CMD_STOP_PRINTER_DISCOVERY,
  CMD_PAIR_ROOT,
  CMD_PROBE_ROOT,
  CMD_ADD_NETWORK_PRINTER,
  CMD_ADD_VIRTUAL_PRINTER,
  CMD_SET_ACTIVE_PRINTER,
  CMD_REMOVE_PRINTER,
  CMD_CLOSE_PROJECT,
  CMD_CREATE_PROJECT,
  CMD_OPEN_PROJECT,
  CMD_SET_ACTIVE_PROJECT,
  CMD_SET_PRINT_PROFILE,
  CMD_SET_PRINT_SETTINGS,
  CMD_ADD_PROJECT_MODEL_FROM_FILE,
  CMD_SET_PROJECT_MODEL_EXTRUDER,
  CMD_GROUP_PROJECT_MODELS,
  CMD_SET_PROJECT_MODEL_SCALE,
  CMD_REMOVE_PROJECT_MODEL,
  CMD_UNGROUP_PROJECT_MODEL,
  CMD_SET_PROJECT_GROUP_LOCKED,
  CMD_UNDO_PROJECT,
  CMD_REDO_PROJECT,
  CMD_COPY_PROJECT_MODEL,
  CMD_PASTE_PROJECT_MODEL,
  CMD_SET_PROJECT_MODEL_PLACEMENT,
  CMD_SLICE_PROJECT,
  CMD_CANCEL_SLICE,
  CMD_SEND_TO_PRINTER,
  CMD_EXPORT_GCODE,
  CMD_PAUSE_PRINT,
  CMD_RESUME_PRINT,
  CMD_CANCEL_PRINT,
  CMD_GET_SLICE_PREVIEW,
  CMD_GET_PRINT_JOB_PREVIEW,
  CMD_ADD_LIBRARY_MODEL_TO_PROJECT,
  CMD_ADD_PROJECT_MODEL_TO_LIBRARY,
  CMD_START_PRINTER_DETAIL,
  CMD_STOP_PRINTER_DETAIL,
  CMD_START_CAMERA_FEED,
  CMD_STOP_CAMERA_FEED,
  CMD_SET_CHAMBER_LIGHT,
  CMD_SET_HEAD_LIGHT,
  CMD_HOME_ALL,
  CMD_HOME_AXIS,
  CMD_JOG_AXIS,
  CMD_SET_HEATER_TARGET,
  CMD_SET_HEATER_ON,
  CMD_EJECT_FILAMENT,
  CMD_REMOVE_HEAD,
  CMD_SET_VIRTUAL_HEAD,
  CMD_SET_VIRTUAL_REEL,
  CMD_GET_PRINTING_PREFERENCES,
  CMD_SET_PRINTING_PREFERENCE,
  CMD_ARRANGE_PROJECT,
  CMD_GET_ARRANGE_PREFERENCES,
  CMD_SET_ARRANGE_PREFERENCE,
  CMD_GET_APPEARANCE_PREFERENCES,
  CMD_SET_APPEARANCE_PREFERENCE,
  CMD_GET_NOTIFICATION_PREFERENCES,
  CMD_SET_NOTIFICATION_PREFERENCE,
  CMD_DISMISS_NOTIFICATION,
  CMD_CLEAR_NOTIFICATIONS,
  CMD_MARK_NOTIFICATIONS_SEEN,
} from './bridge-contract.js';

// ── Low-level call ────────────────────────────────────────────────────────

/**
 * Sends a JSON command to Java and returns a Promise for the response.
 *
 * @param {string} command  - command name (from bridge-contract.js)
 * @param {Object} [payload] - additional payload fields merged into the message
 * @returns {Promise<any>}
 */
function call(command, payload = {}) {
  return new Promise((resolve, reject) => {
    if (typeof window.javaCall !== 'function') {
      reject(new Error('javaCall is not available — is the JCEF bridge initialised?'));
      return;
    }
    window.javaCall({
      request: JSON.stringify({ command, ...payload }),
      onSuccess: (response) => {
        try {
          resolve(JSON.parse(response));
        } catch (e) {
          resolve(response); // non-JSON response — pass through as string
        }
      },
      onFailure: (_code, message) => reject(new Error(message)),
    });
  });
}

/**
 * {@link call} for a command that pops a native file dialog: the page is greyed from now until Java
 * reports the dialog closed (`PUSH_NATIVE_DIALOG_CLOSED`), or this command settles — whichever comes
 * first, which is what un-greys it when the command is refused before any dialog is shown.
 *
 * @param {string} command
 * @param {Object} [payload]
 * @returns {Promise<any>}
 */
async function dialogCall(command, payload = {}) {
  const token = beginNativeDialog();
  try {
    return await call(command, payload);
  } finally {
    endNativeDialog(token);
  }
}

/**
 * The WebGL renderer Chromium gave this page, so Java can log whether the 3D views are
 * hardware accelerated. A software fallback (SwiftShader, llvmpipe) is otherwise silent.
 * Prefers the unmasked strings; falls back to the masked ones when that extension is missing.
 *
 * @returns {import('./bridge-contract.js').GpuInfo|null} null when WebGL is unavailable
 */
function describeGpu() {
  try {
    const gl = document.createElement('canvas').getContext('webgl2')
      ?? document.createElement('canvas').getContext('webgl');
    if (!gl) return null;
    const ext = gl.getExtension('WEBGL_debug_renderer_info');
    const info = {
      vendor: gl.getParameter(ext ? ext.UNMASKED_VENDOR_WEBGL : gl.VENDOR),
      renderer: gl.getParameter(ext ? ext.UNMASKED_RENDERER_WEBGL : gl.RENDERER),
    };
    gl.getExtension('WEBGL_lose_context')?.loseContext(); // free the probe context now, not at GC
    return info;
  } catch {
    return null;
  }
}

// ── Public bridge API ─────────────────────────────────────────────────────

export const bridge = {
  /**
   * Startup handshake — first call the UI makes after the bridge is available.
   * On version mismatch the caller must surface a fatal error (Rule B-7).
   *
   * @returns {Promise<import('./bridge-contract.js').HandshakeResponse>}
   */
  handshake: () => call(CMD_HANDSHAKE, { version: BRIDGE_VERSION, gpu: describeGpu() }),

  /**
   * Requests the current application state from Java.
   *
   * @returns {Promise<import('./bridge-contract.js').AppState>}
   */
  getAppState: () => call(CMD_GET_APP_STATE),

  /**
   * Updates menu item states from JS (Rule M-3).
   *
   * @param {Object<string, boolean>} state - map of command IDs to enabled flag
   * @returns {Promise<void>}
   */
  setMenuState: (state) => call(CMD_SET_MENU_STATE, { state }),

  /**
   * Requests the same window close as clicking the frame's close button. The Java
   * menus quit directly.
   *
   * @returns {Promise<void>}
   */
  requestQuit: () => call(CMD_REQUEST_QUIT),

  /**
   * Shows the native About dialog. The Java menus open it
   * directly.
   *
   * @returns {Promise<void>}
   */
  showAbout: () => call(CMD_SHOW_ABOUT),

  /**
   * Runs a native editing command (`undo`/`redo`/`cut`/`copy`/`paste`/`selectAll`) on the focused
   * frame. Used by the accelerators off macOS and
   * by pushed Edit commands; the other Java menu items call the browser directly.
   *
   * @param {string} op
   * @returns {Promise<void>}
   */
  edit: (op) => call(CMD_EDIT, { op }),

  /**
   * Requests the current custom title bar metrics (full-bleed layout, see MainWindow.java).
   *
   * @returns {Promise<import('./bridge-contract.js').TitleBarState>}
   */
  getTitleBar: () => call(CMD_GET_TITLE_BAR),

  /**
   * Reports where the page's clickable parts in the custom title bar strip are, so Java can relay a
   * press on one (the native title bar never lets it reach the page).
   *
   * @param {{id: string, x: number, y: number, width: number, height: number}[]} hotspots CSS px
   */
  setTitleBarHotspots: (hotspots) => call(CMD_SET_TITLE_BAR_HOTSPOTS, { hotspots }),

  /**
   * @param {string} colour the page's chrome colour, `#RRGGBB`
   * @param {Record<string, string>} palette chrome tokens for the shell's title bar strip
   */
  setWindowBackground: (colour, palette) => call(CMD_SET_WINDOW_BACKGROUND, { colour, palette }),

  /**
   * Requests the full effective material library — bundled defaults plus any user
   * overrides/additions — as a flat array. One call; search/faceting happens in the UI.
   *
   * @returns {Promise<import('./bridge-contract.js').MaterialSummary[]>}
   */
  getMaterials: () => call(CMD_GET_MATERIALS),

  /**
   * Requests the print head library as a flat array. One call; search/faceting happens in the UI.
   *
   * @returns {Promise<import('./bridge-contract.js').PrintHeadSummary[]>}
   */
  getPrintHeads: () => call(CMD_GET_PRINT_HEADS),

  /**
   * Persists an edit to one material. Editing a bundled DEFAULT material writes a user
   * override, promoting it to OVERRIDDEN.
   *
   * @param {string} id
   * @param {import('./bridge-contract.js').MaterialPatch} patch
   * @returns {Promise<import('./bridge-contract.js').MaterialSummary[]>} the refreshed library
   */
  saveMaterial: (id, patch) => call(CMD_SAVE_MATERIAL, { id, patch }),

  /**
   * Deletes the user file behind one material — resets an OVERRIDDEN entry to its bundled
   * default, or removes a USER entry entirely.
   *
   * @param {string} id
   * @returns {Promise<import('./bridge-contract.js').MaterialSummary[]>} the refreshed library
   */
  deleteMaterial: (id) => call(CMD_DELETE_MATERIAL, { id }),

  /**
   * Requests every material type the library recognises, for the detail dialog's create-mode
   * Material picker.
   *
   * @returns {Promise<import('./bridge-contract.js').MaterialTypeOption[]>}
   */
  getMaterialTypes: () => call(CMD_GET_MATERIAL_TYPES),

  /**
   * Creates a new user-only material from a blank Java-side draft of the given type plus the
   * same 13-field patch a {@link saveMaterial} sends — the create form is literally the edit
   * form, so the two writes speak the same shape.
   *
   * @param {string} materialCode
   * @param {import('./bridge-contract.js').MaterialPatch} patch
   * @returns {Promise<import('./bridge-contract.js').AddMaterialResponse>}
   */
  addMaterial: (materialCode, patch) => call(CMD_ADD_MATERIAL, { materialCode, patch }),

  /**
   * Favourites or unfavourites one material. A favourite is a per-user preference, not material
   * file content — this never promotes a DEFAULT material to OVERRIDDEN.
   *
   * @param {string} id
   * @param {boolean} favourite
   * @returns {Promise<import('./bridge-contract.js').MaterialSummary[]>} the refreshed library
   */
  setFavourite: (id, favourite) => call(CMD_SET_FAVOURITE, { id, favourite }),

  /**
   * Requests every open model library plus every model across all of them, flattened into one
   * state. One call; search/faceting happens in the UI.
   *
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState>}
   */
  getModelLibraries: () => call(CMD_GET_MODEL_LIBRARIES),

  /**
   * Favourites or unfavourites one model. A favourite is a per-user preference, not archive
   * content.
   *
   * @param {string} libraryId
   * @param {string} modelId
   * @param {boolean} favourite
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState>} the refreshed state
   */
  setModelFavourite: (libraryId, modelId, favourite) =>
    call(CMD_SET_MODEL_FAVOURITE, { libraryId, modelId, favourite }),

  /**
   * Persists an edit to one model's catalog metadata (name/description only — categories are
   * preserved by Java). Fails with a conflict if the owning library is read-only.
   *
   * @param {string} libraryId
   * @param {string} modelId
   * @param {import('./bridge-contract.js').ModelPatch} patch
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState>} the refreshed state
   */
  saveModel: (libraryId, modelId, patch) => call(CMD_SAVE_MODEL, { libraryId, modelId, patch }),

  /**
   * Persists an edit to one library's own name/description/colour metadata. Fails with a
   * conflict if the library is read-only (including the always-read-only bundled libraries).
   *
   * @param {string} libraryId
   * @param {import('./bridge-contract.js').LibraryPatch} patch
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState>} the refreshed state
   */
  saveLibrary: (libraryId, patch) => call(CMD_SAVE_LIBRARY, { libraryId, patch }),

  /**
   * Closes (un-registers) one open user library. Non-destructive — the archive file on disk is
   * untouched. Fails with a conflict for a bundled library, which can never be closed.
   *
   * @param {string} libraryId
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState>} the refreshed state
   */
  closeLibrary: (libraryId) => call(CMD_CLOSE_LIBRARY, { libraryId }),

  /**
   * Reveals one library's `.rbxmlib` archive in the platform file manager. Fails with a conflict
   * for a bundled library — its path is a per-run temp extraction.
   *
   * @param {string} libraryId
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState>}
   */
  revealLibrary: (libraryId) => call(CMD_REVEAL_LIBRARY, { libraryId }),

  /**
   * Opens a native file chooser restricted to `.rbxmlib` files and, on a selection, opens it as a
   * user model library. Rejects with message 'cancelled' when the user dismisses the dialog. With a
   * `path` it opens that archive directly and shows no dialog (a file the OS asked the app to open).
   *
   * @param {string} [path] absolute path of a `.rbxmlib` to open without asking
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState & {libraryId: string}>} the
   *   refreshed state, plus the id of the library just opened (for sidebar selection)
   */
  openLibrary: (path) => (path ? call(CMD_OPEN_LIBRARY, { path }) : dialogCall(CMD_OPEN_LIBRARY)),

  /**
   * Opens a native SAVE-mode file chooser and, on a name, creates a new empty user library there.
   * Rejects with message 'cancelled' when the user dismisses the dialog, or with an already-exists
   * message if the resolved path is taken.
   *
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState & {libraryId: string}>} the
   *   refreshed state, plus the id of the library just created (for sidebar selection)
   */
  createLibrary: () => dialogCall(CMD_CREATE_LIBRARY),

  /**
   * Opens a native file chooser restricted to `.stl`/`.obj`/`.step`/`.stp` files and, on a selection, imports it
   * into the library named by `libraryId`. Rejects with message 'cancelled' when the user
   * dismisses the dialog.
   *
   * @param {string} libraryId
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState>} the refreshed state
   */
  addModel: (libraryId) => dialogCall(CMD_ADD_MODEL, { libraryId }),

  /**
   * Saves a generated PNG snapshot as one model's library thumbnail. Fails with a conflict if the
   * owning library is read-only (including the always-read-only bundled library).
   *
   * @param {string} libraryId
   * @param {string} modelId
   * @param {string} imageDataUrl — a `data:image/png;base64,...` string
   * @returns {Promise<import('./bridge-contract.js').ModelLibraryState>} the refreshed state
   */
  saveModelThumbnail: (libraryId, modelId, imageDataUrl) =>
    call(CMD_SAVE_MODEL_THUMBNAIL, { libraryId, modelId, imageDataUrl }),

  /**
   * Fetches the user's enable/disable preference for each bundled model library.
   *
   * @returns {Promise<import('./bridge-contract.js').LibraryPreference[]>}
   */
  getLibraryPreferences: () => call(CMD_GET_LIBRARY_PREFERENCES),

  /**
   * Sets one bundled library's enable/disable preference. Disabling a currently-open library
   * ejects it immediately; enabling only takes effect on the next relaunch.
   *
   * @param {string} id
   * @param {boolean} enabled
   * @returns {Promise<import('./bridge-contract.js').LibraryPreference[]>} the refreshed list
   */
  setLibraryPreference: (id, enabled) => call(CMD_SET_LIBRARY_PREFERENCE, { id, enabled }),

  /**
   * Opens a URL in the platform's default browser. Rejects for anything other than `https://`.
   *
   * @param {string} url
   * @returns {Promise<void>}
   */
  openExternalUrl: (url) => call(CMD_OPEN_EXTERNAL_URL, { url }),

  /**
   * Starts network discovery for as long as the Add Printer modal is open. Results arrive by push
   * (`window.__appBridge.onStateUpdate`'s `discovery` field) — this response is only what the
   * modal renders before the first one lands.
   *
   * @returns {Promise<import('./bridge-contract.js').DiscoveryState>}
   */
  startPrinterDiscovery: () => call(CMD_START_PRINTER_DISCOVERY),

  /**
   * Stops network discovery. Every close route the Add Printer modal has (Cancel, its own close
   * button, Escape, backdrop click) must call this — otherwise the periodic multicast/HTTP scan
   * keeps running after the modal is gone.
   *
   * @returns {Promise<void>}
   */
  stopPrinterDiscovery: () => call(CMD_STOP_PRINTER_DISCOVERY),

  /**
   * Pairs a discovered Root server with its PIN.
   *
   * @param {string} serverAddress
   * @param {string} pin
   * @returns {Promise<import('./bridge-contract.js').DiscoveryState>} the refreshed discovery state
   */
  pairRoot: (serverAddress, pin) => call(CMD_PAIR_ROOT, { serverAddress, pin }),

  /**
   * Manual "add by IP or hostname" — a one-shot probe, independent of whether the periodic scan
   * is running. Rejects if the address doesn't respond as a Root server.
   *
   * @param {string} address
   * @returns {Promise<import('./bridge-contract.js').DiscoveryState>} the refreshed discovery state
   */
  probeRoot: (address) => call(CMD_PROBE_ROOT, { address }),

  /**
   * Registers and persists a discovered network printer. The printer itself reaches the printers
   * panel via push, not this response's return value.
   *
   * @param {string} printerId
   * @param {string} serverAddress
   * @returns {Promise<import('./bridge-contract.js').DiscoveryState>} the refreshed discovery state
   */
  addNetworkPrinter: (printerId, serverAddress) =>
    call(CMD_ADD_NETWORK_PRINTER, { printerId, serverAddress }),

  /**
   * Adds and connects an in-process virtual printer — no hardware or network involved. The
   * printer itself reaches the printers panel via push, not this response's return value.
   *
   * @param {string} model — one of {@link import('./bridge-contract.js').PrinterModelSummary}'s ids
   * @param {string} displayName — may be blank, in which case the model's own name is used
   * @param {string} [head] — print head id; omitted/blank = the model's first compatible head
   * @returns {Promise<import('./bridge-contract.js').AddVirtualPrinterResponse>}
   */
  addVirtualPrinter: (model, displayName, head) =>
    call(CMD_ADD_VIRTUAL_PRINTER, { model, displayName, head: head || null }),

  /**
   * Sets the active printer in the Workspace printers panel.
   *
   * @param {string} identity
   * @returns {Promise<import('./bridge-contract.js').SetActivePrinterResponse>}
   */
  setActivePrinter: (identity) => call(CMD_SET_ACTIVE_PRINTER, { identity }),

  /**
   * Removes ("ejects") a tracked printer entirely. Rejects for a USB printer — see
   * {@link import('./bridge-contract.js').CMD_REMOVE_PRINTER}'s own note. The panel itself
   * updates via push, not this response's return value.
   *
   * @param {string} identity
   * @returns {Promise<import('./bridge-contract.js').RemovePrinterResponse>}
   */
  removePrinter: (identity) => call(CMD_REMOVE_PRINTER, { identity }),

  /**
   * Closes one project on the active printer's project list. Non-destructive — the `.rbxproj`
   * file on disk is untouched.
   *
   * @param {?string} path — a {@link import('./bridge-contract.js').ProjectSummary}'s `path`;
   *   omit for the one unsaved entry, if any
   * @returns {Promise<void>}
   */
  closeProject: (path) => call(CMD_CLOSE_PROJECT, { path }),

  /**
   * Opens a native SAVE-mode file chooser and, on a name, creates a new project there against the
   * active printer. Rejects with message 'cancelled' when the user dismisses the dialog, or with
   * an already-exists message if the resolved path is taken, or a "no printer selected" message
   * if none is active.
   *
   * @returns {Promise<void>}
   */
  createProject: () => dialogCall(CMD_CREATE_PROJECT),

  /**
   * Opens a native file chooser restricted to `.rbxproj` files and, on a selection, registers it
   * on the active printer's project list. Rejects with message 'cancelled' when the user dismisses
   * the dialog, or a "no printer selected" message if none is active. With a `path` it opens that
   * archive directly and shows no dialog (a file the OS asked the app to open).
   *
   * Resolves with `{ printerChoice }` instead of opening when the user has to pick a printer
   * first — send it again with that choice's `path` and a `target`.
   *
   * @param {string} [path] absolute path of a `.rbxproj` to open without asking
   * @param {{kind: 'current'|'printer'|'virtual', identity?: string}} [target]
   * @returns {Promise<{printerChoice?: import('./bridge-contract.js').PrinterChoice}>}
   */
  openProject: (path, target) => {
    const payload = { ...(path ? { path } : {}), ...(target ? { target } : {}) };
    return path ? call(CMD_OPEN_PROJECT, payload) : dialogCall(CMD_OPEN_PROJECT, payload);
  },

  /**
   * Makes one of the active printer's open (registered) projects its active (loaded) one,
   * replacing whichever project was previously active for that printer. Rejects with a "no
   * printer selected"/"unknown project" message, or an unreadable-archive message (the previous
   * active project, if any, is left in place).
   *
   * @param {?string} path — a {@link import('./bridge-contract.js').ProjectSummary}'s `path`
   * @returns {Promise<void>}
   */
  setActiveProject: (path) => call(CMD_SET_ACTIVE_PROJECT, { path }),
  setPrintProfile: (id) => call(CMD_SET_PRINT_PROFILE, { id }),
  /**
   * Sets (`value`) or clears (`null`) per-setting overrides of the selected print profile; see
   * {@link CMD_SET_PRINT_SETTINGS}. One call may carry several keys and is all-or-nothing.
   */
  setPrintSettings: (overrides) => call(CMD_SET_PRINT_SETTINGS, { overrides }),
  addProjectModelFromFile: () => dialogCall(CMD_ADD_PROJECT_MODEL_FROM_FILE),
  /**
   * Assigns the active project's top-level model `index` to extruder 0/1 — or, with a `path` (the
   * part indices to follow below the group, one per level), one node of the group at `index`.
   */
  setProjectModelExtruder: (index, extruder, path) =>
    call(CMD_SET_PROJECT_MODEL_EXTRUDER, path?.length ? { index, extruder, path } : { index, extruder }),
  /**
   * Gathers the active project's top-level models `indices` (two or more) into one new group
   * called `name`. Resolves `{index}`, the group's.
   *
   * @returns {Promise<{index: number}>}
   */
  groupProjectModels: (indices, name) => call(CMD_GROUP_PROJECT_MODELS, { indices, name }),
  /** Uniformly rescales the active project's top-level model `index` by `scale` (1 = 100%). */
  setProjectModelScale: (index, scale) => call(CMD_SET_PROJECT_MODEL_SCALE, { index, scale }),
  /**
   * Places/orients the active project's top-level model `index`: `x`/`y`/`z` is its world
   * bounding-box bottom-centre (bed mm, `z >= 0`), `turn`/`lean`/`twist` the Euler degrees.
   */
  setProjectModelPlacement: (index, { x, y, z, turn, lean, twist }) =>
    call(CMD_SET_PROJECT_MODEL_PLACEMENT, { index, x, y, z, turn, lean, twist }),
  /** Removes the active project's top-level model `index`, or the node a `path` of part indices leads to in the group there (not undoable). */
  removeProjectModel: (index, path) =>
    call(CMD_REMOVE_PROJECT_MODEL, path?.length ? { index, path } : { index }),
  /** Dissolves the user group at the active project's top-level `index`, or at a `path` of part indices below it; its children take its place. */
  ungroupProjectModel: (index, path) =>
    call(CMD_UNGROUP_PROJECT_MODEL, path?.length ? { index, path } : { index }),
  /** Locks or unlocks the user group at the active project's top-level `index`; Arrange packs a locked one as a block. */
  setProjectGroupLocked: (index, locked) => call(CMD_SET_PROJECT_GROUP_LOCKED, { index, locked }),
  /** Undoes the active project's last model-tree edit; resolves `{done}` (`false`: nothing to undo). */
  undoProject: () => call(CMD_UNDO_PROJECT, {}),
  /** Redoes what {@link undoProject} undid; resolves `{done}`. */
  redoProject: () => call(CMD_REDO_PROJECT, {}),
  /** Copies the active project's top-level model or group `index` to the model clipboard. */
  copyProjectModel: (index) => call(CMD_COPY_PROJECT_MODEL, { index }),
  /** Pastes the model clipboard into the active project; resolves `{index}` of the new model. */
  pasteProjectModel: () => call(CMD_PASTE_PROJECT_MODEL, {}),
  /**
   * Slices a project (default: the active one); resolves when the slice ends — see
   * {@link CMD_SLICE_PROJECT}.
   *
   * @param {string} [projectId] a `ProjectSummary#id`
   * @returns {Promise<import('./bridge-contract.js').SliceResult>}
   */
  sliceProject: (projectId) => call(CMD_SLICE_PROJECT, projectId == null ? {} : { projectId }),
  /** Stops one project's running slice (default: the active one). @param {string} [projectId] */
  cancelSlice: (projectId) => call(CMD_CANCEL_SLICE, projectId == null ? {} : { projectId }),
  /**
   * Sends a project's cached slice to its printer and starts printing it (default: the active
   * project); resolves once the printer was told to start — see {@link CMD_SEND_TO_PRINTER}.
   *
   * @param {string} [projectId] a `ProjectSummary#id`
   */
  sendToPrinter: (projectId) => call(CMD_SEND_TO_PRINTER, projectId == null ? {} : { projectId }),
  /**
   * Saves a project's cached slice to a file the user picks (default: the active project). Rejects
   * with message `cancelled` if the dialog is dismissed — see {@link CMD_EXPORT_GCODE}.
   *
   * @param {string} [projectId] a `ProjectSummary#id`
   */
  exportGcode: (projectId) => dialogCall(CMD_EXPORT_GCODE, projectId == null ? {} : { projectId }),
  /** Pauses the active printer's print — see {@link CMD_PAUSE_PRINT}. */
  pausePrint: () => call(CMD_PAUSE_PRINT, {}),
  /** Resumes the active printer's paused print — see {@link CMD_RESUME_PRINT}. */
  resumePrint: () => call(CMD_RESUME_PRINT, {}),
  /** Cancels the active printer's print (can take many seconds over USB) — see {@link CMD_CANCEL_PRINT}. */
  cancelPrint: () => call(CMD_CANCEL_PRINT, {}),
  /**
   * The active project's cached slice for the Preview screen — see {@link CMD_GET_SLICE_PREVIEW}.
   *
   * @returns {Promise<import('./bridge-contract.js').SlicePreview>}
   */
  getSlicePreview: () => call(CMD_GET_SLICE_PREVIEW),
  /**
   * The slice a printer is printing, for the Monitor's live gcode view — see
   * {@link CMD_GET_PRINT_JOB_PREVIEW}.
   *
   * @param {string} printerId — the printer's `identity`
   * @returns {Promise<import('./bridge-contract.js').SlicePreview>}
   */
  getPrintJobPreview: (printerId) => call(CMD_GET_PRINT_JOB_PREVIEW, { printerId }),
  addLibraryModelToProject: (libraryId, modelId) => call(CMD_ADD_LIBRARY_MODEL_TO_PROJECT, { libraryId, modelId }),
  addProjectModelToLibrary: (index, libraryId) => call(CMD_ADD_PROJECT_MODEL_TO_LIBRARY, { index, libraryId }),

  /**
   * Starts pushing the active printer's live temperature/head/reel/door detail — see
   * `window.__appBridge.onStateUpdate`'s `printerState` field. Every close/navigate-away route
   * the Monitor idle status page has must be paired with {@link stopPrinterDetail}. Rejects if no
   * printer is currently active.
   *
   * @returns {Promise<import('./bridge-contract.js').PrinterStateDetail>}
   */
  startPrinterDetail: () => call(CMD_START_PRINTER_DETAIL),

  /**
   * Stops whatever detail push {@link startPrinterDetail} started. Idempotent.
   *
   * @returns {Promise<void>}
   */
  stopPrinterDetail: () => call(CMD_STOP_PRINTER_DETAIL),

  /**
   * Starts the Camera tab's snapshot feed for the active printer — see
   * `window.__appBridge.onStateUpdate`'s `cameraFrame` field. Every route that leaves the Camera
   * tab must be paired with {@link stopCameraFeed}. Rejects if no printer is currently active.
   *
   * @returns {Promise<void>}
   */
  startCameraFeed: () => call(CMD_START_CAMERA_FEED),

  /**
   * Stops the feed {@link startCameraFeed} started. Idempotent.
   *
   * @returns {Promise<void>}
   */
  stopCameraFeed: () => call(CMD_STOP_CAMERA_FEED),

  /**
   * Sets the active printer's chamber light — `on` at the printer's colour, `on` + `daylight`
   * white, off black. Resolves once the printer acknowledged; the resulting state arrives via the
   * `printerState.lights` push, not this promise. Rejects (409) if the printer isn't connected.
   *
   * @param {boolean} on
   * @param {boolean} [daylight]
   * @returns {Promise<void>}
   */
  setChamberLight: (on, daylight = false) => call(CMD_SET_CHAMBER_LIGHT, { on, daylight }),

  /**
   * Sets the active printer's print head light. Same contract as {@link setChamberLight}.
   *
   * @param {boolean} on
   * @returns {Promise<void>}
   */
  setHeadLight: (on) => call(CMD_SET_HEAD_LIGHT, { on }),

  /**
   * Homes all axes of the active printer (runs the home-all-axis-in-sequence macro job). Resolves
   * once the printer acknowledged the job start; the homing is still running then, and arrives
   * as a `busy` status by push.
   *
   * @returns {Promise<void>}
   */
  homeAll: () => call(CMD_HOME_ALL, {}),

  /**
   * Homes one axis of the active printer (runs that axis's macro job). Same resolve/push contract
   * as {@link homeAll}.
   *
   * @param {'x'|'y'|'z'} axis
   * @returns {Promise<void>}
   */
  homeAxis: (axis) => call(CMD_HOME_AXIS, { axis }),

  /**
   * Jogs one axis of the active printer by a relative distance. Resolves once the printer
   * acknowledged; the new head position arrives by push as `printerState.position`.
   *
   * @param {'x'|'y'|'z'} axis
   * @param {number} distance signed mm, non-zero, |distance| <= 50
   * @returns {Promise<void>}
   */
  jogAxis: (axis, distance) => call(CMD_JOG_AXIS, { axis, distance }),

  /**
   * Sets one heater's target on the active printer without changing whether it is on. Resolves
   * once the printer acknowledged; the new target arrives by push as `printerState`.
   *
   * @param {'nozzle0'|'nozzle1'|'bed'|'ambient'} heater
   * @param {number} target integer degrees C
   * @returns {Promise<void>}
   */
  setHeaterTarget: (heater, target) => call(CMD_SET_HEATER_TARGET, { heater, target }),

  /**
   * Switches a nozzle or the bed of the active printer on or off. Turning on heats to the heater's
   * last known target or the loaded reel's material temperature; rejects with a 409 if there is
   * neither. Resolves once the printer acknowledged; the new mode arrives by push.
   *
   * @param {'nozzle0'|'nozzle1'|'bed'} heater
   * @param {boolean} on
   * @returns {Promise<void>}
   */
  setHeaterOn: (heater, on) => call(CMD_SET_HEATER_ON, { heater, on }),

  /**
   * Ejects the filament on one reel of the active printer (`M121 E|D`). Resolves once the printer
   * acknowledged the command; the eject is still running then, and arrives as a `busy` status by
   * push. Rejects with a 409 unless the printer is idle with filament loaded on that reel.
   *
   * @param {0|1} reel
   * @returns {Promise<void>}
   */
  ejectFilament: (reel) => call(CMD_EJECT_FILAMENT, { reel }),

  /**
   * Ejects the active printer's print head (runs the `remove_head` macro job). Resolves once the
   * printer acknowledged the job start; the removal is still running then, and arrives as a
   * `busy` status by push. Rejects with a 409 unless the printer is idle with a head fitted.
   *
   * @returns {Promise<void>}
   */
  removeHead: () => call(CMD_REMOVE_HEAD, {}),

  /**
   * Fits a library print head to the active (virtual) printer. See {@link CMD_SET_VIRTUAL_HEAD}.
   *
   * @param {string} head — print head id
   * @returns {Promise<{}>}
   */
  setVirtualHead: (head) => call(CMD_SET_VIRTUAL_HEAD, { head }),

  /**
   * Loads a library material on, or empties, one reel of the active (virtual) printer. See
   * {@link CMD_SET_VIRTUAL_REEL}.
   *
   * @param {0|1} reel
   * @param {?string} material — material id, or null to empty the reel
   * @returns {Promise<{}>}
   */
  setVirtualReel: (reel, material) => call(CMD_SET_VIRTUAL_REEL, { reel, material }),

  /** @returns {Promise<import('./bridge-contract.js').PrintingPreferences>} */
  getPrintingPreferences: () => call(CMD_GET_PRINTING_PREFERENCES, {}),

  /**
   * @param {boolean} enforceHardenedHeadForFilled
   * @returns {Promise<import('./bridge-contract.js').PrintingPreferences>}
   */
  setEnforceHardenedHeadForFilled: (enforceHardenedHeadForFilled) =>
    call(CMD_SET_PRINTING_PREFERENCE, { enforceHardenedHeadForFilled }),

  /**
   * @param {boolean} safetyFeaturesEnabled
   * @returns {Promise<import('./bridge-contract.js').PrintingPreferences>}
   */
  setSafetyFeaturesEnabled: (safetyFeaturesEnabled) =>
    call(CMD_SET_PRINTING_PREFERENCE, { safetyFeaturesEnabled }),

  /**
   * Packs the active project's models onto the build volume; the new placements arrive by push.
   * @returns {Promise<import('./bridge-contract.js').ArrangeResult>}
   */
  arrangeProject: () => call(CMD_ARRANGE_PROJECT, {}),

  /** @returns {Promise<import('./bridge-contract.js').ArrangePreferences>} */
  getArrangePreferences: () => call(CMD_GET_ARRANGE_PREFERENCES, {}),

  /**
   * Sets one or more arrange preferences, all or nothing.
   * @param {Partial<import('./bridge-contract.js').ArrangePreferences>} changes
   * @returns {Promise<import('./bridge-contract.js').ArrangePreferences>}
   */
  setArrangePreference: (changes) => call(CMD_SET_ARRANGE_PREFERENCE, changes),

  /** @returns {Promise<import('./bridge-contract.js').AppearancePreferences>} */
  getAppearancePreferences: () => call(CMD_GET_APPEARANCE_PREFERENCES, {}),

  /**
   * Sets one or more appearance preferences, all or nothing.
   * @param {Partial<import('./bridge-contract.js').AppearancePreferences>} changes
   * @returns {Promise<import('./bridge-contract.js').AppearancePreferences>}
   */
  setAppearancePreference: (changes) => call(CMD_SET_APPEARANCE_PREFERENCE, changes),

  /** @returns {Promise<import('./bridge-contract.js').NotificationPreferences>} */
  getNotificationPreferences: () => call(CMD_GET_NOTIFICATION_PREFERENCES, {}),

  /**
   * @param {Partial<import('./bridge-contract.js').NotificationPreferences>} changes
   * @returns {Promise<import('./bridge-contract.js').NotificationPreferences>}
   */
  setNotificationPreference: (changes) => call(CMD_SET_NOTIFICATION_PREFERENCE, changes),

  /** @param {string} id */
  dismissNotification: (id) => call(CMD_DISMISS_NOTIFICATION, { id }),

  clearNotifications: () => call(CMD_CLEAR_NOTIFICATIONS, {}),

  markNotificationsSeen: () => call(CMD_MARK_NOTIFICATIONS_SEEN, {}),
};
