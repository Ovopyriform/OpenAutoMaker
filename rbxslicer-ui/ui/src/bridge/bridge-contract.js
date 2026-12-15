/**
 * Bridge contract — paired with BridgeContract.java (Rule B-7).
 *
 * Both sides must define the same VERSION and command names.
 * Review and update them together in the same change.
 *
 * BridgeContractTest.java (Rule TE-4) fails when the two VERSIONs, or the two command name
 * sets, diverge without both being updated.
 */

/**
 * Bridge protocol version. Increment on any backwards-incompatible change
 * to command names or payload shapes (Rule B-7).
 *
 * @type {number}
 */
export const BRIDGE_VERSION = 67;

// ── Command names — keep in sync with BridgeContract.java ─────────────────

/** @type {string} */
export const CMD_HANDSHAKE = 'handshake';

/**
 * Returns the current application state snapshot, including the registered-printers array (Rule
 * B-6's hydration path — the handshake calls this once, then Java pushes every subsequent
 * `printers`/`discovery` change via `window.__appBridge.onStateUpdate`; nothing polls).
 *
 * @type {string}
 */
export const CMD_GET_APP_STATE = 'getAppState';

/** @type {string} */
export const CMD_SET_MENU_STATE = 'setMenuState';

/**
 * Requests the same window close as clicking the frame's close button. The Java menus quit directly
 * (see MenuBarFactory.java); this is the page's own route. No payload.
 *
 * @type {string}
 */
export const CMD_REQUEST_QUIT = 'requestQuit';

/**
 * Shows the native About dialog. The Java menus open it directly (see MenuBarFactory.java); this is
 * the page's own route. No payload.
 *
 * @type {string}
 */
export const CMD_SHOW_ABOUT = 'showAbout';

/** Native editing command on the focused frame; payload `{ op }`, one of `EDIT_OPS`. */
export const CMD_EDIT = 'edit';
export const EDIT_OPS = ['undo', 'redo', 'cut', 'copy', 'paste', 'selectAll'];

/** @type {string} */
export const CMD_GET_TITLE_BAR = 'getTitleBar';

/**
 * Tells the shell where the clickable parts of the page are in the custom title bar strip. Payload
 * `{ hotspots: [{ id, x, y, width, height }] }` in CSS pixels from the page's top-left; replaces the
 * previous set, so `[]` clears it. JBR's native title bar takes every mouse event in the strip and
 * hands it to AWT, never to the browser, so the page cannot hear its own clicks there: Java relays a
 * press on a hotspot back through `window.__appBridge.onTitleBarPress(id)` (`titlebar` for a press elsewhere
 * in the strip, Rule J-10). Responds `{}`;
 * a no-op off JBR.
 *
 * @type {string}
 */
export const CMD_SET_TITLE_BAR_HOTSPOTS = 'setTitleBarHotspots';

/**
 * Tells the shell the page's current chrome colour, so the native window behind the browser matches
 * it, and its chrome tokens, which style the Windows/Linux title bar strip and its menus. Payload
 * `{ colour, palette: { surface3, surface4, text, text2, brand, surface2, border, text3, font } }`,
 * the colours all `#RRGGBB` (`border` flattened over `surface2`) and `font` the UI font stack; a bad
 * `colour` is a 400, an incomplete `palette` is ignored. Responds `{}`.
 *
 * @type {string}
 */
export const CMD_SET_WINDOW_BACKGROUND = 'setWindowBackground';

/**
 * Returns the print head library as a flat array of {@link PrintHeadSummary}. Read-only — head
 * definitions ship with the app. Search, faceting and "fitted on" are the UI's job (Rule B-5).
 *
 * @type {string}
 */
export const CMD_GET_PRINT_HEADS = 'getPrintHeads';

/** @type {string} */
export const CMD_GET_MATERIALS = 'getMaterials';

/**
 * Persists an edit to one material. Payload: { id, patch } where patch carries only the 19
 * user-editable fields (see {@link MaterialPatch}) — never the material type or cost, which
 * Java preserves from the existing entry. Editing a bundled DEFAULT material writes a user
 * override, promoting it to OVERRIDDEN. Responds with the full refreshed MaterialSummary[],
 * identical in shape to CMD_GET_MATERIALS's response, so no follow-up read is needed.
 *
 * @type {string}
 */
export const CMD_SAVE_MATERIAL = 'saveMaterial';

/**
 * Deletes the user .rbxmaterial file behind one material. Payload: { id }. For an OVERRIDDEN
 * entry this restores the bundled default ("reset to base"); for a USER entry it removes the
 * material entirely — both are the same Java operation. Responds with the full refreshed
 * MaterialSummary[].
 *
 * @type {string}
 */
export const CMD_DELETE_MATERIAL = 'deleteMaterial';

/**
 * Returns every material type the library recognises, as {@link MaterialTypeOption}[] — the
 * full domain list, not just the types already represented in the effective library, so the
 * detail dialog's create-mode Material picker can offer a type with no bundled material of its
 * own. Fetched once alongside {@link CMD_GET_MATERIALS}.
 *
 * @type {string}
 */
export const CMD_GET_MATERIAL_TYPES = 'getMaterialTypes';

/**
 * Creates a new user-only material. Payload: { materialCode, patch }, where patch is exactly
 * {@link CMD_SAVE_MATERIAL}'s {@link MaterialPatch} shape — the create form is literally the
 * same tabbed edit form a save uses, opened against a blank draft, so the two writes speak the
 * same shape. The id is minted by Java, never supplied by the caller. Responds with
 * {@link AddMaterialResponse}.
 *
 * @type {string}
 */
export const CMD_ADD_MATERIAL = 'addMaterial';

/**
 * Favourites or unfavourites one material. Payload: { id, favourite }. A favourite is a per-user
 * preference persisted outside the .rbxmaterial file — it never promotes a DEFAULT material to
 * OVERRIDDEN, unlike {@link CMD_SAVE_MATERIAL}. Responds with the full refreshed
 * MaterialSummary[], same convention as the other material writes.
 *
 * @type {string}
 */
export const CMD_SET_FAVOURITE = 'setFavourite';

/**
 * Returns every open model library plus every model across all of them, flattened into one
 * {@link ModelLibraryState}. Java marshals the full set in one call; search and faceting over it
 * are the UI's responsibility (Rule B-5), same convention as {@link CMD_GET_MATERIALS}. Model
 * identity is a `(libraryId, modelId)` pair, not a single id — a model id is only unique within
 * its own library.
 *
 * @type {string}
 */
export const CMD_GET_MODEL_LIBRARIES = 'getModelLibraries';

/**
 * Favourites or unfavourites one model. Payload: { libraryId, modelId, favourite }. A favourite
 * is a per-user preference persisted outside any `.rbxmlib` archive. Responds with the full
 * refreshed {@link ModelLibraryState}, same convention as {@link CMD_SET_FAVOURITE}.
 *
 * @type {string}
 */
export const CMD_SET_MODEL_FAVOURITE = 'setModelFavourite';

/**
 * Persists an edit to one model's catalog metadata. Payload: { libraryId, modelId, patch } where
 * patch carries only {@link ModelPatch}'s two fields — categories are preserved by Java, matching
 * the design's detail modal, which renders them read-only even in edit mode. Fails with a
 * conflict if the owning library is read-only (including the always-read-only bundled library).
 * Responds with the full refreshed {@link ModelLibraryState}.
 *
 * @type {string}
 */
export const CMD_SAVE_MODEL = 'saveModel';

/**
 * Persists an edit to one library's own name/description/colour metadata (as opposed to a
 * model's — see {@link CMD_SAVE_MODEL}). Payload: { libraryId, patch } where patch carries only
 * {@link LibraryPatch}'s three fields. Fails with a conflict for a read-only library (including
 * the always-read-only bundled libraries). Responds with the full refreshed
 * {@link ModelLibraryState}.
 *
 * @type {string}
 */
export const CMD_SAVE_LIBRARY = 'saveLibrary';

/**
 * Closes (un-registers) one open user library. Payload: { libraryId }. Non-destructive — the
 * `.rbxmlib` file on disk is never touched, only the open set and the persisted registry entry
 * are dropped; that library's favourites are kept (they are not archive content). Fails with a
 * conflict for a bundled library, which can never be closed. Responds with the full refreshed
 * {@link ModelLibraryState}.
 *
 * @type {string}
 */
export const CMD_CLOSE_LIBRARY = 'closeLibrary';

/**
 * Reveals one library's `.rbxmlib` archive in the platform file manager (Finder on macOS).
 * Payload: { libraryId }. Fails with a conflict for a bundled library — its path is a per-run
 * temp extraction with no stable location to reveal. Responds with the full refreshed
 * {@link ModelLibraryState}, though the reveal itself never changes it — the response is only
 * for calling-convention consistency with the other model-library commands.
 *
 * @type {string}
 */
export const CMD_REVEAL_LIBRARY = 'revealLibrary';

/**
 * Opens a native file chooser restricted to `.rbxmlib` files and, on a selection, opens it as a
 * user model library — the "Open existing library" branch of the "Add library" sidebar footer
 * action (see {@link CMD_CREATE_LIBRARY} for its sibling "Create new library" branch). Rejects
 * with message 'cancelled' when the dialog is dismissed. Responds
 * with the full refreshed {@link ModelLibraryState} plus a `libraryId` field naming the opened
 * library, so the UI can select it in the sidebar — both the in-mode "Add library" chooser and
 * the File menu's "Open library…" item (which navigates to Library mode only after this call
 * succeeds, not before) rely on that field.
 *
 * @type {string}
 */
export const CMD_OPEN_LIBRARY = 'openLibrary';

/**
 * Opens a native SAVE-mode file chooser and, on a name, creates a new empty user library there —
 * the "Create new library" branch of the "Add library" sidebar footer action (see
 * {@link CMD_OPEN_LIBRARY} for its sibling "Open existing library" branch). The typed name is
 * stamped as the library's display name; `.rbxmlib` is appended if not typed. No payload. Rejects
 * with status 400 if the resolved path already exists (an existing archive is never overwritten —
 * use {@link CMD_OPEN_LIBRARY} instead) or with message 'cancelled' when the dialog is dismissed.
 * Responds with the full refreshed {@link ModelLibraryState} plus a `libraryId` field naming the
 * created library, same convention (and same reason) as {@link CMD_OPEN_LIBRARY}'s own `libraryId`.
 *
 * @type {string}
 */
export const CMD_CREATE_LIBRARY = 'createLibrary';

/**
 * Opens a native file chooser restricted to `.stl`/`.obj`/`.step`/`.stp` files and, on a selection, imports it
 * into the library named by the required `libraryId` payload field. The caller resolves which
 * library to target before sending this: directly if exactly one writable library is open, or via
 * a picker otherwise. Rejects with message 'cancelled' when the dialog is dismissed, matching
 * {@link CMD_OPEN_LIBRARY}. Responds with the full refreshed {@link ModelLibraryState}, same
 * convention as the other model-library writes.
 *
 * @type {string}
 */
export const CMD_ADD_MODEL = 'addModel';

/**
 * Saves a generated PNG snapshot as one model's library thumbnail — the camera-icon button over
 * `<model-preview>` in `model-detail-dialog.js`, which captures the three.js canvas client-side
 * (the dialog itself makes no bridge call; `model-library-mode.js` owns this write, same
 * convention as {@link CMD_SAVE_MODEL}). Payload: { libraryId, modelId, imageDataUrl } where
 * `imageDataUrl` is a `data:image/png;base64,...` string (a canvas `toDataURL('image/png')`
 * result). Fails with 400 if `imageDataUrl` isn't shaped like a base64 PNG data URL, 404 for an
 * unknown library/model, 409 if the owning library is read-only (including the always-read-only
 * bundled library). Responds with the full refreshed {@link ModelLibraryState}, same convention
 * as {@link CMD_SAVE_MODEL}; the grid/list thumbnails pick up the change from the row's own
 * `hasThumbnail` flag.
 *
 * @type {string}
 */
export const CMD_SAVE_MODEL_THUMBNAIL = 'saveModelThumbnail';

/**
 * Returns the user's per-library enable/disable preference for each of rbxslicer-model's
 * always-present bundled libraries, as a flat array of {@link LibraryPreference}. `enabled` is the
 * persisted preference; `open` is whether that library is actually loaded this session — the two
 * can disagree, since turning a library back on only takes effect on the next relaunch (see
 * {@link CMD_SET_LIBRARY_PREFERENCE}). Backs the Settings > Libraries page.
 *
 * @type {string}
 */
export const CMD_GET_LIBRARY_PREFERENCES = 'getLibraryPreferences';

/**
 * Sets one bundled library's enable/disable preference. Payload: { id, enabled }. Disabling a
 * currently-open library ejects it immediately; enabling only persists the preference — it does
 * not reopen the library in this session. Responds with the full refreshed
 * {@link LibraryPreference}[], same shape as {@link CMD_GET_LIBRARY_PREFERENCES}.
 *
 * @type {string}
 */
export const CMD_SET_LIBRARY_PREFERENCE = 'setLibraryPreference';

/**
 * Opens a URL in the platform's default web browser — never inside the embedded JCEF browser,
 * which has no general external-navigation support. Payload: { url }. Backs the Settings >
 * Information page's third-party library website/license/repository links. Java rejects anything
 * other than an `https://` URL.
 *
 * @type {string}
 */
export const CMD_OPEN_EXTERNAL_URL = 'openExternalUrl';

/**
 * Starts network discovery — both Root-server discovery and network-printer discovery on any
 * already-paired Root — for as long as the Add Printer modal is open. No payload. Results arrive
 * by push (`window.__appBridge.onStateUpdate`'s `discovery` field), not by polling this command
 * again. Responds with the current {@link DiscoveryState} so the modal has something to render
 * before the first push lands. {@link CMD_STOP_PRINTER_DISCOVERY} is the required counterpart —
 * every close route the modal has (Cancel, its own close button, Escape, backdrop click) must
 * call it, or the periodic multicast/HTTP scan keeps running after the modal is gone.
 *
 * @type {string}
 */
export const CMD_START_PRINTER_DISCOVERY = 'startPrinterDiscovery';

/**
 * Stops both discovery services started by {@link CMD_START_PRINTER_DISCOVERY}. No payload, empty
 * response. Idempotent — safe to call even if discovery isn't running.
 *
 * @type {string}
 */
export const CMD_STOP_PRINTER_DISCOVERY = 'stopPrinterDiscovery';

/**
 * Pairs a Root server found by discovery (or {@link CMD_PROBE_ROOT}) with its PIN. Payload:
 * { serverAddress, pin }. Responds with the refreshed {@link DiscoveryState} — a paired Root's
 * `paired` flag flips immediately in the response; its printers (if any) start appearing once
 * network-printer discovery's next tick reaches it.
 *
 * @type {string}
 */
export const CMD_PAIR_ROOT = 'pairRoot';

/**
 * Manual "add by IP or hostname" — a one-shot, blocking probe of a single address, independent of
 * whether the periodic scan is running. Payload: { address }. Fails with 404 if the address
 * doesn't respond as a Root server. On success the found Root is merged into the discovery
 * snapshot so it appears in the modal immediately, before the next scan tick. Responds with the
 * refreshed {@link DiscoveryState}.
 *
 * @type {string}
 */
export const CMD_PROBE_ROOT = 'probeRoot';

/**
 * Registers and persists a discovered network printer. Payload: { printerId, serverAddress }.
 * Fails with 404 if the printer isn't in the current discovered-printers snapshot, or if its Root
 * isn't currently paired ({@link CMD_PAIR_ROOT} must succeed first). Responds with the refreshed
 * {@link DiscoveryState}; the newly registered printer itself reaches the printers panel via
 * `window.__appBridge.onStateUpdate`'s `printers` field, the same path every other printer-set
 * change (USB plug/unplug, status change) already uses.
 *
 * @type {string}
 */
export const CMD_ADD_NETWORK_PRINTER = 'addNetworkPrinter';

/**
 * Adds and connects an in-process virtual printer — no hardware or network involved. Payload:
 * { model, displayName, head }. `model` is one of the ids from {@link AppState}'s `printerModels`
 * (e.g. "RBX01"); `displayName` may be blank, in which case the model's own name is used; `head`
 * is an optional print head id (omitted/blank = the model's first compatible head). Fails with
 * 400 if `model` is blank or not a known printer model, or `head` is unknown or not compatible
 * with it. Responds with the refreshed
 * `printers` array; the new card itself also reaches the printers panel via
 * `window.__appBridge.onStateUpdate`'s `printers` field, the same path every other printer-set
 * change uses.
 *
 * @type {string}
 */
export const CMD_ADD_VIRTUAL_PRINTER = 'addVirtualPrinter';

/**
 * Sets the active printer in the Workspace printers panel. Payload: { identity }. Fails with 404
 * if `identity` isn't currently tracked. Responds with { activePrinterId }; the selection itself
 * (and, once active, its projects — see {@link CMD_CLOSE_PROJECT}) also reaches every mounted
 * component via `window.__appBridge.onStateUpdate`'s `activePrinterId`/`projects` fields, the
 * same path every other printer-panel change already uses. Named for what it sets rather than
 * "select" — see {@link AppState}'s `activePrinterId` note.
 *
 * @type {string}
 */
export const CMD_SET_ACTIVE_PRINTER = 'setActivePrinter';

/**
 * Removes ("ejects") a tracked printer entirely. Payload: { identity }. Fails with 404 if
 * `identity` isn't currently tracked, 400 if it's a USB printer — there is no removal path for
 * USB, it would just reappear on the next scan while plugged in. Non-destructive to hardware: a
 * network or virtual printer removed this way can always be re-added. Responds with the refreshed
 * `printers` array; the panel itself updates via `window.__appBridge.onStateUpdate`, same
 * convention as every other printer-set change.
 *
 * @type {string}
 */
export const CMD_REMOVE_PRINTER = 'removePrinter';

/**
 * Closes one project on the active printer's project list. Payload: { path } — a
 * {@link ProjectSummary#path}; omit for the one unsaved entry, if any. Non-destructive — same
 * "remove from the list, never touch the file" convention as {@link CMD_CLOSE_LIBRARY} on a model
 * library: this is the registry (open == registered), not a set of live editor tabs. If the
 * closed project was the printer's active one (see {@link CMD_SET_ACTIVE_PROJECT}), the next
 * entry in the list becomes active. Fails with 404 if the active printer has no such project.
 * Responds with {}; the refreshed project list reaches the panel via
 * `window.__appBridge.onStateUpdate`'s `projects` field, same convention as
 * {@link CMD_REMOVE_PRINTER}.
 *
 * @type {string}
 */
export const CMD_CLOSE_PROJECT = 'closeProject';

/**
 * Opens a native SAVE-mode file chooser and, on a name, creates a new project there against the
 * *active* printer — the "Create new project" branch of the "Add project" sidebar footer action
 * in `workspace-mode.js` (see {@link CMD_OPEN_PROJECT} for its sibling "Open existing project"
 * branch), also reachable from the File menu's "New project" item. The typed name is stamped as
 * the project's display name, and `.rbxproj` is appended if the user didn't type it — same
 * convention as {@link CMD_CREATE_LIBRARY}. No payload. Fails with 404 if no printer is active,
 * 400 if the resolved path already exists (an existing archive is never overwritten,
 * {@link CMD_OPEN_PROJECT} is the way to open it), and 0 with message 'cancelled' if the dialog is
 * dismissed. Responds with {}; the refreshed project list reaches the panel via
 * `window.__appBridge.onStateUpdate`'s `projects` field, same convention as
 * {@link CMD_CLOSE_PROJECT}.
 *
 * @type {string}
 */
export const CMD_CREATE_PROJECT = 'createProject';

/**
 * Opens a native file chooser restricted to `.rbxproj` files and, on a selection, registers it on
 * the *active* printer's project list — metadata only, the archive itself is not loaded (there is
 * no Prepare screen yet to open it into) — the "Open existing project" branch of the "Add project"
 * sidebar footer action in `workspace-mode.js` (see {@link CMD_CREATE_PROJECT} for its sibling
 * "Create new project" branch), also reachable from the File menu's "Open project" item. No
 * payload. Fails with 404 if no printer is active, 400 if the selection isn't a readable
 * `.rbxproj`, and 0 with message 'cancelled' if the dialog is dismissed. Responds with {}; the
 * refreshed project list reaches the panel via `window.__appBridge.onStateUpdate`'s `projects`
 * field, same convention as {@link CMD_CREATE_PROJECT}/{@link CMD_CLOSE_PROJECT}.
 *
 * If the project was last used on a printer model other than the active printer's (or no printer
 * is active), nothing is opened and the response is { printerChoice: PrinterChoice }. Send the
 * command again with { path: printerChoice.path, target } to open it, where target is
 * { kind: 'current' | 'printer' | 'virtual', identity? } (identity is for 'printer').
 *
 * A file a tracked printer already lists is not opened again: that printer is selected, the
 * project shown there, `target` ignored, and the response is {}.
 *
 * @typedef {{identity: string, name: string, modelName: ?string}} ChoicePrinter
 * @typedef {{path: string, projectName: string, modelId: string, modelName: string,
 *   currentPrinter: ?ChoicePrinter, matchingPrinters: ChoicePrinter[], canCreateVirtual: boolean}} PrinterChoice
 *
 * @type {string}
 */
export const CMD_OPEN_PROJECT = 'openProject';

/**
 * Makes one of the active printer's *open* (registered) projects its *active* (loaded) one.
 * Payload: { path } — a {@link ProjectSummary#path}, same convention as
 * {@link CMD_CLOSE_PROJECT}. Loads the archive (a real full read, not the metadata-only read
 * {@link CMD_OPEN_PROJECT} does), replacing whichever project was previously active for that
 * printer — at most one active project per printer, kept loaded until something else is
 * activated, the project is closed or forgotten, or the printer is ejected.
 * {@link CMD_CREATE_PROJECT}/{@link CMD_OPEN_PROJECT} both activate the project they add, so this
 * command is mainly reached by clicking a different row in an already-populated list. Fails with
 * 404 if no printer is active or it has no such project, 400 if the archive fails to load (the
 * previous active project, if any, is left in place). Responds with {}; the refreshed project
 * list — each row's own `active` flag — reaches the panel via `window.__appBridge.onStateUpdate`'s
 * `projects` field, same convention as every other project command.
 *
 * @type {string}
 */
export const CMD_SET_ACTIVE_PROJECT = 'setActiveProject';

/**
 * Selects the print profile (the Prepare view's Quality picker) on the *active* printer's active
 * project and saves it. Payload: { id } — one of `printProfiles.options[].id`, i.e. a profile for
 * the printer's fitted head. Fails with 404 if no printer is active or it has no active project,
 * 409 if no head is fitted, 400 if `id` is blank or isn't one of that head's profiles. Responds
 * with {}; the refreshed `printProfiles` reaches the panel via `window.__appBridge.onStateUpdate`.
 * Java also re-evaluates the selection itself when the fitted head or active project changes
 * (same id if the new head has it, else `normal`).
 *
 * @type {string}
 */
export const CMD_SET_PRINT_PROFILE = 'setPrintProfile';

/**
 * Sets or clears per-setting overrides of the selected print profile (the Prepare view's Print
 * settings panel) on the *active* printer's active project and saves. Payload:
 * { overrides: { <cura setting id>: value | null } } — only the ids in
 * `printProfiles.settings` are accepted; `null` clears that override, and a value equal to the
 * profile's own is dropped rather than stored. Thickness controls are sent as counts
 * (`wall_line_count`, `bottom_layers`). Fails with 404 if no printer is active or it has no active
 * project, 409 if no head is fitted or no profile is selected, 400 for an unknown id, a wrong
 * type, an out-of-range value, or overrides that leave the profile invalid. All-or-nothing.
 * Responds with {}; the refreshed `printProfiles` reaches the panel via
 * `window.__appBridge.onStateUpdate`. Java clears the overrides whenever the selected profile or
 * the fitted head changes.
 *
 * @type {string}
 */
export const CMD_SET_PRINT_SETTINGS = 'setPrintSettings';

/**
 * Opens a native file chooser restricted to `.stl`/`.obj`/`.step`/`.stp` files and adds the selection to the
 * *active* printer's active project, centred on the print volume — the "From file" branch of the
 * Prepare view's "Add model" action. No payload. Fails with 404 if no printer or active project,
 * 409 if the project has never been saved, 400 if the file isn't a readable mesh, and 0 with
 * message 'cancelled' if the dialog is dismissed. Responds with { index, fileName }; the model
 * itself reaches the viewport via `window.__appBridge.onStateUpdate`'s `projectModels` field.
 *
 * @type {string}
 */
export const CMD_ADD_PROJECT_MODEL_FROM_FILE = 'addProjectModelFromFile';

/**
 * Assigns a top-level model of the *active* project to an extruder and saves the `.rbxproj`.
 * Payload `{ index, extruder, path? }` — `index` a {@link ProjectModel#index}, `extruder` 0 or 1.
 * For a group, `path` names a node below it: the {@link ProjectModelPart#part} indices to follow,
 * one per level of nesting; omitted or empty, every leaf of the model is assigned (as for a path
 * to a group). Fails with 404 if no printer/project/model/node, 400 for a bad extruder or path.
 * Responds `{}`; the change reaches the UI via the `projectModels` push.
 *
 * @type {string}
 */
export const CMD_SET_PROJECT_MODEL_EXTRUDER = 'setProjectModelExtruder';

/**
 * Gathers top-level models of the *active* project into one new group and saves the `.rbxproj`.
 * Payload `{ indices, name }` — at least two distinct {@link ProjectModel#index}es and a non-blank
 * name. The group (a user group, whose members Arrange may pack separately) sits at the lowest
 * index; the other members leave the top level, so later indices shift down. A member that is
 * already a group goes in whole. Nothing moves on the bed. Fails with 400 for a bad payload or a
 * model with no stored mesh, 404 if no printer/project/model, 409 while the project is slicing.
 * Responds `{ index }` — the new group's; the group itself reaches the UI via the `projectModels`
 * push.
 *
 * @type {string}
 */
export const CMD_GROUP_PROJECT_MODELS = 'groupProjectModels';

/**
 * Uniformly rescales a top-level model of the *active* project and saves the `.rbxproj`. Payload
 * `{ index, scale }` — `scale` a factor in 0.1–10 (1 = 100%). The placed model's bottom-centre
 * stays put, so it keeps resting on the bed. Same errors and response as
 * {@link CMD_SET_PROJECT_MODEL_EXTRUDER}.
 *
 * @type {string}
 */
export const CMD_SET_PROJECT_MODEL_SCALE = 'setProjectModelScale';

/**
 * Places and orients a top-level model of the *active* project and saves the `.rbxproj`. Payload
 * `{ index, x, y, z, turn, lean, twist }` — `x`/`y`/`z` is where the model's world bounding-box
 * bottom-centre (centre x, centre y, min z) should sit, in bed mm (`z >= 0`); `turn`/`lean`/`twist`
 * are the stored Euler angles in degrees, each in -180–180. Scale is kept. Same errors and
 * response as {@link CMD_SET_PROJECT_MODEL_EXTRUDER}.
 *
 * @type {string}
 */
export const CMD_SET_PROJECT_MODEL_PLACEMENT = 'setProjectModelPlacement';

/**
 * Removes a top-level model from the *active* project and saves the `.rbxproj`. Payload
 * `{ index, path? }` — a {@link ProjectModel#index}; later models' indices shift down by one. With
 * `path` (the {@link ProjectModelPart#part} indices to follow below the group, one per level) only
 * that node is removed: a group left with one child becomes that child where that moves nothing,
 * one left with none is removed. Not undoable. The removed mesh stays in the archive (never
 * pruned). Fails with 404 if no printer/project/model/node. Responds `{}`; the change reaches the
 * UI via the `projectModels` push.
 *
 * @type {string}
 */
export const CMD_REMOVE_PROJECT_MODEL = 'removeProjectModel';

/**
 * Dissolves a user group of the *active* project and saves the `.rbxproj`. Payload
 * `{ index, path? }` — as {@link CMD_REMOVE_PROJECT_MODEL}: a {@link ProjectModel#index}, and with
 * `path` a group nested inside it. The group's children take its place in its parent, in order, so
 * later indices shift up; each keeps its world placement. Only a group the user made (`origin`
 * `"USER"`) can be dissolved — fails with 400 for a leaf or an imported multi-part (`"SPLIT"`)
 * group, 404 if no printer/project/model/node, 409 while the project is slicing. Responds `{}`; the
 * change reaches the UI via the `projectModels` push.
 *
 * @type {string}
 */
export const CMD_UNGROUP_PROJECT_MODEL = 'ungroupProjectModel';

/**
 * Locks or unlocks a user group of the active project. Payload `{index, locked}` — a top-level
 * `projectModels` index and a boolean. A locked group is packed as one block by Arrange even when
 * "pack grouped models separately" is on. 400 for anything but a `USER` group.
 *
 * @type {string}
 */
export const CMD_SET_PROJECT_GROUP_LOCKED = 'setProjectGroupLocked';

/**
 * Undoes the last model-tree edit of the active project (add, delete, scale, placement, group,
 * ungroup, extruder, lock, Arrange) and saves it. Payload `{}`. Responds `{done}` — `false` when
 * there was nothing to undo; rejects 404 (no printer/project), 409 while the project is slicing.
 * The restored models arrive via the `projectModels` push and `projectUndo` says what is left.
 *
 * @type {string}
 */
export const CMD_UNDO_PROJECT = 'undoProject';

/**
 * Redoes what {@link CMD_UNDO_PROJECT} undid, until the next edit. Same payload, response and errors.
 *
 * @type {string}
 */
export const CMD_REDO_PROJECT = 'redoProject';

/**
 * Copies a top-level model or group of the active project to the app's model clipboard (a deep copy
 * held in memory, so it can be pasted into another project too). Payload `{index}`. The project is
 * unchanged, so it is not an undo step. Responds `{}`; rejects 400 (bad payload, no stored mesh),
 * 404 (no printer/project/model).
 *
 * @type {string}
 */
export const CMD_COPY_PROJECT_MODEL = 'copyProjectModel';

/**
 * Pastes the model clipboard into the active project as a new top-level model or group, offset 10 mm
 * in X and Y and kept inside the build volume; one undo step. Payload `{}`. Responds `{index}` — the
 * new model's; it arrives via the `projectModels` push. Rejects 409 (nothing copied, project never
 * saved, or slicing), 404 (no printer/project).
 *
 * @type {string}
 */
export const CMD_PASTE_PROJECT_MODEL = 'pasteProjectModel';

/**
 * Slices one project (project → CuraEngine → post processor → gcode written back into the
 * `.rbxproj`). Payload: `{ projectId? }` — a {@link ProjectSummary}'s `id`; absent selects the
 * *active* printer's active project. Any number of projects may slice at once; while one slices
 * it refuses edits (409). Resolves only when the slice **ends**: `{ status, message }`, status
 * `SUCCEEDED`/`NOT_STALE`/`CANCELLED`/`FAILED` — a failed slice is a normal resolution so the UI
 * can show `message`. Progress rides `window.__appBridge.onStateUpdate`'s `slices` field
 * (`{ [projectId]: { phase, progress } }`, the whole map every time, `{}` when idle).
 * Rejects 404 (no such project / no printer / no active project), 409 (that project is already
 * slicing, unsaved, no models, no head).
 *
 * @type {string}
 */
export const CMD_SLICE_PROJECT = 'sliceProject';

/**
 * Asks one project's running {@link CMD_SLICE_PROJECT} to stop at its next checkpoint (not
 * mid-CuraEngine). Payload: `{ projectId? }` as for {@link CMD_SLICE_PROJECT}; other projects'
 * slices carry on. Responds with {}. The pending slice then resolves `CANCELLED`.
 *
 * @type {string}
 */
export const CMD_CANCEL_SLICE = 'cancelSlice';

/**
 * Sends a project's cached slice to the printer the project belongs to and starts printing it.
 * Payload: `{ projectId? }` — a {@link ProjectSummary}'s `id`; absent selects the *active* project.
 * Over USB the gcode streams to the printer; for a printer behind a Root it is copied to the Root
 * and the Root is told to print it. Resolves with {} when the printer has been **told to start** —
 * the print itself is then running. Before that, progress rides
 * `window.__appBridge.onStateUpdate`'s `printJobs` field (`{ [printerIdentity]: {@link PrintJob} }`,
 * the whole map every time). Rejects 404 (no such project), 409 (never saved or sliced, the slice
 * is out of date, the printer isn't connected or idle, its door is open with safety features on,
 * its head has no power, no SD card, a job is already being sent, the transfer failed, or the
 * transfer was cancelled meanwhile).
 *
 * @type {string}
 */
export const CMD_SEND_TO_PRINTER = 'sendToPrinter';

/**
 * Saves a project's cached slice (the post-processed gcode) to a file the user picks. Payload:
 * `{projectId?}` (default the active project). Refuses first, before any dialog, with 404 (no such
 * project) or 409 (never saved or sliced, or the slice is out of date); otherwise pops a native
 * SAVE-mode dialog starting in the project's folder as `<project name>.gcode` (`.gcode` is appended
 * if the typed name doesn't end in it), then writes the slice byte for byte, replacing any file
 * there. Rejects with message `cancelled` if the dialog is dismissed — not an error — and 409 if the
 * project was edited while it was open. Resolves with {}.
 *
 * @type {string}
 */
export const CMD_EXPORT_GCODE = 'exportGcode';

/**
 * Pauses the **active** printer's running print. Payload: {}. Rejects 404 (no printer is active)
 * or 409 (not connected, nothing running, already paused, rejected or didn't answer). Resolves
 * with {}; the paused state arrives by push as the printer's `paused` status.
 *
 * @type {string}
 */
export const CMD_PAUSE_PRINT = 'pausePrint';

/**
 * Resumes the **active** printer's paused print. Payload: {}. Rejects as {@link CMD_PAUSE_PRINT}
 * does, with 409 when the printer isn't paused.
 *
 * @type {string}
 */
export const CMD_RESUME_PRINT = 'resumePrint';

/**
 * Cancels the **active** printer's print, or the transfer of a job still on its way to it.
 * Payload: {}. Over USB this switches the heaters off, aborts, waits for the printer to settle and
 * runs the cancel macro, so it can take many seconds; a Root does all of that itself. Resolves
 * with {} when done. A running print must be paused first (a transfer still on its way is exempt).
 * Rejects 404 (no printer is active) or 409 (not connected, the print isn't paused, or the printer
 * never settled).
 *
 * @type {string}
 */
export const CMD_CANCEL_PRINT = 'cancelPrint';

/**
 * A project's cached slice (default: the *active* printer's active project's), as the Preview
 * screen's summary — a {@link SlicePreview}. Payload: `{ projectId? }`. Rejects 404 (no printer, no saved active project, or never
 * sliced). The toolpath itself is two binary float32 buffers at `extrusionsUrl`/`travelsUrl`
 * (`app://slice-preview/…`), 11 and 6 floats per segment. Whether the cache is out of date rides
 * `window.__appBridge.onStateUpdate`'s `sliceStatus` field.
 *
 * @type {string}
 */
export const CMD_GET_SLICE_PREVIEW = 'getSlicePreview';

/**
 * The slice a printer is printing, for the Monitor's live gcode view — a {@link SlicePreview} (same
 * shape as {@link CMD_GET_SLICE_PREVIEW}'s), kept from the job this app sent. Payload:
 * `{ printerId }` (a printer's `identity`). Its buffers are at `app://print-job-preview/…`. Rejects
 * 404 if that printer has no job this app started. Where the print is on it rides
 * `window.__appBridge.onStateUpdate`'s `printJobs` entry for the printer.
 *
 * @type {string}
 */
export const CMD_GET_PRINT_JOB_PREVIEW = 'getPrintJobPreview';

/**
 * Adds a library model to the *active* printer's active project, centred on the print volume —
 * the library detail dialog's "Add to project". Payload: { libraryId, modelId }. Fails with 404
 * for an unknown library/model or no active printer/project, 409 if the project has never been
 * saved. Responds with {}; the model reaches the viewport via the `projectModels` push.
 *
 * @type {string}
 */
export const CMD_ADD_LIBRARY_MODEL_TO_PROJECT = 'addLibraryModelToProject';

/**
 * Also imports a project model into a library — offered after "Add model → From file". Payload:
 * { index, libraryId }, `index` being a {@link ProjectModel#index}. Fails with 404 for an
 * unknown model/library, 409 if the library is read-only. Responds with the full refreshed
 * {@link ModelLibraryState}, same convention as {@link CMD_ADD_MODEL}.
 *
 * @type {string}
 */
export const CMD_ADD_PROJECT_MODEL_TO_LIBRARY = 'addProjectModelToLibrary';

/**
 * One model of the active project, placed on the bed: a top-level leaf (`meshUrl`, `extruder`) or
 * a group of parts (`parts`; no `meshUrl`/`extruder` of its own). A group's parts are rigid — each
 * part's own `transform` places it within the group, and the group's `transform` places them all
 * together; nothing edits a part's. `meshUrl` serves a leaf's local-space vertices as packed
 * little-endian float32 triples (see model-mesh); it is content-addressed, so geometry may be
 * cached by URL. Transforms follow `rbxslicer/COORDINATES.md`: scale, then lean (X), twist
 * (Y), turn (Z), then translate; angles in degrees.
 *
 * @typedef {Object} ProjectModel
 * @property {number} index — position among the project's top-level models
 * @property {string} name
 * @property {number} [extruder] — 0 or 1: which extruder (reel) prints this model (leaves only)
 * @property {string} [meshUrl] — leaves only
 * @property {{x:number,y:number,z:number,xScale:number,yScale:number,zScale:number,
 *   rotationTurn:number,rotationLean:number,rotationTwist:number}} transform
 * @property {ProjectModelPart[]} [parts] — present exactly when this is a group
 * @property {'USER'|'SPLIT'} [origin] — a group only: `USER` if the user made it (it can be
 *   ungrouped), `SPLIT` if it came from importing a multi-part model
 * @property {boolean} [locked] — a `USER` group only, present (true) when locked: Arrange packs it
 *   as one block even with "pack grouped models separately" on
 */

/**
 * One child of a group {@link ProjectModel} (or of a nested group): a leaf — `extruder` and
 * `meshUrl` — or, when the group was made from several models, a group of its own — `parts`, and
 * neither of those.
 *
 * @typedef {Object} ProjectModelPart
 * @property {number} part — position within the parent group
 * @property {string} name
 * @property {number} [extruder] — 0 or 1 (leaves only)
 * @property {string} [meshUrl] — leaves only
 * @property {{x:number,y:number,z:number,xScale:number,yScale:number,zScale:number,
 *   rotationTurn:number,rotationLean:number,rotationTwist:number}} transform — within the parent
 * @property {ProjectModelPart[]} [parts] — present exactly when this is a nested group
 * @property {'USER'|'SPLIT'} [origin] — a nested group only; see {@link ProjectModel#origin}
 */

/**
 * One selectable print profile for the fitted head — flattened by ProjectCoordinator.
 *
 * @typedef {Object} PrintProfileOption
 * @property {string} id
 * @property {string} name
 * @property {'DEFAULT'|'OVERRIDDEN'|'USER'|'PROJECT'} origin
 */

/**
 * One overridable print setting: `value` is what the next slice will use, `profileValue` what the
 * selected profile alone gives (what a reset returns to). Both are what the engine will use, so a
 * setting Cura derives from another (e.g. `speed_ironing` from `speed_topbottom`) reads as its derived
 * value. Numbers/booleans/strings in the type Cura stores them in (`wall_line_count` and
 * `bottom_layers` are integers).
 *
 * @typedef {Object} PrintSetting
 * @property {number|boolean|string} value
 * @property {number|boolean|string} profileValue
 * @property {boolean} overridden — the project overrides this very setting. This, not
 *   `value !== profileValue`, marks it changed: a derived setting follows an override of its parent
 *   without being overridden itself, so it differs from the profile yet has nothing to reset
 */

/**
 * The Prepare view's Print settings panel state (profile picker + overridable settings), for the
 * active printer's active project.
 *
 * @typedef {Object} PrintProfileState
 * @property {?string} headType — fitted head type code the options belong to; absent when
 *   `unavailable` is `noPrinter`/`noProject`/`noHead`
 * @property {?string} selectedId — the project's selected profile id (Java keeps it valid for
 *   `headType`, so it is among `options` whenever the picker is usable)
 * @property {PrintProfileOption[]} options
 * @property {Object<string, PrintSetting>} [settings] — by Cura setting id: `layer_height`,
 *   `infill_sparse_density`, `wall_line_count`, `support_enable`, `support_structure`, `adhesion_type`,
 *   `ironing_enabled`, `magic_spiralize`, `wall_line_width`, `bottom_layers`, `smooth_spiralized_contours`,
 *   `wall_extruder_nr`. Present
 *   whenever a profile is selected for the fitted head
 * @property {number} [nozzleCount] — nozzles on the fitted head (0 if its definition is unknown)
 * @property {?number} [wallNozzleDiameter] — mm, the nozzle the profile prints walls with; the
 *   wall line width slider is relative to it. `null` when the head's definition is unknown
 * @property {number[]} [wallNozzles] — mm, every nozzle's diameter in nozzle order, when the
 *   spiralised print's nozzle can be chosen (`wall_extruder_nr` indexes it): only a
 *   single-material head with two nozzle sizes on its one extruder. Empty otherwise
 * @property {?('noPrinter'|'noProject'|'noHead'|'noProfiles')} unavailable — why the picker is
 *   unusable; `null` when it is usable
 */

/**
 * Starts pushing the *active* printer's live `PrinterStateDetail` — nozzle/bed/chamber
 * temperatures, attached head, loaded reels, door — for as long as the Monitor idle status page
 * is open. No payload — there is no separate "watched printer" identity, it always follows
 * whichever printer {@link CMD_SET_ACTIVE_PRINTER} last selected. Fails with 404 if no printer is
 * currently active. Responds with the current `PrinterStateDetail` so the page has something to
 * render before the first push lands; every subsequent change — including an active-printer
 * change, pushed immediately rather than waiting for that printer's next poll tick — reaches
 * `window.__appBridge.onStateUpdate`'s `printerState` field, not by polling this command again.
 * Dialog-scoped like {@link CMD_START_PRINTER_DISCOVERY}. {@link CMD_STOP_PRINTER_DETAIL} is the
 * required counterpart. Deliberately separate from {@link AppState}'s `printers` array's own
 * `reels`/`head` fields — those cover material/head identity only; this carries temperatures and
 * the chamber door too, for whichever single printer this page has open.
 *
 * @type {string}
 */
export const CMD_START_PRINTER_DETAIL = 'startPrinterDetail';

/**
 * Stops whatever detail push {@link CMD_START_PRINTER_DETAIL} started. No payload, empty response.
 * Idempotent. Every close/navigate-away route the Monitor idle status page has must call this, or
 * the printer keeps being polled for detail after the page is gone (same convention as
 * {@link CMD_STOP_PRINTER_DISCOVERY}).
 *
 * @type {string}
 */
export const CMD_STOP_PRINTER_DETAIL = 'stopPrinterDetail';

/**
 * Starts the Monitor's Camera tab feed for the *active* printer: Java takes a 1080p snapshot from
 * the printer's Root camera at once and then five seconds after each one finishes, and pushes
 * `{ cameraFrame: {@link CameraFrame} }` through `window.__appBridge.onStateUpdate` as each lands.
 * The picture itself is never in the push — load it from
 * `app://printer-camera/<encodeURIComponent(identity)>?rev=<rev>`. A failed snapshot pushes the
 * same shape with `error` set (and the last good `rev`, so the page can keep showing that image).
 * No payload, empty response; fails with 404 if no printer is active. Idempotent. Dialog-scoped
 * like {@link CMD_START_PRINTER_DETAIL}: {@link CMD_STOP_CAMERA_FEED} is the required counterpart.
 *
 * @type {string}
 */
export const CMD_START_CAMERA_FEED = 'startCameraFeed';

/**
 * Stops the feed {@link CMD_START_CAMERA_FEED} started, drops every stored frame and pushes
 * `{ cameraFrame: null }`. No payload, empty response. Idempotent. Every route that leaves the
 * Camera tab (another tab, closing Monitor, another mode, a printer with no camera) must call this,
 * or the Root keeps being asked for pictures nobody is looking at.
 *
 * @type {string}
 */
export const CMD_STOP_CAMERA_FEED = 'stopCameraFeed';

/**
 * Sets the *active* printer's chamber (ambient LED) light. Payload:
 * `{ on: boolean, daylight?: boolean }` — `on` lights it at the printer's own colour, `on` with
 * `daylight` lights it white, off is black; `daylight` is ignored when `on` is false. Fails with
 * 400 if `on` isn't a boolean, 404 if no printer is active, 409 if the printer isn't connected,
 * rejected the command or didn't answer in time. Responds with `{}` once the printer
 * acknowledged; the resulting state arrives in `window.__appBridge.onStateUpdate`'s
 * `printerState.lights` (see {@link PrinterStateDetail}), not this response. Light state is the
 * host's record of what it last sent — the printer never reports it, so `lights` is `null` until
 * the first command after connecting.
 *
 * @type {string}
 */
export const CMD_SET_CHAMBER_LIGHT = 'setChamberLight';

/**
 * Sets the *active* printer's print head light. Payload: `{ on: boolean }`. Same failures,
 * response and state-push contract as {@link CMD_SET_CHAMBER_LIGHT}.
 *
 * @type {string}
 */
export const CMD_SET_HEAD_LIGHT = 'setHeadLight';

/**
 * Homes all axes of the *active* printer by running the `home_all` macro as an
 * SD-card job (job id `M2`). Payload: `{}`. Fails with 404 if no printer is active, 409 if the
 * printer isn't connected, isn't idle, rejected the job or didn't answer in time. Responds with
 * `{}` once the printer acknowledged the job start — the homing itself is still running at that
 * point, and shows up in the `printers` push as `status: 'busy'` with a homing `detailToken`.
 *
 * @type {string}
 */
export const CMD_HOME_ALL = 'homeAll';

/**
 * Homes one axis of the *active* printer by running that axis's macro (`home_x`/`home_y`/`home_z`,
 * job ids `M25`-`M27`) as an SD-card job. Payload: `{ axis: 'x'|'y'|'z' }`. `home_z` homes and
 * centres Y first so the bed probe is safe. Fails with 400 for any other axis, 404 if no printer is
 * active, 409 if the printer isn't connected, isn't idle, rejected the job or didn't answer in
 * time. Responds with `{}` once the printer acknowledged the job start; the homing itself arrives
 * by push as `status: 'busy'` with a homing `detailToken`, exactly like {@link CMD_HOME_ALL}.
 *
 * @type {string}
 */
export const CMD_HOME_AXIS = 'homeAxis';

/**
 * Jogs one axis of the *active* printer by a relative distance (`G91`, `G0`, `G90`). Payload:
 * `{ axis: 'x'|'y'|'z', distance: number }` — signed millimetres, non-zero, at most 50 in
 * magnitude (the dial's top step). Fails with 400 if either is invalid, 404 if no printer is
 * active, 409 if the printer isn't connected, isn't idle, rejected the move or didn't answer in
 * time. Responds with `{}` once the printer acknowledged; the new head position arrives by push as
 * `printerState.position` (see {@link PrinterStateDetail}).
 *
 * @type {string}
 */
export const CMD_JOG_AXIS = 'jogAxis';

/**
 * Sets one heater's target on the *active* printer without changing whether it is on. Payload:
 * `{ heater: 'nozzle0'|'nozzle1'|'bed'|'ambient', target: integer }` — degrees C, 0 up to the
 * heater's limit (a nozzle's is its head's maximum, the bed's 150, the chamber's 60). Fails with
 * 400 if either is invalid, out of range, or names a nozzle the fitted head doesn't have, 404 if
 * no printer is active, 409 if the printer isn't connected, isn't idle, rejected the command or
 * didn't answer in time. Responds with `{}`; the new target arrives by push in `printerState`.
 *
 * @type {string}
 */
export const CMD_SET_HEATER_TARGET = 'setHeaterTarget';

/**
 * Switches a nozzle or the bed of the *active* printer on or off. Payload:
 * `{ heater: 'nozzle0'|'nozzle1'|'bed', on: boolean }` — the chamber is automatic and has no
 * on/off (400). Turning on heats to the heater's last known target, else the loaded reel's
 * material temperature; with neither it fails with 409 "set a target first". Same failures,
 * response and state-push contract as {@link CMD_SET_HEATER_TARGET}.
 *
 * @type {string}
 */
export const CMD_SET_HEATER_ON = 'setHeaterOn';

/**
 * Ejects the filament on one reel of the *active* printer (`M121 E` for reel 0, `M121 D` for
 * reel 1). Payload: `{ reel: 0 | 1 }`. Fails with 400 if `reel` isn't 0 or 1, 404 if no printer is
 * active, 409 if the printer isn't connected, isn't idle, has no filament loaded on that reel's
 * extruder (see {@link ReelStateSummary}'s `loaded`), rejected the command or didn't answer in
 * time. Responds with `{}` once the printer acknowledged — the eject itself is still running at
 * that point, and shows up in the `printers` push as `status: 'busy'` with an ejecting-filament
 * `detailToken`.
 *
 * @type {string}
 */
export const CMD_EJECT_FILAMENT = 'ejectFilament';

/**
 * Ejects the *active* printer's print head by running the `remove_head` macro as an SD-card job
 * (job id `M20`). Payload: `{}`. Fails with 404 if no printer is active, 409 if no head is fitted,
 * or the printer isn't connected, isn't idle, rejected the job or didn't answer in time.
 * Responds with `{}` once the printer acknowledged the job start — the removal is still running
 * at that point, and shows up in the `printers` push as `status: 'busy'` with a remove-head
 * `detailToken`.
 *
 * @type {string}
 */
export const CMD_REMOVE_HEAD = 'removeHead';

/**
 * Fits a library print head to the active printer, which must be virtual. Payload: { head } — a
 * print head id from {@link CMD_GET_PRINT_HEADS}. Fails with 404 if no printer is active, 400 if
 * the active printer isn't virtual or the head is unknown or not compatible with its model.
 * Responds with {}; the change reaches the printers panel via push once the next poll re-reads
 * the (virtual) head EEPROM.
 *
 * @type {string}
 */
export const CMD_SET_VIRTUAL_HEAD = 'setVirtualHead';

/**
 * Loads a library material on (or empties) one reel of the active printer, which must be virtual.
 * Payload: { reel, material } — `reel` is 0 or 1; `material` is a material id from
 * {@link CMD_GET_MATERIALS}, or null to empty the reel. Fails with 404 if no printer is active,
 * 400 if the active printer isn't virtual, the reel isn't 0/1, the material is unknown, or —
 * while {@link PrintingPreferences}' `enforceHardenedHeadForFilled` is on — a filled (abrasive)
 * material is chosen for a non-hardened head. Responds with {}; reaches the panel like
 * {@link CMD_SET_VIRTUAL_HEAD}.
 *
 * @type {string}
 */
export const CMD_SET_VIRTUAL_REEL = 'setVirtualReel';

/**
 * Reads the Settings > Print and Prepare page's preferences. Payload: {}. Responds with
 * {@link PrintingPreferences}.
 *
 * @type {string}
 */
export const CMD_GET_PRINTING_PREFERENCES = 'getPrintingPreferences';

/**
 * Sets printing preferences. Payload: { enforceHardenedHeadForFilled?, safetyFeaturesEnabled? }
 * — each a boolean, at least one present. Responds with the refreshed {@link PrintingPreferences}.
 *
 * @type {string}
 */
export const CMD_SET_PRINTING_PREFERENCE = 'setPrintingPreference';

/**
 * Packs the *active* project's models onto the printer's build volume without overlap, per the
 * arrange preferences ({@link CMD_GET_ARRANGE_PREFERENCES}), and saves the `.rbxproj`. Payload
 * `{}`. Each top-level model or group moves as a block (a group split from one imported model
 * never comes apart); only X, Y and the turn about the vertical change. Responds
 * `{ placed, unplaced }` — `unplaced` the names of anything too big to fit, which is left where it
 * was while the rest are still arranged. Fails with 404 if no printer or project is active, 409 if
 * the printer's build volume isn't known or the project is being sliced, 400 for a model with no
 * stored mesh. The new placements arrive via `PUSH_STATE_UPDATE`'s `projectModels`; indices don't
 * change.
 *
 * @type {string}
 */
export const CMD_ARRANGE_PROJECT = 'arrangeProject';

/**
 * Reads the Settings > Print and Prepare page's arrange preferences. Payload `{}`. Responds with
 * {@link ArrangePreferences}.
 *
 * @type {string}
 */
export const CMD_GET_ARRANGE_PREFERENCES = 'getArrangePreferences';

/**
 * Sets arrange preferences. Payload: any of `{ spacingMm?, rotation?, anchor?, regroupUserGroups? }`,
 * at least one present; every value is checked before any is written and a bad one fails with 400.
 * Responds with the refreshed {@link ArrangePreferences}.
 *
 * @type {string}
 */
export const CMD_SET_ARRANGE_PREFERENCE = 'setArrangePreference';

/**
 * Reads the Settings > Appearance page's preferences. Payload `{}`. Responds
 * {@link AppearancePreferences}. The handshake response carries the same `theme`, so the page can
 * apply it before anything renders. `darkTrayIcon` is `null` on macOS, where the OS tints the tray
 * icon and there is no choice, so the page hides that row.
 *
 * @type {string}
 */
export const CMD_GET_APPEARANCE_PREFERENCES = 'getAppearancePreferences';

/**
 * Sets appearance preferences. Payload: any of `{ theme?, darkTrayIcon? }`, at least one present;
 * `theme` is one of `system|light|dark`, `darkTrayIcon` a boolean (400 on macOS). Every value is
 * checked before any is written; anything else fails with 400. Responds with the refreshed
 * {@link AppearancePreferences}.
 *
 * @type {string}
 */
export const CMD_SET_APPEARANCE_PREFERENCE = 'setAppearancePreference';

/**
 * Reads the Settings > Notifications page's preferences. Payload `{}`. Responds
 * {@link NotificationPreferences}.
 *
 * @type {string}
 */
export const CMD_GET_NOTIFICATION_PREFERENCES = 'getNotificationPreferences';

/**
 * Sets notification preferences. Payload: any of the {@link NotificationPreferences} fields, at least
 * one; all are validated first and none stored if any is invalid (400). Responds with the refreshed
 * {@link NotificationPreferences}.
 *
 * @type {string}
 */
export const CMD_SET_NOTIFICATION_PREFERENCE = 'setNotificationPreference';

/**
 * Removes one notification from the title bar's list. Payload `{ id }`; an unknown id is ignored.
 * Responds `{}`; the list arrives by push.
 *
 * @type {string}
 */
export const CMD_DISMISS_NOTIFICATION = 'dismissNotification';

/**
 * Empties the title bar's notification list. Payload `{}`. Responds `{}`; the list arrives by push.
 *
 * @type {string}
 */
export const CMD_CLEAR_NOTIFICATIONS = 'clearNotifications';

/**
 * Marks every notification read (the bell pop-over was closed). Payload `{}`. Responds `{}`; the list
 * arrives by push.
 *
 * @type {string}
 */
export const CMD_MARK_NOTIFICATIONS_SEEN = 'markNotificationsSeen';

/**
 * @typedef {Object} NotificationPreferences
 * @property {boolean} enabled — master switch (default true)
 * @property {'app'|'native'|'both'} delivery — the title bar's list only, the operating system's
 *   notification centre only, or both (default)
 * @property {boolean} printFinished
 * @property {boolean} printFailed — a print that stopped part way, never started or couldn't be sent
 * @property {boolean} printerOffline — a printer losing, and getting back, its connection
 * @property {boolean} reelLow
 * @property {boolean} sliceFinished
 * @property {boolean} sliceFailed
 * @property {number} reelLowThresholdM — whole metres of filament left below which a reel counts as
 *   running low, 1–200 (default 20)
 */

/**
 * One entry of the push's `notifications` list, newest first.
 *
 * @typedef {Object} AppNotification
 * @property {string} id
 * @property {string} kind — the preference key of the event that raised it
 * @property {'danger'|'warning'|'success'|'info'} tone
 * @property {string} [icon] — an icon name overriding the tone's glyph
 * @property {string} title
 * @property {string} [body]
 * @property {string} [printer] — printer name, shown in the meta line
 * @property {string} [printerId] — `PrinterSummary.identity`, the printer a click jumps to
 * @property {string} [projectId] — `ProjectSummary.id`, the project a click activates
 * @property {number} createdAt — epoch ms
 * @property {boolean} unread
 */

/**
 * @typedef {Object} AppearancePreferences
 * @property {'system'|'light'|'dark'} theme — `system` follows the OS light/dark setting (default)
 * @property {?boolean} darkTrayIcon — Windows/Linux: draw the tray icon as black line art (for a
 *   light taskbar) instead of the white default. `null` on macOS, where there is no such choice
 */

/**
 * @typedef {Object} PrintingPreferences
 * @property {boolean} enforceHardenedHeadForFilled — whether a filled (abrasive) material may
 *   only be chosen for a hardened print head (default true)
 * @property {boolean} safetyFeaturesEnabled — whether safety features are enabled when macros are
 *   resolved: maintenance commands such as Remove head use the safe variant. A slice's gcode is the
 *   same either way (default true)
 */

/**
 * @typedef {Object} ArrangePreferences
 * @property {number} spacingMm — the minimum gap between arranged models, 0–20 (default 2.5)
 * @property {'none'|'quarter'|'fine'} rotation — which flat turns Arrange may try: none, the
 *   model's own turn and a further 90° (default), or every 15°
 * @property {'centre'|'frontLeft'|'frontRight'|'backLeft'|'backRight'} anchor — where the packed
 *   cluster ends up on the bed (default centre)
 * @property {boolean} regroupUserGroups — whether the members of a group made from several models
 *   are packed separately and stay in their group, instead of the group moving as one block
 *   (default false). A group split from one imported model always moves as one block
 */

/**
 * @typedef {Object} ArrangeResult
 * @property {number} placed — how many top-level things were placed
 * @property {string[]} unplaced — names of those that fit nowhere and were left where they were
 */

// ── Payload typedefs (JSDoc only — no runtime values) ────────────────────

/**
 * @typedef {Object} HandshakeRequest
 * @property {string} command — always 'handshake'
 * @property {number} version — BRIDGE_VERSION
 * @property {GpuInfo|null} gpu — the page's WebGL renderer, logged by Java at startup;
 *   null when WebGL is unavailable
 */

/**
 * @typedef {Object} GpuInfo
 * @property {string} vendor   — WebGL vendor (unmasked when WEBGL_debug_renderer_info exists)
 * @property {string} renderer — WebGL renderer, e.g. 'ANGLE (Apple, ANGLE Metal Renderer: Apple M1, …)';
 *   a software fallback reads 'SwiftShader' or 'llvmpipe'
 */

/**
 * @typedef {Object} HandshakeResponse
 * @property {boolean} ok          — true when versions match
 * @property {number}  javaVersion — Java's BRIDGE_VERSION
 * @property {'mac'|'windows'|'linux'} platform — 'mac' has the page under the title bar, so app-root
 *   renders window-chrome there; on 'windows'/'linux' the shell draws the strip and its menus
 *   (see TitleStrip.java, jcef-lit-architecture.md Rule J-10)
 * @property {import('../state/accelerators.js').Accelerator[]} [accelerators] — the menu actions'
 *   keyboard bindings the page listens for (Rule M-2); empty on 'mac', whose menu bar owns them
 */

/**
 * @typedef {Object} MaterialNotice
 * @property {number} seq — increases with each notice; two otherwise-identical notices differ by it
 * @property {'CREATED'|'OVERRIDDEN'} kind — a new user material, or an override of a bundled one
 * @property {string} materialId
 * @property {string} materialName
 * @property {string} printerName
 * @property {number} reelNumber — 0 or 1
 */

/**
 * @typedef {Object} SliceProgress
 * @property {'PREPARE'|'SLICE'|'POSTPROCESS'|'WRITE'} phase
 * @property {number} progress — 0–1 overall
 */

/**
 * A print job this app started on a printer, from the push's `printJobs` map.
 *
 * @typedef {Object} PrintJob
 * @property {string} jobId — the 16-character job id the printer reports as its running job
 * @property {'TRANSFERRING'|'STARTING'|'PRINTING'} phase — `TRANSFERRING`/`STARTING` while the gcode
 *   is on its way to the printer (or its Root), `PRINTING` once the printer was told to start
 * @property {number} progress — 0–1 through the transfer; unused once `PRINTING`
 * @property {number} totalLines — the line count the printer's `jobLine` counts against (0 if unknown)
 * @property {string} projectName — the project the slice came from
 * @property {number} duration — the whole print on the estimate's clock, in seconds
 * @property {number} layerCount
 * @property {number} [startedAt] — epoch ms the printer was told to start; `PRINTING` only, as are
 *   the rest of these, which say where the print is, from the printer's own line number
 * @property {number} [line] — executable lines the printer has taken (a 1-based count; 0 before the first)
 * @property {number} [time] — seconds into the print, on the estimate's clock
 * @property {number} [layer] — zero-based index of the layer being printed
 * @property {number} [z] — that layer's height, mm
 * @property {number} [speed] — mm/s of the last extrusion
 * @property {Array<{line: number, text: string}>} [gcode] — the executable lines around `line`, with
 *   their comments; the one whose `line` equals `line` is the one being run
 */

/**
 * @typedef {Object} SliceResult
 * @property {'SUCCEEDED'|'NOT_STALE'|'CANCELLED'|'FAILED'} status
 * @property {string} message
 */

/**
 * @typedef {Object} SliceStatus
 * @property {string} slicedAt — ISO timestamp of the cached slice; changes on every re-slice
 * @property {boolean} stale — the project or its inputs changed since that slice
 */

/**
 * @typedef {Object} SlicePreviewLayer
 * @property {number} z — absolute height of the layer's top, mm
 * @property {number} height — layer thickness, mm
 * @property {number} extrusionEnd — extrusion segments up to and including this layer
 * @property {number} travelEnd — travel segments up to and including this layer
 * @property {number} seconds — predicted print time for the layer
 * @property {number} timeStart — when the layer starts on the print clock, seconds (layer 0 starts at 0,
 *   with the initial homing and purge as its first {@link SlicePreviewWait})
 * @property {number} timeEnd — when it ends; `timeEnd - timeStart` is `seconds` whenever the slice carries statistics
 */

/**
 * A stop in the print: the clock runs but the head does not move.
 *
 * @typedef {Object} SlicePreviewWait
 * @property {number} start — seconds on the print clock
 * @property {number} end — equal to `start` for a heat wait, which the print-time estimate does not time
 * @property {'homing'|'toolChange'|'dwell'|'heat'} kind
 */

/**
 * @typedef {Object} SlicePreviewReel
 * @property {number} extruder — 0 is extruder E (first reel), 1 is D (second reel)
 * @property {?string} name — the material's name, `null` if none was recorded
 * @property {?string} colourHex — `RRGGBB` (no `#`), `null` if none was recorded
 * @property {number} volumeMm3
 * @property {number} lengthM — 1.75 mm filament
 * @property {?number} grams — `null` when the material's density is unknown
 */

/**
 * @typedef {Object} SlicePreview
 * @property {string} slicedAt
 * @property {string} extrusionsUrl — float32 × 11 per segment: x0 y0 z0 x1 y1 z1 width height speed(mm/s) type extruder
 * @property {string} travelsUrl — float32 × 6 per segment: x0 y0 z0 x1 y1 z1
 * @property {string} timelineUrl — float32 × 2 per segment, extrusions then travels: when it starts and ends,
 *   seconds from the start of its own layer (`layers[i].timeStart` is that layer's origin on the print clock)
 * @property {number} predictedDuration — seconds
 * @property {number} duration — the whole print on the playback clock: the estimate, unless the slice has no statistics
 * @property {SlicePreviewWait[]} waits — every stop, in time order
 * @property {number} toolChanges
 * @property {{min: number, max: number}} speed — extrusion speeds, mm/s
 * @property {SlicePreviewLayer[]} layers
 * @property {number[]} typeVolumes — mm³ by type: outer wall, inner wall, infill, top/bottom, skirt, support
 * @property {{index: number, volume: number, extruder: number}[]} nozzles — mm³ per nozzle (tool T0/T1), and
 *   the extruder it fed (0 is E, 1 is D — a dual-material head's T0 is D, so a nozzle's number is not its reel's)
 * @property {SlicePreviewReel[]} reels — only extruders that were used
 */

/**
 * @typedef {Object} AppState
 * @property {string} status  — e.g. 'idle'
 * @property {number} version — bridge contract version
 * @property {PrinterSummary[]} printers — every registered printer; hydrated once via
 *   {@link CMD_GET_APP_STATE}, kept current afterward by push (never re-fetched)
 * @property {DiscoveryState} discovery — the Add Printer modal's discovery-session state; hydrated
 *   once via {@link CMD_GET_APP_STATE} (so the modal renders real state even if opened before the
 *   first scan tick), kept current afterward by push
 * @property {PrinterModelSummary[]} printerModels — the virtual-printer model dropdown's choices;
 *   hydrated once via {@link CMD_GET_APP_STATE} and never pushed afterward — the bundled printer
 *   hardware definition set never changes at runtime
 * @property {Object<string, PrintSettingSpec>} printSettingSpecs — what the Advanced print settings
 *   dialog builds its controls from, by Cura setting id (the same ids `printProfiles.settings` is
 *   keyed by); hydrated once via {@link CMD_GET_APP_STATE} and never pushed — the whitelist of
 *   overridable settings is fixed at build time
 * @property {?string} activePrinterId — the printers panel's current selection; `null` whenever
 *   nothing is selected — no printer tracked at all, or an active printer was ejected and nothing
 *   has selected a replacement (there is no implicit fallback to "the first printer"; the one
 *   exception is a sole remaining printer being auto-selected — see `PrinterPanelCoordinator`'s
 *   own Javadoc). Hydrated via {@link CMD_GET_APP_STATE}, changed by
 *   {@link CMD_SET_ACTIVE_PRINTER} or that auto-select fallback, kept current by push either way
 * @property {ProjectSummary[]} projects — {@link activePrinterId}'s own project list (`[]` when
 *   nothing is selected or it has none); rides along in the same push as `activePrinterId`, so the
 *   UI never fetches it separately (Rule B-6)
 * @property {?PrintProfileState} printProfiles — the Prepare view's Quality picker for the active
 *   printer's active project; rides along with `projects` (Java re-evaluates it on head/project
 *   changes). `null` before hydration
 * @property {ProjectModel[]} projectModels — the active project's models, for the Prepare
 *   viewport; rides along with `projects`
 * @property {?SliceStatus} sliceStatus — whether the active project has a cached slice and if it
 *   is out of date; `null` when there is none. Rides along with `projects`
 * @property {{canUndo: boolean, canRedo: boolean}} projectUndo — whether the active project has a
 *   model-tree edit to undo / redo (see {@link CMD_UNDO_PROJECT}); both `false` with no project.
 *   Rides along with `projects`
 * @property {Object<string, SliceProgress>} slices — the progress of every running slice, keyed by
 *   {@link ProjectSummary}'s `id` (see {@link CMD_SLICE_PROJECT}); `{}` when none is running. The
 *   whole map on every push, so a project's absence means its slice ended. Hydrated at handshake
 * @property {Object<string, PrintJob>} printJobs — the jobs this app started, keyed by printer
 *   `identity` (see {@link CMD_SEND_TO_PRINTER}); `{}` when none. The whole map on every push, so a
 *   printer's absence means its job ended. Hydrated at handshake
 * @property {AppNotification[]} notifications — the title bar's notification list, newest first. The
 *   whole list on every push; hydrated at handshake. In memory in Java only (empty after a restart)
 * @property {MaterialNotice} [materialNotice] — pushed once when a reel's EEPROM added a material
 *   to the library (not hydrated at handshake); app-root queues it for an OK-only dialog
 * @property {PrinterStateDetail} [printerState] — the active printer's detail, for the Monitor
 *   idle status page's right-hand panel, while {@link CMD_START_PRINTER_DETAIL} is running. Absent
 *   until a detail push is started (no handshake-time hydration, unlike every other field here —
 *   see that command's own note); check `printerState.identity` against the printer being
 *   displayed before rendering it, since an active-printer change doesn't clear the previous value
 *   first (a fresh push follows immediately, but there's a gap between the two)
 * @property {?CameraFrame} [cameraFrame] — the Camera tab's latest snapshot notice, while
 *   {@link CMD_START_CAMERA_FEED} is running; `null` once {@link CMD_STOP_CAMERA_FEED} ran. Absent
 *   until the first push (no handshake-time hydration). Check `cameraFrame.identity` against the
 *   printer being displayed — the feed follows the active printer, and a switch doesn't clear it
 */

/**
 * One Camera-tab snapshot notice — no pixels, only where to find them.
 *
 * @typedef {Object} CameraFrame
 * @property {string} identity — the printer the snapshot is of (`PrinterSummary.identity`)
 * @property {number} [rev] — snapshot number, unique across the feed; load the picture from
 *   `app://printer-camera/<encodeURIComponent(identity)>?rev=<rev>`. Absent if none has been taken
 *   yet (the first one failed)
 * @property {number} [capturedAt] — when that snapshot was taken, epoch milliseconds; present with `rev`
 * @property {string} [error] — set when the *latest* attempt failed; `rev` (if present) is then the
 *   last good snapshot, still worth showing
 */

/**
 * @typedef {Object} TitleBarState
 * @property {boolean} supported  — false off JBR; the system title bar is kept in that case
 * @property {number}  [height]     — client-area height reserved for the strip, in px
 * @property {number}  [leftInset]  — space occupied by title bar controls on the left, in px
 * @property {number}  [rightInset] — space occupied by title bar controls on the right, in px
 */

/**
 * One print head, as flattened by `PrintHeadJson#printHeadSummaryJson`. `type` is the bare
 * `HeadType` constant name — display labels live in `print-heads-mode.js`.
 *
 * @typedef {Object} PrintHeadSummary
 * @property {string}  id                  — head type code, e.g. "RBX01-DM"; also what a
 *   printer's `head.typeCode` reports
 * @property {string}  name
 * @property {string|null} description
 * @property {'STYLUS_HEAD'|'SINGLE_MATERIAL_HEAD'|'DUAL_MATERIAL_HEAD'} type
 * @property {boolean} hardened             — hardened-steel nozzles
 * @property {number[]} nozzleDiametersMm   — one per orifice, nozzle order (can exceed the
 *   extruder count: a single-material head may carry two nozzles on one extruder)
 * @property {number}  heaterCount
 * @property {number|null} maxTemperatureC  — hottest heater cutoff; null with no heaters
 */

/**
 * One material (filament) definition, as flattened by AppBridge#materialSummaryJson.
 * The full effective library (bundled defaults + user overrides/additions) comes back as a
 * flat array in one {@link CMD_GET_MATERIALS} call — search and faceting over it are done
 * entirely in the UI (Rule B-5), not re-requested from Java per keystroke/filter.
 *
 * @typedef {Object} MaterialSummary
 * @property {string}  id                           — e.g. "RBX-PLA-NT001", or a "U..." user id
 * @property {string}  name                          — e.g. "Robox® Natural Clear"
 * @property {string}  materialCode                  — wire code, e.g. "PTG"
 * @property {string}  materialName                  — friendly name, e.g. "PETG"
 * @property {number}  densityGcm3
 * @property {string}  brand
 * @property {string}  category
 * @property {number}  diameterMm
 * @property {number}  filamentMultiplier
 * @property {number}  feedRateMultiplier
 * @property {number}  ambientTemperatureC
 * @property {number}  firstLayerBedTemperatureC
 * @property {number}  bedTemperatureC
 * @property {number}  firstLayerNozzleTemperatureC
 * @property {number}  nozzleTemperatureC
 * @property {string}  displayColourHex             — bare "RRGGBB", no leading '#'
 * @property {number}  costGbpPerKg
 * @property {number}  defaultLengthM
 * @property {boolean} filled
 * @property {'DEFAULT'|'OVERRIDDEN'|'USER'} origin
 * @property {boolean} mutable — whether a user file already backs this entry; does NOT mean a
 *   DEFAULT entry can't be edited — editing one is exactly how an override gets created, so the
 *   detail dialog's Edit/Override affordance deliberately does not gate on this flag
 * @property {boolean} deletable
 * @property {boolean} resettable
 * @property {MaterialFields} [original] — the bundled default this entry shadows, present only
 *   when origin is 'OVERRIDDEN'; lets the detail dialog flag which fields were changed
 * @property {boolean} favourite — per-user preference, persisted outside the .rbxmaterial file;
 *   survives a DEFAULT → OVERRIDDEN → DEFAULT round trip unchanged, since a material id is global
 */

/**
 * The value fields shared by {@link MaterialSummary} and its {@link MaterialSummary#original}
 * (everything except id/origin/mutable/deletable/resettable, which only apply to the effective
 * entry itself, not the shadowed default).
 *
 * @typedef {Object} MaterialFields
 * @property {string}  name
 * @property {string}  materialCode
 * @property {string}  materialName
 * @property {number}  densityGcm3
 * @property {string}  brand
 * @property {string}  category
 * @property {number}  diameterMm
 * @property {number}  filamentMultiplier
 * @property {number}  feedRateMultiplier
 * @property {number}  ambientTemperatureC
 * @property {number}  firstLayerBedTemperatureC
 * @property {number}  bedTemperatureC
 * @property {number}  firstLayerNozzleTemperatureC
 * @property {number}  nozzleTemperatureC
 * @property {string}  displayColourHex
 * @property {number}  costGbpPerKg
 * @property {number}  defaultLengthM
 * @property {boolean} filled
 * @property {boolean} fanEnabled — part-cooling fan; the effective value (the material's own
 *   override, else its type's default — see {@link MaterialTypeOption#cooling})
 * @property {number}  fanSpeedMinPct — regular fan speed, percent
 * @property {number}  fanSpeedMaxPct — fan speed on the minimum layer time, percent
 * @property {number}  bridgeFanSpeedPct — fan speed while bridging, percent
 * @property {number}  fanFullLayer — layer at which the fan reaches regular speed
 */

/**
 * The 19 fields a user can actually edit in the detail dialog — a subset of
 * {@link MaterialFields}. Deliberately excludes materialCode/materialName/densityGcm3 (derived
 * from the material type, which is a reel-EEPROM ordinal wire contract never exposed to the UI)
 * and costGbpPerKg (not shown in the dialog at all); Java preserves both from the existing
 * entry when merging a patch. All 19 keys are optional — an absent key keeps the material's
 * current value (see AppBridge#handleSaveMaterial / MaterialJson#applyPatch).
 *
 * @typedef {Object} MaterialPatch
 * @property {string}  [name]
 * @property {string}  [brand]
 * @property {string}  [category]
 * @property {number}  [diameterMm]
 * @property {number}  [filamentMultiplier]
 * @property {number}  [feedRateMultiplier]
 * @property {number}  [ambientTemperatureC]
 * @property {number}  [firstLayerBedTemperatureC]
 * @property {number}  [bedTemperatureC]
 * @property {number}  [firstLayerNozzleTemperatureC]
 * @property {number}  [nozzleTemperatureC]
 * @property {string}  [displayColourHex] — bare "RRGGBB", no leading '#'
 * @property {number}  [defaultLengthM]
 * @property {boolean} [filled]
 * @property {boolean} [fanEnabled] — a value equal to the material type's default is stored as
 *   "inherit", not as an override (see MaterialJson#applyPatch)
 * @property {number}  [fanSpeedMinPct]
 * @property {number}  [fanSpeedMaxPct]
 * @property {number}  [bridgeFanSpeedPct]
 * @property {number}  [fanFullLayer]
 */

/**
 * One selectable material family for the "add material" dialog's type dropdown.
 *
 * @typedef {Object} MaterialTypeOption
 * @property {string} code — the wire code, e.g. "PLA" — sent back as {@link CMD_ADD_MATERIAL}'s materialCode
 * @property {string} name — friendly name, e.g. "PLA"
 * @property {{fanEnabled: boolean, fanSpeedMinPct: number, fanSpeedMaxPct: number,
 *   bridgeFanSpeedPct: number, fanFullLayer: number}} cooling — the type's default part-cooling
 *   fan settings; a material inherits each field it does not override
 */

/**
 * Response to {@link CMD_ADD_MATERIAL}.
 *
 * @typedef {Object} AddMaterialResponse
 * @property {string} id — the newly created material's id
 * @property {MaterialSummary[]} materials — the full refreshed effective library
 */

/**
 * Response to {@link CMD_GET_MODEL_LIBRARIES}, and every model-library write below.
 *
 * @typedef {Object} ModelLibraryState
 * @property {ModelLibrarySummary[]} libraries
 * @property {?string} activeLibraryId — the library {@link CMD_SAVE_MODEL}'s implicit "add"
 *   analogue would target; `null` if none is active
 * @property {ModelSummary[]} models — flattened across every open library
 */

/**
 * One open `.rbxmlib` library, as flattened by AppBridge#librarySummaryJson.
 *
 * @typedef {Object} ModelLibrarySummary
 * @property {string}  id
 * @property {string}  name — ModelLibrary#getDisplayName(): the manifest's name, or the archive
 *   file's base name if unset
 * @property {?string} description
 * @property {?string} colour — manifest accent, bare "RRGGBB" (e.g. "639922"), no leading '#'; `null` if never set
 * @property {?string} path — absolute archive path; `null` for a `BUNDLED` library (its path is a
 *   per-run temp extraction, meaningless to show a user)
 * @property {'BUNDLED'|'USER'} origin
 * @property {boolean} writable
 * @property {number}  modelCount
 */

/**
 * One model in one library, as flattened by AppBridge#modelSummaryJson. `libraryId`/`libraryName`
 * are denormalised onto every row so a card can chip its owning library with no separate lookup.
 *
 * @typedef {Object} ModelSummary
 * @property {string}   libraryId
 * @property {string}   libraryName
 * @property {string}   id — unique within `libraryId` only, NOT globally — two different
 *   libraries may legitimately use the same id for unrelated models
 * @property {string}   displayName
 * @property {string}   originalFileName — the file name as originally imported, with extension
 * @property {?string}  description
 * @property {string[]} categories
 * @property {string}   format — lower-case file extension, no dot, e.g. "stl"
 * @property {number}   fileSizeBytes
 * @property {string}   dateAdded — ISO-8601 instant string, passed through verbatim
 * @property {'BUNDLED'|'USER'} origin
 * @property {boolean}  mutable — whether this entry's catalog metadata can be edited (USER origin
 *   in a writable library); the always-read-only bundled library is never mutable
 * @property {boolean}  favourite — per-user preference, persisted outside any `.rbxmlib` archive
 * @property {boolean}  hasThumbnail — whether a snapshot has been saved for this model
 *   ({@link CMD_SAVE_MODEL_THUMBNAIL}); when true, `app://model-thumbnail/<libraryId>/<id>`
 *   (see `mesh-geometry.js`'s `thumbnailUrl`) resolves to its PNG
 * @property {?string} thumbnailVersion — a content-derived value (the thumbnail's own save
 *   timestamp) that changes whenever the saved thumbnail is replaced, `null` when `hasThumbnail`
 *   is `false`; append as `?v=<thumbnailVersion>` to `thumbnailUrl`'s result so a replaced
 *   thumbnail's `<img>` actually reloads instead of keeping whatever the browser last painted for
 *   an otherwise-unchanged URL
 */

/**
 * One always-present bundled model library's enable/disable state, as flattened by
 * AppBridge#libraryPreferencesJson. Backs the Settings > Libraries page.
 *
 * @typedef {Object} LibraryPreference
 * @property {string}  id
 * @property {string}  displayName
 * @property {boolean} enabled — the user's persisted preference
 * @property {boolean} open — whether this library is actually loaded this session; can be false
 *   even when `enabled` is true, right after re-enabling one (takes effect on next relaunch)
 */

/**
 * The two fields a user can edit in the model detail dialog. Categories are deliberately absent —
 * they're read-only even in edit mode, matching the design source — so Java always preserves the
 * existing entry's categories on a {@link CMD_SAVE_MODEL} write.
 *
 * @typedef {Object} ModelPatch
 * @property {string} [displayName]
 * @property {string} [description]
 */

/**
 * The three fields a user can edit in the library info dialog's edit mode.
 *
 * @typedef {Object} LibraryPatch
 * @property {string} [name]
 * @property {string} [description]
 * @property {?string} [colour] — bare "RRGGBB", no leading '#', or `null` to clear
 */

/**
 * One tracked printer, as flattened by AppBridge#printerSummaryJson (PrinterJson.java) for the
 * printers panel. `status` is one of eight tokens rather than an English label — resolving it to
 * display text is this layer's job (Rule I-2: web-layer strings belong in the web layer's own
 * message catalogue, not Java), matching `detailToken`'s legacy `printerStatus.*` i18n keys. There
 * is deliberately no `progress` field — `jobLine` is the raw `printJobLineNumber` instead, since
 * no total line count exists anywhere in the tree to turn it into a percentage.
 *
 * @typedef {Object} PrinterSummary
 * @property {string} identity — serial number, or a transport-prefixed address fallback
 * @property {string} name — the printer's own resolved name (EEPROM/config friendly name, else
 *   the hardware definition's name, else the discovered model, else `identity`) — never just the
 *   hardware model, so two printers of the same model render as distinct cards
 * @property {?string} model — the hardware model's own name (e.g. "Robox"), separate from `name`;
 *   `null` if the model isn't in the definition library and nothing was discovered either
 * @property {string[]} compatibleHeads — print head ids this printer's model accepts (the virtual
 *   head picker's filter); empty if no hardware definition resolves
 * @property {?{x: number, y: number, z: number}} printVolume — the model's print volume (the
 *   head's travel) in mm, from its hardware definition; `null` if no definition resolves
 * @property {?{x: number, y: number, z: number}} buildVolume — where a model may sit, in mm: the
 *   print volume less the fitted head's Z reduction (the limit a slice enforces); equals
 *   `printVolume` while no head resolves, `null` if no definition resolves
 * @property {'USB'|'NETWORK'|'VIRTUAL'} connectionType
 * @property {'offline'|'error'|'connecting'|'idle'|'busy'|'heating'|'printing'|'paused'} status —
 *   precedence within a connected printer is paused > printing > heating > busy > idle (the most
 *   specific applicable fact wins when more than one could apply, e.g. a paused print is `paused`,
 *   not `printing`) — see `PrinterJson#connectedStatusToken`'s own Javadoc
 * @property {?string} detailToken — the sub-state within `paused`/`heating`/`busy` (e.g.
 *   `"printerStatus.bedHeating"`), a legacy `printerStatus.*` i18n key to resolve to display text;
 *   `null` for every other `status`, including `printing` (its own token already says what
 *   matters — see `jobLine`)
 * @property {number} jobLine — the current `printJobLineNumber`; meaningful only while `status` is
 *   `printing`, `0` otherwise
 * @property {string} meta — one line, e.g. "USB · /dev/ttyACM0" or "Network · 192.168.1.42"
 * @property {?string} serverAddress — the owning Root's address; `null` except for NETWORK printers
 * @property {?string} colourHex — bare "RRGGBB", no leading '#'; may be `null`
 * @property {boolean} removable — false only for USB (see {@link CMD_REMOVE_PRINTER})
 * @property {'stable'|'unstable'} connection — `unstable` while the owning Root's network is flagged
 *   flaky (`RegisteredServer#isNetworkUnstable`: set on any missed/slow heartbeat, cleared after 12
 *   consecutive healthy ones); always `stable` for USB/virtual printers
 * @property {boolean} hasCamera — the owning Root reported a camera when it connected (and is still
 *   connected); the Monitor shows a Camera tab only then. Always `false` for USB/virtual printers
 * @property {ReelStateSummary[]} reels — both reel slots, each stamped with its own `reel` index
 *   (0 or 1); material/head identity only, no temperatures — see {@link PrinterStateDetail} for
 *   the Monitor page's fuller, dialog-scoped detail
 * @property {HeadStateSummary} head — the attached print head, same shape as
 *   {@link PrinterStateDetail}'s own `head` field
 */

/**
 * One heater's live reading, as flattened by PrinterJson#heaterStateJson from `rbxslicer-printer`'s
 * `HeaterState`.
 *
 * @typedef {Object} HeaterStateSummary
 * @property {number} current — degrees C
 * @property {number} target — degrees C; 0 when the heater has no target
 * @property {number} firstLayerTarget — degrees C, the target held while `mode` is `FIRST_LAYER`
 * @property {'OFF'|'NORMAL'|'FIRST_LAYER'|'FILAMENT_EJECT'} mode
 */

/**
 * The attached print head, as flattened by PrinterJson#headStateJson from `rbxslicer-printer`'s
 * `HeadState`.
 *
 * @typedef {Object} HeadStateSummary
 * @property {boolean} present — the head's EEPROM is physically there (programmed or not);
 *   `typeCode`/`name` are only meaningful once it is
 * @property {string} typeCode — e.g. "RBX01-DM"; empty if absent
 * @property {?string} name — resolved print-head-library display name, e.g. "Dual Material
 *   0.4mm"; `null` if the type code doesn't resolve
 * @property {?number} heaterCount — nozzle heaters on the head (1 or 2); `null` if `typeCode`
 *   doesn't resolve. A single-heater head leaves the second reel unused.
 * @property {?number} nozzleCount — orifices on the head (can exceed `heaterCount`: a single-material
 *   head may carry two nozzles on one heater); `null` if `typeCode` doesn't resolve. Picks the
 *   head card's single- vs. double-nozzle glyph, as in the print head library.
 * @property {?number[]} maxTemperatures — each nozzle heater's maximum target in °C, in heater
 *   order (index 0 is `nozzle0`); the limit the host enforces on a nozzle target. `null` if
 *   `typeCode` doesn't resolve
 * @property {boolean} compatible — whether `typeCode` is compatible with this printer model
 */

/**
 * A loaded material reel, as flattened by PrinterJson#reelStateJson from `rbxslicer-printer`'s
 * `ReelState` plus a derived `remainingPct`.
 *
 * @typedef {Object} ReelStateSummary
 * @property {number} [reel] — which slot (0 or 1) this is; only present in {@link
 *   PrinterSummary}'s `reels` array, where the two entries aren't otherwise distinguishable —
 *   {@link PrinterStateDetail} keys its own `reel0`/`reel1` fields by name instead
 * @property {boolean} present — the reel's EEPROM is physically there
 * @property {boolean} [loaded] — filament is fed on this reel's extruder (the extruder is fitted
 *   and its filament switch is closed) — what gates a reel eject. Independent of `present`: a reel
 *   can be inserted with no filament loaded. Only present in {@link PrinterSummary}'s `reels`
 *   array, not in {@link PrinterStateDetail}'s `reel0`/`reel1`.
 * @property {string} name — the reel's own product/colour name from its EEPROM, e.g. "Atomic Grey"
 * @property {?string} materialId — the reel's library material id (the EEPROM's filament id); may be
 *   empty or absent from the library
 * @property {?string} materialName — the material type's friendly name, e.g. "PLA"; `null` if unresolved
 * @property {string} colourHex — bare "RRGGBB", no leading '#'; empty if absent
 * @property {?number} remainingPct — filament left, 0–100: the EEPROM's remaining length over the
 *   library material's `defaultLengthM` (240 m if the library has none); `null` if no reel present
 */

/**
 * Response to {@link CMD_START_PRINTER_DETAIL}, and the shape of every subsequent
 * `printerState` push — one printer's live telemetry for the Monitor idle status page's
 * right-hand panel. Telemetry is read-only; the only write paths are the light commands
 * ({@link CMD_SET_CHAMBER_LIGHT}/{@link CMD_SET_HEAD_LIGHT}, reflected in `lights`) and
 * {@link CMD_HOME_ALL}/{@link CMD_EJECT_FILAMENT}/{@link CMD_REMOVE_HEAD} (whose effects arrive as
 * a `busy` printer status) and {@link CMD_JOG_AXIS} (whose effect arrives as `position`) — no
 * heater target exists yet, and its controls render disabled.
 *
 * @typedef {Object} PrinterStateDetail
 * @property {string} identity
 * @property {HeaterStateSummary} nozzle0
 * @property {HeaterStateSummary} nozzle1
 * @property {HeaterStateSummary} bed
 * @property {{current: number, target: number, fanOn: boolean}} ambient — build chamber; no
 *   `mode`, unlike the nozzle/bed heaters (see `HeaterState`'s own Javadoc on why)
 * @property {HeadStateSummary} head
 * @property {ReelStateSummary} reel0
 * @property {ReelStateSummary} reel1
 * @property {boolean} doorOpen
 * @property {{x: number, y: number, z: number}} position — where the printer last reported its
 *   print head, in mm from the machine origin (a reading, not a commanded target)
 * @property {?LightStateSummary} lights — what the host last commanded the lights to; `null`
 *   means *unknown* (no light command since the printer connected), not off — the printer never
 *   reports light state back
 */

/**
 * @typedef {Object} LightStateSummary
 * @property {boolean} chamber  — the chamber light is on (at the printer's colour, or white)
 * @property {boolean} daylight — the chamber light was set to white; only with `chamber`
 * @property {boolean} head     — the print head light is on
 */

/**
 * One project on a printer's project list, as flattened by AppBridge#projectSummaryJson
 * (ProjectJson.java) from `rbxslicer-project`'s `ProjectSummary`.
 *
 * @typedef {Object} ProjectSummary
 * @property {string} id — stable for the life of the app run (a path can't be: a new project has
 *   none). Names the project in {@link CMD_SLICE_PROJECT}, {@link CMD_CANCEL_SLICE} and the
 *   `slices` push
 * @property {?string} path — absolute `.rbxproj` path; `null` for the one unsaved entry a printer
 *   may have (a project created but never saved)
 * @property {string} projectName
 * @property {?string} lastModified — ISO-8601 instant string, passed through verbatim; `null` for
 *   an unsaved project
 * @property {'unsaved'|'saved'} state — `'unsaved'` exactly when `path` is `null`
 * @property {boolean} active — whether this is its printer's currently loaded/active project —
 *   see {@link CMD_SET_ACTIVE_PROJECT}
 */

/**
 * One Root server found by discovery (or {@link CMD_PROBE_ROOT}), as flattened by
 * AppBridge#discoveryStateJson (PrinterJson.java).
 *
 * @typedef {Object} RootSummary
 * @property {string} serverAddress
 * @property {string} name — the Root's own friendly name
 * @property {string} serverVersion
 * @property {number} printerCount — printers currently attached to this Root, per its own report
 * @property {string} upgradeStatus — empty string if not upgrading
 * @property {boolean} paired — whether this Root is already in the tracked (connected) set
 */

/**
 * One printer found on an already-paired Root, as flattened by AppBridge#discoveryStateJson
 * (PrinterJson.java). Deliberately carries no `serialNumber`/`firmwareVersion`/`model` —
 * a network printer's discovery-time values for those are Root-derived placeholders, not real
 * hardware identity (see `rbxslicer-printer/CLAUDE.md`'s "Network printers' model/edition/serial
 * are unknown at discovery time"); `friendlyName` here is the *Root's* name, not the printer's,
 * for the same reason.
 *
 * @typedef {Object} DiscoveredPrinterSummary
 * @property {string} printerID — opaque per-session handle from the Root's `listPrinters`
 * @property {string} serverAddress — the owning Root's address
 * @property {string} friendlyName — the Root's own name (not the printer's — see typedef note)
 * @property {?string} colourHex — bare "RRGGBB", no leading '#'; may be `null`
 * @property {boolean} added — whether a tracked printer already shares this Root's address (see
 *   PrinterJson#isAdded's own note on why this can't be more precise than per-Root)
 */

/**
 * Response to every printer-discovery command — one shape shared by
 * {@link CMD_START_PRINTER_DISCOVERY}/{@link CMD_PAIR_ROOT}/{@link CMD_PROBE_ROOT}/
 * {@link CMD_ADD_NETWORK_PRINTER}, and the shape of `window.__appBridge.onStateUpdate`'s
 * `discovery` field.
 *
 * @typedef {Object} DiscoveryState
 * @property {boolean} scanning — whether discovery is currently running
 * @property {RootSummary[]} roots
 * @property {DiscoveredPrinterSummary[]} discoveredPrinters
 */

/**
 * One overridable print setting's control spec, from `PrintSettings#specsJson` (Java).
 *
 * @typedef {Object} PrintSettingSpec
 * @property {'float'|'int'|'bool'|'enum'} kind
 * @property {number} [min] — inclusive lower bound (`float`/`int`)
 * @property {number} [max] — inclusive upper bound (`float`/`int`)
 * @property {string[]} [choices] — the allowed values, in Cura's order (`enum`)
 * @property {string} [unit] — Cura's display unit, e.g. `mm`, `mm/s`, `%`
 */

/**
 * One printer hardware model a virtual printer can present as, as flattened by
 * AppBridge#printerModelsJson (PrinterJson.java) from the bundled
 * `org.rbxslicer.printer.definition.PrinterDefinitionLibrary`.
 *
 * @typedef {Object} PrinterModelSummary
 * @property {string} id — e.g. "RBX01" — sent back as {@link CMD_ADD_VIRTUAL_PRINTER}'s `model`
 * @property {string} name — friendly name, e.g. "Robox"
 * @property {string[]} compatibleHeads — print head ids this model accepts, in definition order
 */

/**
 * Response to {@link CMD_ADD_VIRTUAL_PRINTER}.
 *
 * @typedef {Object} AddVirtualPrinterResponse
 * @property {PrinterSummary[]} printers — the full refreshed registered-printers set
 */

/**
 * Response to {@link CMD_SET_ACTIVE_PRINTER}.
 *
 * @typedef {Object} SetActivePrinterResponse
 * @property {?string} activePrinterId — the id just selected, echoed back
 */

/**
 * Response to {@link CMD_REMOVE_PRINTER}.
 *
 * @typedef {Object} RemovePrinterResponse
 * @property {PrinterSummary[]} printers — the full refreshed registered-printers set
 */
