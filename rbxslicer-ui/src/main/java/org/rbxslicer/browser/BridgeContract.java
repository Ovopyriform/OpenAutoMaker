package org.rbxslicer.browser;

/**
 * Single source of truth for the Java–JavaScript bridge contract.
 *
 * <p>This class is paired with {@code ui/src/bridge/bridge-contract.js}.
 * Both sides define the same {@code VERSION} and the same command name
 * constants. They must be reviewed and updated together (Rule B-7).
 *
 * <p>{@link org.rbxslicer.browser.BridgeContractTest} fails if {@code VERSION} or the command
 * name set diverges between the two sides (Rule TE-4).
 *
 * <p>Command payload shapes are documented here as inner records. The
 * matching JSDoc typedefs live in {@code bridge-contract.js}.
 */
public final class BridgeContract
{
	/**
	 * Bridge protocol version. Increment whenever command names or payload
	 * shapes change in a backwards-incompatible way (Rule B-7).
	 */
	public static final int VERSION = 67;

	// -------------------------------------------------------------------------
	// Command names — keep in sync with bridge-contract.js
	// -------------------------------------------------------------------------

	/** Startup handshake: UI sends its version, Java responds with its own. */
	public static final String CMD_HANDSHAKE = "handshake";

	/**
	 * Returns the current application state snapshot, including the registered-printers array and
	 * the discovery-session state (Rule B-6's hydration path — the handshake calls this once, then
	 * {@link #PUSH_STATE_UPDATE} carries every subsequent {@code printers}/{@code discovery} change;
	 * nothing polls).
	 */
	public static final String CMD_GET_APP_STATE = "getAppState";

	/** Enables/disables menu items from JS state changes (Rule M-3). */
	public static final String CMD_SET_MENU_STATE = "setMenuState";

	/**
	 * Requests the same window close as clicking the frame's close button (Rule M-1's Quit
	 * action). On macOS, Quit lives in the screen menu bar's application menu and never reaches
	 * this — it's the win/linux Lit menu bar's "Exit" item calling into shell lifecycle, the one
	 * menu action that isn't pure JS state (see {@code MenuBarFactory}). No payload.
	 */
	public static final String CMD_REQUEST_QUIT = "requestQuit";

	/**
	 * Shows the native About dialog ({@code org.rbxslicer.shell.AboutDialog}). On macOS, About lives
	 * in the screen menu bar's application menu and never reaches this — it's the win/linux Lit menu
	 * bar's "About rbxslicer" item calling into shell lifecycle, the same carve-out
	 * {@link #CMD_REQUEST_QUIT} is (see {@code MenuBarFactory}). No payload.
	 */
	public static final String CMD_SHOW_ABOUT = "showAbout";

	/**
	 * Runs a native editing command on the browser's focused frame. Payload {@code {op}}, one of
	 * {@link #EDIT_OPS}. Only reached from the win/linux Lit menu bar's Edit items — on macOS the
	 * screen menu's Edit {@code Action}s call {@code BrowserPanel#edit} directly, the third Rule M-1
	 * carve-out alongside {@link #CMD_REQUEST_QUIT}/{@link #CMD_SHOW_ABOUT}.
	 */
	public static final String CMD_EDIT = "edit";

	/** The editing operations {@link #CMD_EDIT} accepts. */
	public static final java.util.Set<String> EDIT_OPS =
		java.util.Set.of("undo", "redo", "cut", "copy", "paste", "selectAll");

	/**
	 * Returns the custom title bar metrics ({@code supported}, {@code height},
	 * {@code leftInset}, {@code rightInset}) so the UI can pad its own header around the
	 * native macOS traffic lights instead of painting under them (see {@code MainWindow}).
	 */
	public static final String CMD_GET_TITLE_BAR = "getTitleBar";

	/**
	 * Returns the print head library as a flat JSON array of print head summaries (id, name,
	 * description, type, hardened, nozzle diameters, heater count, max temperature). Read-only —
	 * head definitions ship with the app. Search, faceting and "fitted on" are the UI's
	 * responsibility (Rule B-5).
	 */
	public static final String CMD_GET_PRINT_HEADS = "getPrintHeads";

	/**
	 * Returns the effective material library as a flat JSON array of material summaries
	 * (id, name, temperatures, colour, origin, ...). Java marshals the full set in one call;
	 * search and faceting over it are the UI's responsibility (Rule B-5).
	 */
	public static final String CMD_GET_MATERIALS = "getMaterials";

	/**
	 * Persists an edit to one material. Payload: {@code { id, patch } } where {@code patch}
	 * carries only the user-editable fields (never the material type or cost — Java preserves
	 * those from the existing entry). Editing a bundled {@code DEFAULT} material writes a user
	 * override, promoting it to {@code OVERRIDDEN}. Responds with the full refreshed material
	 * array, identical in shape to {@link #CMD_GET_MATERIALS}'s response, so the UI needs no
	 * follow-up read.
	 */
	public static final String CMD_SAVE_MATERIAL = "saveMaterial";

	/**
	 * Deletes the user {@code .rbxmaterial} file behind one material. Payload: {@code { id } }.
	 * For an {@code OVERRIDDEN} entry this restores the bundled default ("reset to base"); for a
	 * {@code USER} entry it removes the material entirely — both are the same Java operation,
	 * distinguished only by the entry's origin. Responds with the full refreshed material array.
	 */
	public static final String CMD_DELETE_MATERIAL = "deleteMaterial";

	/**
	 * Returns every {@code MaterialType} the material library recognises, as {@code {code, name}}
	 * pairs — the full domain list, not just the types already represented in the effective
	 * library, so the detail dialog's create-mode Material picker can offer a type with no
	 * bundled material of its own. Fetched once by {@code materials-mode} alongside
	 * {@link #CMD_GET_MATERIALS}.
	 */
	public static final String CMD_GET_MATERIAL_TYPES = "getMaterialTypes";

	/**
	 * Creates a new user-only material. Payload: {@code { materialCode, patch } }, where
	 * {@code patch} is exactly {@link #CMD_SAVE_MATERIAL}'s patch shape — the create form is
	 * literally the same tabbed edit form a save uses, opened against a blank draft, so the two
	 * writes speak the same shape. The id is minted by {@code rbxslicer-material}, never supplied
	 * by the caller. Responds with {@code { id, materials } } — the new material's id plus the
	 * full refreshed {@code MaterialSummary[]}, so the caller can select the new entry without a
	 * follow-up read.
	 */
	public static final String CMD_ADD_MATERIAL = "addMaterial";

	/**
	 * Favourites or unfavourites one material. Payload: {@code { id, favourite } }. A favourite is
	 * a per-user preference persisted outside the {@code .rbxmaterial} file (Rule P-2) — it is
	 * never material file content, so unlike {@link #CMD_SAVE_MATERIAL} this never promotes a
	 * {@code DEFAULT} entry to {@code OVERRIDDEN}. Responds with the full refreshed
	 * {@code MaterialSummary[]}, same convention as the other material writes.
	 */
	public static final String CMD_SET_FAVOURITE = "setFavourite";

	/**
	 * Returns every open model library plus every model across all of them, flattened into one
	 * response — {@code { libraries, activeLibraryId, models } }. Java marshals the full set in
	 * one call; search and faceting over it are the UI's responsibility (Rule B-5), same
	 * convention as {@link #CMD_GET_MATERIALS}. Model identity is a {@code (libraryId, modelId)}
	 * pair, not a single id — a model id is only unique within its own library.
	 */
	public static final String CMD_GET_MODEL_LIBRARIES = "getModelLibraries";

	/**
	 * Favourites or unfavourites one model. Payload: {@code { libraryId, modelId, favourite } }.
	 * A favourite is a per-user preference persisted outside any {@code .rbxmlib} archive (Rule
	 * P-2). Responds with the full refreshed {@code ModelLibraryState}, same convention as
	 * {@link #CMD_SET_FAVOURITE}.
	 */
	public static final String CMD_SET_MODEL_FAVOURITE = "setModelFavourite";

	/**
	 * Persists an edit to one model's catalog metadata. Payload:
	 * {@code { libraryId, modelId, patch } } where {@code patch} carries only {@code displayName}/
	 * {@code description} — categories are preserved from the existing entry, matching the design
	 * dialog, which renders them read-only even in edit mode. Fails with a conflict if the owning
	 * library is read-only (including the always-read-only bundled library). Responds with the
	 * full refreshed {@code ModelLibraryState}.
	 */
	public static final String CMD_SAVE_MODEL = "saveModel";

	/**
	 * Persists an edit to one library's own name/description/colour metadata (as opposed to a
	 * model's — see {@link #CMD_SAVE_MODEL}). Payload: {@code { libraryId, patch } } where
	 * {@code patch} carries only {@code name}/{@code description}/{@code colour}. Fails with a
	 * conflict for a read-only library (including the always-read-only bundled libraries).
	 * Responds with the full refreshed {@code ModelLibraryState}.
	 */
	public static final String CMD_SAVE_LIBRARY = "saveLibrary";

	/**
	 * Closes (un-registers) one open user library. Payload: {@code { libraryId } }.
	 * Non-destructive — the {@code .rbxmlib} file on disk is never touched, only the open set and
	 * the persisted registry entry are dropped; that library's favourites are kept, since they are
	 * not archive content. Fails with a conflict for a bundled library, which can never be closed.
	 * Responds with the full refreshed {@code ModelLibraryState}.
	 */
	public static final String CMD_CLOSE_LIBRARY = "closeLibrary";

	/**
	 * Reveals one library's {@code .rbxmlib} archive in the platform file manager. Payload:
	 * {@code { libraryId } }. Fails with a conflict for a bundled library — its path is a per-run
	 * temp extraction with no stable location to reveal. Responds with the full refreshed
	 * {@code ModelLibraryState}, though the reveal itself never changes it — the response is only
	 * for calling-convention consistency with the other model-library commands.
	 */
	public static final String CMD_REVEAL_LIBRARY = "revealLibrary";

	/**
	 * Opens a native file chooser restricted to {@code .rbxmlib} files and, on a selection, opens
	 * it as a user model library (see {@code ModelLibraryManager#openLibrary}) — the "Open existing
	 * library" branch of the "Add library" sidebar footer action in {@code model-library-mode.js}
	 * (see {@link #CMD_CREATE_LIBRARY} for its sibling "Create new library" branch). Re-opening an
	 * already-open path is idempotent, matching {@code openLibrary}'s own contract. Fails with
	 * status 0 and message {@code "cancelled"} if the dialog is dismissed. Responds with the full refreshed {@code ModelLibraryState} plus a
	 * {@code libraryId} field naming the opened library, so the UI can select it in the sidebar —
	 * both the in-mode "Add library" chooser and the File menu's "Open library…" item (which
	 * navigates to Library mode only after this call succeeds, not before) rely on that field.
	 *
	 * <p>An optional {@code path} payload field names the archive directly and skips the dialog —
	 * how a {@code .rbxmlib} the OS asked the app to open (see {@link #PUSH_OPEN_FILES}) is opened.
	 * It must end in {@code .rbxmlib} (400 otherwise); everything after the dialog is unchanged.
	 */
	public static final String CMD_OPEN_LIBRARY = "openLibrary";

	/**
	 * Opens a native SAVE-mode file chooser and, on a name, creates a new empty user library there
	 * (see {@code ModelLibraryManager#createLibrary}) — the "Create new library" branch of the "Add
	 * library" sidebar footer action in {@code model-library-mode.js} (see {@link #CMD_OPEN_LIBRARY}
	 * for its sibling "Open existing library" branch). The typed name is stamped as the library's
	 * display name, and {@code .rbxmlib} is appended if the user didn't type it. No payload. Fails
	 * with status 400 if the resolved path already exists — an existing archive is never
	 * overwritten, {@link #CMD_OPEN_LIBRARY} is the way to open it — and status 0 with message
	 * {@code "cancelled"} if the dialog is dismissed. Responds with the full refreshed
	 * {@code ModelLibraryState} plus a {@code libraryId} field naming the created library, same
	 * convention (and same reason) as {@link #CMD_OPEN_LIBRARY}'s own {@code libraryId}.
	 */
	public static final String CMD_CREATE_LIBRARY = "createLibrary";

	/**
	 * Opens a native file chooser restricted to {@code .stl}/{@code .obj}/{@code .step}/{@code .stp} files and, on a
	 * selection, imports it into the library named by the required {@code libraryId} payload
	 * field — the "Add model" sidebar footer action in {@code model-library-mode.js}. The caller
	 * resolves which library to target before sending this: directly, if exactly one writable
	 * library is open, or via the "Add model to which library?" picker otherwise. Fails with
	 * status 404 for an unknown library, 409 if it's read-only (including a bundled library), 400
	 * for an unsupported format, and status 0 with message {@code "cancelled"} if the dialog is
	 * dismissed (matching {@link #CMD_OPEN_LIBRARY}). Responds with the full refreshed
	 * {@code ModelLibraryState}, same convention as the other model-library writes.
	 */
	public static final String CMD_ADD_MODEL = "addModel";

	/**
	 * Saves a generated PNG snapshot as one model's library thumbnail — the camera-icon button over
	 * the model detail dialog's {@code <model-preview>} in {@code model-detail-dialog.js}, which
	 * captures the three.js canvas client-side (Rule L-7 — the dialog itself makes no bridge call,
	 * {@code model-library-mode.js} owns this write, same convention as {@link #CMD_SAVE_MODEL}).
	 * Payload: {@code { libraryId, modelId, imageDataUrl } } where {@code imageDataUrl} is a
	 * {@code data:image/png;base64,...} string (a canvas {@code toDataURL('image/png')} result).
	 * Fails with status 400 if {@code imageDataUrl} isn't shaped like a base64 PNG data URL, 404 for
	 * an unknown library/model, 409 if the owning library is read-only (including the
	 * always-read-only bundled library — a bundled model can never carry a user-generated
	 * thumbnail). Responds with the full refreshed {@code ModelLibraryState}, same convention as
	 * {@link #CMD_SAVE_MODEL}; the grid/list thumbnails pick up the change from the row's own
	 * {@code hasThumbnail} flag, no separate push.
	 */
	public static final String CMD_SAVE_MODEL_THUMBNAIL = "saveModelThumbnail";

	/**
	 * Returns the user's per-library enable/disable preference for each of
	 * {@code rbxslicer-model}'s always-present bundled libraries, as a flat JSON array of
	 * {@code { id, displayName, enabled, open } } — {@code enabled} is the persisted preference
	 * ({@code ModelLibraryRegistryStore#isBundledLibraryEnabled}), {@code open} is whether that
	 * library is actually loaded in this running session ({@code ModelLibraryManager#findLibrary}).
	 * The two can disagree: turning a library back on only takes effect on the next relaunch (see
	 * {@link #CMD_SET_LIBRARY_PREFERENCE}), so {@code enabled=true, open=false} is an expected,
	 * truthful state the UI should surface, not a bug. Backs the Settings &gt; Libraries page.
	 */
	public static final String CMD_GET_LIBRARY_PREFERENCES = "getLibraryPreferences";

	/**
	 * Sets one bundled library's enable/disable preference. Payload: {@code { id, enabled } }.
	 * Disabling a currently-open library ejects it immediately (same effect as
	 * {@link #CMD_CLOSE_LIBRARY} on a bundled id). Enabling only persists the preference — it does
	 * not reopen the library in this session; the UI should show it as "reopens next time
	 * rbxslicer starts" until then. Responds with the full refreshed array, same shape as
	 * {@link #CMD_GET_LIBRARY_PREFERENCES}.
	 */
	public static final String CMD_SET_LIBRARY_PREFERENCE = "setLibraryPreference";

	/**
	 * Opens a URL in the platform's default web browser (never inside the embedded JCEF browser,
	 * which has no general external-navigation support — see Rule S-1's app://+localhost
	 * allowlist). Payload: {@code { url } }. Backs the Settings &gt; Information page's third-party
	 * library website/license/repository links. Rejects with status 400 for anything other than an
	 * {@code https://} URL — the caller only ever sends the handful of URLs hardcoded into
	 * {@code settings-mode.js}, but Java still refuses on principle rather than handing an
	 * unvalidated string straight to {@code Desktop.browse} (Rule S-3).
	 */
	public static final String CMD_OPEN_EXTERNAL_URL = "openExternalUrl";

	// -------------------------------------------------------------------------
	// Printer discovery (Workspace's printers panel + Add Printer modal)
	// -------------------------------------------------------------------------

	/**
	 * Starts network discovery — both Root-server discovery (UDP + unauthenticated
	 * {@code whoareyou}) and network-printer discovery on any already-paired Root — for as long as
	 * the Add Printer modal is open. No payload. Results arrive by push
	 * ({@link #PUSH_STATE_UPDATE}'s {@code discovery} field), not by polling this command again.
	 * Responds with the current {@code DiscoveryState} ({@code {scanning, roots,
	 * discoveredPrinters}}) so the modal has something to render before the first push lands.
	 * {@link #CMD_STOP_PRINTER_DISCOVERY} is the required counterpart — every close route the modal
	 * has (Cancel, its own close button, Escape, backdrop click) must call it, or the periodic
	 * multicast/HTTP scan keeps running after the modal is gone.
	 */
	public static final String CMD_START_PRINTER_DISCOVERY = "startPrinterDiscovery";

	/**
	 * Stops both discovery services started by {@link #CMD_START_PRINTER_DISCOVERY}. No payload,
	 * empty response. Idempotent — safe to call even if discovery isn't running.
	 */
	public static final String CMD_STOP_PRINTER_DISCOVERY = "stopPrinterDiscovery";

	/**
	 * Pairs a Root server found by discovery (or {@link #CMD_PROBE_ROOT}) with its PIN — the
	 * authenticated {@code listPrinters} call is what actually validates it (401 means wrong PIN).
	 * Payload: {@code { serverAddress, pin } }; {@code serverAddress} is resolved against the
	 * server's own most recent discovery snapshot, never trusted as a fresh object from the wire.
	 * Responds with the refreshed {@code DiscoveryState}, same convention as the other discovery
	 * commands — a paired Root's {@code paired} flag flips immediately in the response, and its
	 * printers (if any are already known) start appearing once network-printer discovery's next
	 * tick reaches it.
	 */
	public static final String CMD_PAIR_ROOT = "pairRoot";

	/**
	 * Manual "add by IP or hostname" — a one-shot, blocking probe of a single address via the same
	 * unauthenticated {@code whoareyou} endpoint the periodic scan uses, independent of whether that
	 * scan is running. Payload: {@code { address } }. Fails with 404 if the address doesn't respond
	 * as a Root server. On success the found Root is merged into the discovery snapshot so it
	 * appears in the modal immediately, before the next scan tick. Responds with the refreshed
	 * {@code DiscoveryState}.
	 */
	public static final String CMD_PROBE_ROOT = "probeRoot";

	/**
	 * Registers and persists a discovered network printer. Payload: {@code { printerId,
	 * serverAddress } } — both resolved against the current discovered-printers snapshot, never
	 * trusted as a fresh object from the wire. Fails with 404 if the printer isn't in that snapshot,
	 * or if its Root isn't currently paired ({@link #CMD_PAIR_ROOT} must succeed first). Responds
	 * with the refreshed {@code DiscoveryState}; the newly registered printer itself reaches the
	 * printers panel via {@link #PUSH_STATE_UPDATE}'s {@code printers} field, the same path every
	 * other printer-set change (USB plug/unplug, status change) already uses.
	 */
	public static final String CMD_ADD_NETWORK_PRINTER = "addNetworkPrinter";

	/**
	 * Adds and connects an in-process virtual printer — no hardware or network involved (see
	 * {@code org.rbxslicer.printer.virtual}). Payload: {@code { model, displayName, head } } — {@code
	 * model} is one of the ids from {@code getAppState}'s {@code printerModels} (e.g. {@code
	 * "RBX01"}); {@code displayName} may be blank, in which case the model's own name is used;
	 * {@code head} is an optional print head id (omitted/blank = the model's first compatible
	 * head). Fails with 400 if {@code model} is blank or not a known printer model, or {@code head}
	 * is unknown or not compatible with it. Responds with the
	 * refreshed {@code printers} array; the new card itself also reaches the printers panel via
	 * {@link #PUSH_STATE_UPDATE}'s {@code printers} field, the same path every other printer-set
	 * change uses.
	 */
	public static final String CMD_ADD_VIRTUAL_PRINTER = "addVirtualPrinter";

	/**
	 * Sets the active printer in the Workspace printers panel. Payload: {@code { identity } }.
	 * Fails with 404 if {@code identity} isn't currently tracked. Responds with {@code {
	 * activePrinterId } }; the selection itself (and, once a printer is active, its projects —
	 * see {@link #CMD_CLOSE_PROJECT}) also reaches every mounted component via
	 * {@link #PUSH_STATE_UPDATE}'s {@code activePrinterId}/{@code projects} fields, the same path
	 * every other printer-panel change already uses. Named for what it sets, {@code
	 * activePrinterId}, rather than "select" — see {@code PrinterPanelCoordinator}'s own Javadoc
	 * on why there is exactly one selection concept, not a separate "select" vocabulary layered on
	 * top of "active".
	 */
	public static final String CMD_SET_ACTIVE_PRINTER = "setActivePrinter";

	/**
	 * Removes ("ejects") a tracked printer entirely — see
	 * {@code PrinterSubsystem#removePrinter(RegisteredPrinter)}. Payload: {@code { identity } }.
	 * Fails with 404 if {@code identity} isn't currently tracked, 400 if it's a USB printer (no
	 * removal path exists for USB — see that method's Javadoc). Non-destructive to hardware: a
	 * network or virtual printer removed this way can always be re-added. Responds with the
	 * refreshed {@code printers} array; the panel itself updates via {@link #PUSH_STATE_UPDATE},
	 * same convention as every other printer-set change.
	 */
	public static final String CMD_REMOVE_PRINTER = "removePrinter";

	/**
	 * Closes one project on the active printer's project list. Payload: {@code { path } } — the
	 * project's {@code ProjectSummary#getPath()}, stringified; {@code null}/absent selects the
	 * project's one unsaved entry (a project with no path yet), of which at most one can exist.
	 * Non-destructive — same "remove from the list, never touch the file" convention as
	 * {@link #CMD_CLOSE_LIBRARY} on a model library: this is the registry (open == registered), not
	 * a set of live editor tabs. If the closed project was the printer's active one (see
	 * {@link #CMD_SET_ACTIVE_PROJECT}), the next entry in the list becomes active. Fails with 404
	 * if the active printer has no such project. Responds with {@code {} }; the refreshed project
	 * list reaches the panel via {@link #PUSH_STATE_UPDATE}'s {@code projects} field, same
	 * convention as {@link #CMD_REMOVE_PRINTER}.
	 */
	public static final String CMD_CLOSE_PROJECT = "closeProject";

	/**
	 * Opens a native SAVE-mode file chooser and, on a name, creates a new empty project there
	 * against the <b>active</b> printer (see {@code ProjectManager#createProject}/{@code
	 * #saveProjectAs}) — the "Create new project" branch of the "Add project" sidebar footer
	 * action in {@code workspace-mode.js} (see {@link #CMD_OPEN_PROJECT} for its sibling "Open
	 * existing project" branch), also reachable from the File menu's "New project" item. The
	 * typed name is stamped as the project's display name, and {@code .rbxproj} is appended if the
	 * user didn't type it — same convention as {@link #CMD_CREATE_LIBRARY}. No payload. Fails with
	 * status 404 if no printer is active — projects can't float free — status 400 if the resolved
	 * path already exists (an existing archive is never overwritten, {@link #CMD_OPEN_PROJECT} is
	 * the way to open it), and status 0 with message {@code "cancelled"} if the dialog is
	 * dismissed. Responds with {@code {} }; unlike {@link #CMD_CREATE_LIBRARY} (which has no push
	 * of its own), the refreshed project list reaches the panel via {@link #PUSH_STATE_UPDATE}'s
	 * {@code projects} field, same convention as {@link #CMD_CLOSE_PROJECT}.
	 */
	public static final String CMD_CREATE_PROJECT = "createProject";

	/**
	 * Opens a native file chooser restricted to {@code .rbxproj} files and, on a selection,
	 * registers it on the <b>active</b> printer's project list (see {@code
	 * ProjectManager#registerExistingProject} — metadata-only, the archive itself is not loaded;
	 * there is no Prepare screen yet to open it into) — the "Open existing project" branch of the
	 * "Add project" sidebar footer action in {@code workspace-mode.js} (see
	 * {@link #CMD_CREATE_PROJECT} for its sibling "Create new project" branch), also reachable
	 * from the File menu's "Open project" item. Fails with status 404 if no printer is
	 * active, status 400 if the selection isn't a readable {@code .rbxproj}, and status 0 with
	 * message {@code "cancelled"} if the dialog is dismissed. Responds with {@code {} }; the
	 * refreshed project list reaches the panel via {@link #PUSH_STATE_UPDATE}'s {@code projects}
	 * field, same convention as {@link #CMD_CREATE_PROJECT}/{@link #CMD_CLOSE_PROJECT}.
	 *
	 * <p>An optional {@code path} payload field names the archive directly and skips the dialog —
	 * how a {@code .rbxproj} the OS asked the app to open (see {@link #PUSH_OPEN_FILES}) is opened.
	 * It must end in {@code .rbxproj} (400 otherwise); everything after the dialog is unchanged.
	 *
	 * <p>If the project was last used on a printer model other than the active printer's (or no
	 * printer is active), nothing is opened and the response is {@code { printerChoice: { path,
	 * projectName, modelId, modelName, currentPrinter, matchingPrinters, canCreateVirtual } }},
	 * where a printer is {@code { identity, name, modelName }} and {@code currentPrinter} may be
	 * {@code null}. The UI asks the user and sends the command again with that {@code path} and a
	 * {@code target: { kind: "current" | "printer" | "virtual", identity? }}; {@code identity} is
	 * required for {@code "printer"}. A malformed target is 400. Opening records the printer's
	 * model in the archive.
	 *
	 * <p>If a tracked printer already lists the file, it is not opened again: that printer becomes
	 * the active one with the project as its active project, any {@code target} is ignored, and the
	 * response is {@code {}}.
	 */
	public static final String CMD_OPEN_PROJECT = "openProject";

	/**
	 * Makes one of the active printer's <i>open</i> (registered) projects its <i>active</i>
	 * (loaded) one — see {@code ProjectManager}'s "Open vs. active" Javadoc. Payload:
	 * {@code { path } } — the project's {@code ProjectSummary#getPath()}, stringified, same
	 * convention as {@link #CMD_CLOSE_PROJECT}. Loads the archive (a real
	 * {@code IProjectReader#read}, not the metadata-only read {@link #CMD_OPEN_PROJECT} does),
	 * replacing whichever project was previously active for that printer — at most one active
	 * project per printer, kept loaded until something else is activated, the project is closed or
	 * forgotten, or the printer is ejected. {@link #CMD_CREATE_PROJECT}/{@link #CMD_OPEN_PROJECT}
	 * both activate the project they add, so this command is mainly reached by clicking a
	 * different row in an already-populated list. Fails with 404 if no printer is active or it has
	 * no such project, 400 if the archive fails to load (the previous active project, if any, is
	 * left in place). Responds with {@code {} }; the refreshed project list — each row's own
	 * {@code active} flag — reaches the panel via {@link #PUSH_STATE_UPDATE}'s {@code projects}
	 * field, same convention as every other project command.
	 */
	public static final String CMD_SET_ACTIVE_PROJECT = "setActiveProject";

	/**
	 * Selects the print profile (the Prepare view's Quality picker) on the <b>active</b> printer's
	 * active project and saves it. Payload: {@code { id } } — one of the {@code options} ids in
	 * {@link #PUSH_STATE_UPDATE}'s {@code printProfiles}, i.e. a profile for the printer's fitted
	 * head. Fails with 404 if no printer is active or it has no active project, 409 if no head is
	 * fitted, 400 if {@code id} is blank or isn't one of that head's profiles. Responds with
	 * {@code {} }; the refreshed {@code printProfiles} reaches the panel by push. The selection is
	 * also re-evaluated host-side whenever the fitted head or active project changes (same id if
	 * the new head has it, else {@code normal}).
	 */
	public static final String CMD_SET_PRINT_PROFILE = "setPrintProfile";

	/**
	 * Sets or clears per-setting overrides of the selected print profile (the Prepare view's Print
	 * settings panel) on the <b>active</b> printer's active project and saves. Payload:
	 * {@code { overrides: { <cura setting id>: value | null } } } — only the ids listed in
	 * {@link #PUSH_STATE_UPDATE}'s {@code printProfiles.settings} are accepted; {@code null}
	 * clears that override, and a value equal to the selected profile's own is dropped rather than
	 * stored. Thickness controls are sent as counts ({@code wall_line_count}, {@code bottom_layers}).
	 * Fails with 404 if no printer is active or it has no active project, 409 if no head is fitted
	 * or no profile is selected, 400 for an unknown id, a wrong type, an out-of-range value, or
	 * overrides that leave the profile invalid. All-or-nothing. Responds with {@code {} }; the
	 * refreshed {@code printProfiles} reaches the panel by push. Overrides are cleared host-side
	 * whenever the selected profile or the fitted head changes.
	 */
	public static final String CMD_SET_PRINT_SETTINGS = "setPrintSettings";

	/**
	 * Opens a native file chooser restricted to {@code .stl}/{@code .obj}/{@code .step}/{@code .stp} files and adds the
	 * selection to the *active* printer's active project, centred on the print volume — the "From
	 * file" branch of the Prepare view's "Add model" action. No payload. Fails with 404 if no
	 * printer or active project, 409 if the project has never been saved, 400 if the file isn't a
	 * readable mesh, and status 0 with message {@code "cancelled"} if the dialog is dismissed.
	 * Responds with {@code {index, fileName}}; the model itself reaches the viewport via
	 * {@code PUSH_STATE_UPDATE}'s {@code projectModels} field. Reading the file does not hold up other
	 * commands, so the user may have moved to another project by the time it is added (to the one that
	 * was active when asked): {@code index} is then left out.
	 */
	public static final String CMD_ADD_PROJECT_MODEL_FROM_FILE = "addProjectModelFromFile";

	/**
	 * Assigns a top-level model of the *active* project to an extruder and saves the
	 * {@code .rbxproj}. Payload {@code { index, extruder, path? }} — {@code index} is a
	 * {@code projectModels} index, {@code extruder} 0 or 1. For a group, {@code path} names a node
	 * below it: the {@code part} indices to follow, one per level of nesting; omitted or empty, every
	 * leaf of the model is assigned (as for a path to a group). Fails with 404 if no printer,
	 * project, model or node, 400 for a bad extruder or path. Responds {@code {}}; the change
	 * reaches the UI via {@code PUSH_STATE_UPDATE}'s {@code projectModels}.
	 */
	public static final String CMD_SET_PROJECT_MODEL_EXTRUDER = "setProjectModelExtruder";

	/**
	 * Gathers top-level models of the *active* project into one new group and saves the
	 * {@code .rbxproj}. Payload {@code { indices, name }} — at least two distinct
	 * {@code projectModels} indices and a non-blank name. The group (a user group, whose members
	 * Arrange may pack separately) sits at the lowest index; the other members leave the top level,
	 * so later indices shift down. A member that is already a group goes in whole. Nothing moves on
	 * the bed. Fails with 400 for a bad payload or a model with no stored mesh, 404 if no printer,
	 * project or model, 409 while the project is slicing. Responds {@code { index }} — the new
	 * group's; the group itself reaches the UI via {@code PUSH_STATE_UPDATE}'s {@code projectModels}.
	 */
	public static final String CMD_GROUP_PROJECT_MODELS = "groupProjectModels";

	/**
	 * Uniformly rescales a top-level model of the *active* project and saves the {@code .rbxproj}.
	 * Payload {@code { index, scale }} — {@code scale} a factor in 0.1–10 (1 = 100%). The placed
	 * model's bottom-centre stays put, so it keeps resting on the bed. Same errors and response
	 * as {@link #CMD_SET_PROJECT_MODEL_EXTRUDER}.
	 */
	public static final String CMD_SET_PROJECT_MODEL_SCALE = "setProjectModelScale";

	/**
	 * Places and orients a top-level model of the *active* project and saves the {@code .rbxproj}.
	 * Payload {@code { index, x, y, z, turn, lean, twist }} — {@code x}/{@code y}/{@code z} is where
	 * the model's world bounding-box bottom-centre (centre x, centre y, min z) should sit, in bed
	 * mm ({@code z >= 0}); {@code turn}/{@code lean}/{@code twist} are the stored Euler angles in
	 * degrees, each in -180–180. Scale is kept. Same errors and response as
	 * {@link #CMD_SET_PROJECT_MODEL_EXTRUDER}.
	 */
	public static final String CMD_SET_PROJECT_MODEL_PLACEMENT = "setProjectModelPlacement";

	/**
	 * Removes a top-level model from the *active* project and saves the {@code .rbxproj}. Payload
	 * {@code { index, path? }} — a {@code projectModels} index; later models' indices shift down by
	 * one. With {@code path} (the {@code part} indices to follow below the group, one per level) only
	 * that node is removed: a group left with one child becomes that child where that moves nothing,
	 * one left with none is removed. Undoable via {@link #CMD_UNDO_PROJECT}. The removed mesh stays in the archive (never
	 * pruned). Fails with 404 if no printer, project, model or node. Responds {@code {}}; the
	 * change reaches the UI via {@code PUSH_STATE_UPDATE}'s {@code projectModels}.
	 */
	public static final String CMD_REMOVE_PROJECT_MODEL = "removeProjectModel";

	/**
	 * Dissolves a user group of the *active* project and saves the {@code .rbxproj}. Payload
	 * {@code { index, path? }} — as {@link #CMD_REMOVE_PROJECT_MODEL}: a {@code projectModels} index,
	 * and with {@code path} a group nested inside it. The group's children take its place in its
	 * parent, in order, so later indices shift up; each keeps its world placement. Only a group the
	 * user made ({@code origin} {@code "USER"}) can be dissolved — fails with 400 for a leaf or an
	 * imported multi-part ({@code "SPLIT"}) group, 404 if no printer, project, model or node, 409
	 * while the project is slicing. Responds {@code {}}; the change reaches the UI via
	 * {@code PUSH_STATE_UPDATE}'s {@code projectModels}.
	 */
	public static final String CMD_UNGROUP_PROJECT_MODEL = "ungroupProjectModel";

	/**
	 * Locks or unlocks a user group of the *active* project and saves the {@code .rbxproj}. Payload
	 * {@code { index, locked }} — a {@code projectModels} index (top-level groups only) and a boolean.
	 * A locked group is packed as one block by Arrange even when "pack grouped models separately" is
	 * on; nothing moves. Only a group the user made ({@code origin} {@code "USER"}) can be locked —
	 * fails with 400 for a leaf, an imported multi-part ({@code "SPLIT"}) group or a non-boolean
	 * {@code locked}, 404 if no printer, project or model, 409 while the project is slicing.
	 * Responds {@code {}}; the change reaches the UI via {@code PUSH_STATE_UPDATE}'s
	 * {@code projectModels}, where a locked group carries {@code locked: true}.
	 */
	public static final String CMD_SET_PROJECT_GROUP_LOCKED = "setProjectGroupLocked";

	/**
	 * Undoes the last model-tree edit of the *active* project (add, delete, scale, placement, group,
	 * ungroup, extruder, lock, Arrange) and saves the {@code .rbxproj}. Payload {@code {}}. Each
	 * project has its own history, kept in memory while it is open. Responds {@code {done}} —
	 * {@code false} when there was nothing to undo; 404 if no printer or project is active, 409 while
	 * the project is slicing. The restored models reach the UI via {@code PUSH_STATE_UPDATE}'s
	 * {@code projectModels}, and {@code projectUndo} ({@code {canUndo, canRedo}}) says what is left.
	 */
	public static final String CMD_UNDO_PROJECT = "undoProject";

	/** Redoes what {@link #CMD_UNDO_PROJECT} undid, until the next edit. Same payload, response and errors. */
	public static final String CMD_REDO_PROJECT = "redoProject";

	/**
	 * Copies a top-level model or group of the *active* project to the app's model clipboard (a deep
	 * copy held in memory: names, extruders, placements, group kind and lock, and every leaf's mesh
	 * bytes, so it can be pasted into another project too). Payload {@code { index }} — a
	 * {@code projectModels} index. Replaces whatever was copied before. Nothing in the project
	 * changes, so it is not an undo step. Fails with 400 for a bad payload or a model with no stored
	 * mesh, 404 if no printer, project or model. Responds {@code {}}.
	 */
	public static final String CMD_COPY_PROJECT_MODEL = "copyProjectModel";

	/**
	 * Pastes the model clipboard into the *active* project as a new top-level model or group and
	 * saves the {@code .rbxproj}. Payload {@code {}}. The copy is offset 10 mm in X and Y from the
	 * model it was copied from (from the previous paste, on a repeated paste) and kept inside the
	 * printer's build volume. One undo step ({@link #CMD_UNDO_PROJECT}). Fails with 409 if nothing was
	 * copied, the project has never been saved, or it is slicing; 404 if no printer or project is
	 * active. Responds {@code { index }} — the new model's; it reaches the UI via
	 * {@code PUSH_STATE_UPDATE}'s {@code projectModels}.
	 */
	public static final String CMD_PASTE_PROJECT_MODEL = "pasteProjectModel";

	/**
	 * Slices one project through {@code SliceWorkflow} (project → CuraEngine → post processor →
	 * gcode written back into the {@code .rbxproj}). Payload: {@code { projectId? }} — a
	 * {@code projects[].id}; absent selects the *active* printer's active project. Any number of
	 * projects may slice at once (a few run, the rest queue); while one slices it refuses edits (409).
	 * The response arrives only when the slice <b>ends</b>: {@code {status, message}} with status
	 * {@code SUCCEEDED}/{@code NOT_STALE}/{@code CANCELLED}/{@code FAILED} — a failed slice is a
	 * normal response, not a command failure, so the UI can show {@code message}. Progress rides
	 * {@link #PUSH_STATE_UPDATE}'s {@code slices} field: {@code {<project id>: {phase, progress}}},
	 * always the whole map, {@code {}} when idle. Fails with 404 if no such project (or no printer or
	 * active project), 409 if that project is already slicing, was never saved or has no models, or
	 * its printer has no resolved head.
	 */
	public static final String CMD_SLICE_PROJECT = "sliceProject";

	/**
	 * Asks one project's running {@link #CMD_SLICE_PROJECT} to stop at its next checkpoint (not
	 * mid-CuraEngine). Payload: {@code { projectId? }}, as for {@link #CMD_SLICE_PROJECT}; other
	 * projects' slices carry on. Responds {@code {}}, a no-op when that project isn't slicing. The
	 * pending slice command then resolves with status {@code CANCELLED}.
	 */
	public static final String CMD_CANCEL_SLICE = "cancelSlice";

	/**
	 * Sends a project's cached slice to the printer the project belongs to and starts printing it.
	 * Payload: {@code { projectId? }} — a {@code projects[].id}; absent selects the *active* project.
	 * Over USB the gcode streams to the printer; for a printer behind a Root it is copied to the Root
	 * (statistics first, then SFTP) and the Root is told to print it. The response arrives when the
	 * printer has been <b>told to start</b>, as {@code {}} — the print itself is then running; before
	 * that, progress rides {@link #PUSH_STATE_UPDATE}'s {@code printJobs} field:
	 * {@code {<printer identity>: {jobId, phase, progress, totalLines, projectName, duration,
	 * layerCount, ...}}}, always the whole map, with {@code phase} {@code TRANSFERRING}/{@code STARTING}
	 * (then {@code progress} is the transfer's 0..1 fraction) or {@code PRINTING} (then the entry also
	 * carries {@code startedAt} (epoch ms), {@code line} (the printer's line number), and, worked out
	 * from the slice the job keeps, {@code time} (seconds on the estimate's clock, of {@code duration}),
	 * {@code layer}, {@code z}, {@code speed} and {@code gcode}: {@code [{line, text}]} around
	 * {@code line}). Fails with 404 if there is no such project, 409 if the
	 * project was never saved or sliced, its slice is out of date, the printer isn't connected or idle,
	 * its door is open (with safety features on), its head has no power, it has no SD card, a job is
	 * already being sent to it, the transfer failed, or the transfer was cancelled meanwhile.
	 */
	public static final String CMD_SEND_TO_PRINTER = "sendToPrinter";

	/**
	 * Saves a project's cached slice (the post-processed gcode) to a file the user picks. Payload:
	 * {@code {projectId?}} (default the active project). Refuses first, before any dialog, with 404 if
	 * there is no such project and 409 if it was never saved or sliced or its slice is out of date;
	 * otherwise pops a native SAVE-mode dialog starting in the project's folder as
	 * {@code <project name>.gcode} (appending {@code .gcode} if the typed name doesn't end in it), then writes the slice byte for byte, replacing any file there. Rejects with message
	 * {@code cancelled} if the dialog is dismissed, and re-checks the slice afterwards (409) since the
	 * project may have been edited meanwhile. Responds {@code {} }.
	 */
	public static final String CMD_EXPORT_GCODE = "exportGcode";

	/**
	 * Pauses the <b>active</b> printer's running print. Payload: {@code {} }. Fails with 404 if no
	 * printer is active, 409 if it isn't connected, has no job running, is already paused, or
	 * rejected the command or didn't answer in time. Responds {@code {} } once acknowledged; the
	 * paused state arrives by push as the printer's {@code paused} status.
	 */
	public static final String CMD_PAUSE_PRINT = "pausePrint";

	/**
	 * Resumes the <b>active</b> printer's paused print. Payload: {@code {} }. Fails as
	 * {@link #CMD_PAUSE_PRINT} does, with 409 when the printer isn't paused.
	 */
	public static final String CMD_RESUME_PRINT = "resumePrint";

	/**
	 * Cancels the <b>active</b> printer's print, or the transfer of a job still on its way to it.
	 * Payload: {@code {} }. Over USB this switches the heaters off, aborts, waits for the printer to
	 * settle and runs the cancel macro, so the response can take many seconds; a Root does all of
	 * that itself. Responds {@code {} } when done. A running print must be paused first (a transfer
	 * still on its way is exempt). Fails with 404 if no printer is active, 409 if it isn't connected,
	 * the print isn't paused, or the printer never settled.
	 */
	public static final String CMD_CANCEL_PRINT = "cancelPrint";

	/**
	 * A project's cached slice (default: the *active* printer's active project's), as the Preview
	 * screen's summary. Payload: {@code { projectId? }}. Responds with {@code {slicedAt, extrusionsUrl, travelsUrl, predictedDuration,
	 * toolChanges, speed: {min, max}, layers: [{z, height, extrusionEnd, travelEnd, seconds}],
	 * typeVolumes: [6 x mm3], nozzles: [{index, volume}], reels: [{extruder, name, colourHex,
	 * volumeMm3, lengthM, grams}]}}. {@code extrusionsUrl}/{@code travelsUrl} are
	 * {@code app://slice-preview/...} binary float32 buffers (11 and 6 floats per segment, see
	 * {@code GcodeToolpath}); a layer's segments end at its {@code extrusionEnd}/{@code travelEnd}
	 * count. Fails with 404 if there is no printer, no saved active project, or the project has
	 * never been sliced. Whether the cache is out of date rides {@link #PUSH_STATE_UPDATE}'s
	 * {@code sliceStatus} field ({@code {slicedAt, stale}}, {@code null} when there is no cache).
	 */
	public static final String CMD_GET_SLICE_PREVIEW = "getSlicePreview";

	/**
	 * The slice a printer is printing, as the Monitor's live gcode view's summary — the same shape as
	 * {@link #CMD_GET_SLICE_PREVIEW}'s response, kept from the job the app sent. Payload:
	 * {@code {printerId}} (a printer's {@code identity}). {@code extrusionsUrl}/{@code travelsUrl}/
	 * {@code timelineUrl} are {@code app://print-job-preview/<printer>/...} buffers. Fails with 404 if
	 * that printer has no job this app started. Where the print is on it rides {@link #PUSH_STATE_UPDATE}'s
	 * {@code printJobs} entry for the printer.
	 */
	public static final String CMD_GET_PRINT_JOB_PREVIEW = "getPrintJobPreview";

	/**
	 * Adds a library model to the *active* printer's active project, centred on the print volume
	 * — the library detail dialog's "Add to project". Payload: {@code {libraryId, modelId}}. Fails
	 * with 404 for an unknown library/model or no active printer/project, 409 if the project has
	 * never been saved. Responds with {}; the model reaches the viewport via the
	 * {@code projectModels} push.
	 */
	public static final String CMD_ADD_LIBRARY_MODEL_TO_PROJECT = "addLibraryModelToProject";

	/**
	 * Also imports a project model into a library — offered after "Add model → From file".
	 * Payload: {@code {index, libraryId}}, {@code index} being the {@code projectModels} entry's.
	 * Fails with 404 for an unknown model/library, 409 if the library is read-only. Responds with
	 * the full refreshed {@code ModelLibraryState}, same convention as {@link #CMD_ADD_MODEL}.
	 */
	public static final String CMD_ADD_PROJECT_MODEL_TO_LIBRARY = "addProjectModelToLibrary";

	/**
	 * Starts pushing the <b>active</b> printer's live {@code PrinterState} detail —
	 * nozzle/bed/chamber temperatures, attached head, loaded reels, door — for as long as the
	 * Monitor idle status page is open. No payload — there is no separate "watched printer"
	 * identity, it always follows the panel's own {@link #CMD_SET_ACTIVE_PRINTER} selection (see
	 * {@code MonitorCoordinator}'s own Javadoc on why a second identity would just be a redundant
	 * source of truth). Fails with 404 if no printer is currently active. Responds with the
	 * current {@code PrinterStateDetail} so the page has something to render before the first push
	 * lands; every subsequent change — including an active-printer change, pushed immediately
	 * rather than waiting for that printer's next poll tick — reaches {@link #PUSH_STATE_UPDATE}'s
	 * {@code printerState} field, not by polling this command again. Dialog-scoped like
	 * {@link #CMD_START_PRINTER_DISCOVERY}. {@link #CMD_STOP_PRINTER_DETAIL} is the required
	 * counterpart. Deliberately separate from {@code getAppState}'s {@code printers} array/{@link
	 * #PUSH_STATE_UPDATE}'s {@code printers} field — see {@code PrinterJson#printerSummaryJson}'s
	 * Javadoc on why that summary stays coarse rather than carrying every connected printer's
	 * temperature drift on every poll tick.
	 */
	public static final String CMD_START_PRINTER_DETAIL = "startPrinterDetail";

	/**
	 * Stops whatever detail push {@link #CMD_START_PRINTER_DETAIL} started. No payload, empty
	 * response. Idempotent — safe to call even if no detail push is running. Every
	 * close/navigate-away route the Monitor idle status page has must call this, or the printer
	 * keeps being polled for detail after the page is gone (same convention as
	 * {@link #CMD_STOP_PRINTER_DISCOVERY}).
	 */
	public static final String CMD_STOP_PRINTER_DETAIL = "stopPrinterDetail";

	/**
	 * Starts the Monitor's Camera tab feed for the <b>active</b> printer: Java takes a 1080p
	 * snapshot from the printer's Root camera at once and then five seconds after each one
	 * finishes, and pushes {@code {cameraFrame: {identity, rev?, capturedAt?, error?}}} through
	 * {@link #PUSH_STATE_UPDATE} as each lands. The picture itself is never in the push — the page
	 * loads it from {@code app://printer-camera/<identity>?rev=<rev>}. A failed snapshot pushes the
	 * same shape with {@code error} set (and the last good {@code rev}, so the page can keep
	 * showing it). No payload, empty response; fails with 404 if no printer is active. Idempotent.
	 * Dialog-scoped like {@link #CMD_START_PRINTER_DETAIL}: {@link #CMD_STOP_CAMERA_FEED} is the
	 * required counterpart.
	 */
	public static final String CMD_START_CAMERA_FEED = "startCameraFeed";

	/**
	 * Stops the feed {@link #CMD_START_CAMERA_FEED} started, drops every stored frame and pushes
	 * {@code {cameraFrame: null}}. No payload, empty response. Idempotent. Every route that
	 * leaves the Camera tab (another tab, closing Monitor, another mode, a printer with no
	 * camera) must call this, or the Root keeps being asked for pictures nobody is looking at.
	 */
	public static final String CMD_STOP_CAMERA_FEED = "stopCameraFeed";

	/**
	 * Sets the <b>active</b> printer's chamber (ambient LED) light. Payload:
	 * {@code { on: boolean, daylight?: boolean } } — {@code on} lights it at the printer's own
	 * colour, {@code on} with {@code daylight} lights it white, off is black; {@code daylight} is
	 * ignored when {@code on} is false. Fails with 400 if {@code on} isn't a boolean, 404 if no
	 * printer is active, 409 if the printer isn't connected, rejected the command or didn't answer
	 * in time. Responds with {@code {} } once the printer acknowledged; the resulting state
	 * arrives in {@link #PUSH_STATE_UPDATE}'s {@code printerState.lights} (see
	 * {@code PrinterStateDetail}), not this response. Light state is the host's record of what it
	 * last sent — the printer never reports it, so {@code lights} is {@code null} until the first
	 * command after connecting.
	 */
	public static final String CMD_SET_CHAMBER_LIGHT = "setChamberLight";

	/**
	 * Sets the <b>active</b> printer's print head light. Payload: {@code { on: boolean } }. Same
	 * failures, response and state-push contract as {@link #CMD_SET_CHAMBER_LIGHT}.
	 */
	public static final String CMD_SET_HEAD_LIGHT = "setHeadLight";

	/**
	 * Homes all axes of the <b>active</b> printer by running the {@code home_all}
	 * macro as an SD-card job (job id {@code M2}). Payload: {@code {} }. Fails with 404 if no
	 * printer is active, 409 if the printer isn't connected, isn't idle, rejected the job or didn't
	 * answer in time. Responds with {@code {} } once the printer acknowledged the job start — the
	 * homing itself is still running at that point, and shows up in {@link #PUSH_STATE_UPDATE}'s
	 * {@code printers} as the printer's {@code busy} status with a homing {@code detailToken}.
	 */
	public static final String CMD_HOME_ALL = "homeAll";

	/**
	 * Homes one axis of the <b>active</b> printer by running that axis's macro ({@code home_x},
	 * {@code home_y} or {@code home_z}; job ids {@code M25}–{@code M27}) as an SD-card job. Payload:
	 * {@code { axis: "x"|"y"|"z" } }. {@code home_z} homes and centres Y first so the bed probe is
	 * safe. Fails with 400 if {@code axis} isn't one of those, 404 if no printer is active, 409 if the
	 * printer isn't connected, isn't idle, rejected the job or didn't answer in time. Responds with
	 * {@code {} } once the printer acknowledged the job start; the homing itself shows up in
	 * {@link #PUSH_STATE_UPDATE}'s {@code printers} as {@link #CMD_HOME_ALL}'s does.
	 */
	public static final String CMD_HOME_AXIS = "homeAxis";

	/**
	 * Jogs one axis of the <b>active</b> printer by a relative distance ({@code G91}, {@code G0},
	 * {@code G90}). Payload: {@code { axis: "x"|"y"|"z", distance: number } } — {@code distance} is
	 * signed millimetres, non-zero, at most 50 in magnitude (the dial's top step). Fails with 400 if
	 * either is invalid, 404 if no printer is active, 409 if the printer isn't connected, isn't idle,
	 * rejected the move or didn't answer in time. Responds with {@code {} } once the printer
	 * acknowledged; the new head position arrives by push as {@code printerState.position}.
	 */
	public static final String CMD_JOG_AXIS = "jogAxis";

	/**
	 * Sets one heater's target on the <b>active</b> printer without changing whether it is on.
	 * Payload: {@code { heater: "nozzle0"|"nozzle1"|"bed"|"ambient", target: integer } } — degrees
	 * Celsius, 0 up to the heater's limit (a nozzle's is its head's maximum, the bed's 150, the
	 * chamber's 60). Fails with 400 if either is invalid, out of range, or names a nozzle the fitted
	 * head doesn't have, 404 if no printer is active, 409 if the printer isn't connected, isn't idle,
	 * rejected the command or didn't answer in time. Responds with {@code {} }; the new target
	 * arrives by push in {@code printerState}.
	 */
	public static final String CMD_SET_HEATER_TARGET = "setHeaterTarget";

	/**
	 * Switches a nozzle or the bed of the <b>active</b> printer on or off. Payload:
	 * {@code { heater: "nozzle0"|"nozzle1"|"bed", on: boolean } } — the chamber is automatic and has
	 * no on/off (400). Turning on heats to the heater's last known target, else the loaded reel's
	 * material temperature; with neither, fails with 409 "set a target first". Same failures,
	 * response and state-push contract as {@link #CMD_SET_HEATER_TARGET}.
	 */
	public static final String CMD_SET_HEATER_ON = "setHeaterOn";

	/**
	 * Ejects the filament on one reel of the <b>active</b> printer ({@code M121 E} for reel 0,
	 * {@code M121 D} for reel 1). Payload: {@code { reel: 0 | 1 } }. Fails with 400 if {@code reel}
	 * isn't 0 or 1, 404 if no printer is active, 409 if the printer isn't connected, isn't idle,
	 * has no filament loaded on that reel's extruder (see {@code ReelStateSummary#loaded}),
	 * rejected the command or didn't answer in time. Responds with {@code {} } once the printer
	 * acknowledged — the eject itself is still running at that point, and shows up in
	 * {@link #PUSH_STATE_UPDATE}'s {@code printers} as the printer's {@code busy} status with an
	 * ejecting-filament {@code detailToken}.
	 */
	public static final String CMD_EJECT_FILAMENT = "ejectFilament";

	/**
	 * Ejects the <b>active</b> printer's print head by running the {@code remove_head} macro as an
	 * SD-card job (job id {@code M20}). Payload: {@code {} }. Fails with 404 if no printer is
	 * active, 409 if no head is fitted, or the printer isn't connected, isn't idle, rejected the
	 * job or didn't answer in time. Responds with {@code {} } once the printer acknowledged the job
	 * start — the removal itself is still running at that point, and shows up in
	 * {@link #PUSH_STATE_UPDATE}'s {@code printers} as the printer's {@code busy} status with a
	 * remove-head {@code detailToken}.
	 */
	public static final String CMD_REMOVE_HEAD = "removeHead";

	/**
	 * Fits a library print head to the <b>active</b> printer, which must be virtual. Payload:
	 * {@code { head } } — a print head id from {@link #CMD_GET_PRINT_HEADS}. Fails with 404 if no
	 * printer is active, 400 if the active printer isn't virtual or the head is unknown or not
	 * compatible with its model. Responds with {@code {} }; the change reaches the printers panel
	 * via {@link #PUSH_STATE_UPDATE}'s {@code printers} field straight away — a virtual printer
	 * pushes its own state change, it isn't polled for it.
	 */
	public static final String CMD_SET_VIRTUAL_HEAD = "setVirtualHead";

	/**
	 * Loads a library material on (or empties) one reel of the <b>active</b> printer, which must
	 * be virtual. Payload: {@code { reel, material } } — {@code reel} is 0 or 1; {@code material}
	 * is a material id from {@link #CMD_GET_MATERIALS}, or {@code null} to empty the reel. Fails
	 * with 404 if no printer is active, 400 if the active printer isn't virtual, the reel isn't
	 * 0/1, the material is unknown, or — while {@link #CMD_GET_PRINTING_PREFERENCES}'s {@code
	 * enforceHardenedHeadForFilled} is on — a filled (abrasive) material is chosen for a
	 * non-hardened head. Responds with {@code {} }; reaches the panel like
	 * {@link #CMD_SET_VIRTUAL_HEAD}.
	 */
	public static final String CMD_SET_VIRTUAL_REEL = "setVirtualReel";

	/**
	 * Reads the Settings &gt; Print and Prepare page's preferences. Payload: {@code {} }. Responds with
	 * {@code { enforceHardenedHeadForFilled, safetyFeaturesEnabled } } — whether a filled
	 * (abrasive) material may only be chosen for a hardened print head, and whether safety
	 * features are enabled when macros are resolved (maintenance commands such as Remove head; a
	 * slice's gcode is the same either way). Both default {@code true}.
	 */
	public static final String CMD_GET_PRINTING_PREFERENCES = "getPrintingPreferences";

	/**
	 * Sets printing preferences. Payload: {@code { enforceHardenedHeadForFilled?, safetyFeaturesEnabled? } }
	 * — each a boolean, at least one present; fails with 400 otherwise. Responds with the refreshed {@link #CMD_GET_PRINTING_PREFERENCES} shape.
	 */
	public static final String CMD_SET_PRINTING_PREFERENCE = "setPrintingPreference";

	/**
	 * Packs the *active* project's models onto the printer's build volume without overlap, per the
	 * arrange preferences ({@link #CMD_GET_ARRANGE_PREFERENCES}), and saves the {@code .rbxproj}.
	 * Payload {@code {}}. Each top-level model or group moves as a block (a group split from one
	 * imported model never comes apart); only X, Y and the turn about the vertical change. Responds
	 * {@code { placed, unplaced }} — {@code unplaced} the names of anything too big to fit, which is
	 * left where it was while the rest are still arranged. Fails with 404 if no printer or project
	 * is active, 409 if the printer's build volume isn't known or the project is being sliced, 400
	 * for a model with no stored mesh. The new placements reach the UI via {@code PUSH_STATE_UPDATE}'s
	 * {@code projectModels}; indices don't change.
	 */
	public static final String CMD_ARRANGE_PROJECT = "arrangeProject";

	/**
	 * Reads the Settings > Print and Prepare page's arrange preferences. Payload {@code {}}. Responds
	 * {@code { spacingMm, rotation, anchor, regroupUserGroups }}: {@code spacingMm} 0–20 (default
	 * 2.5), {@code rotation} {@code none|quarter|fine} (default {@code quarter}: the model's own
	 * turn and a further 90 degrees; {@code fine} tries every 15), {@code anchor}
	 * {@code centre|frontLeft|frontRight|backLeft|backRight} (default {@code centre}),
	 * {@code regroupUserGroups} (default false: whether the members of a group made from several
	 * models are packed separately and stay in the group).
	 */
	public static final String CMD_GET_ARRANGE_PREFERENCES = "getArrangePreferences";

	/**
	 * Sets arrange preferences. Payload: any of {@code { spacingMm?, rotation?, anchor?, regroupUserGroups? }},
	 * at least one present; every value is checked before any is written, and a bad one fails with 400.
	 * Responds with the refreshed {@link #CMD_GET_ARRANGE_PREFERENCES} shape.
	 */
	public static final String CMD_SET_ARRANGE_PREFERENCE = "setArrangePreference";

	/**
	 * Reads the Settings &gt; Appearance page's preferences. Payload {@code {}}. Responds
	 * {@code { theme, darkTrayIcon }}: {@code theme} is {@code system} (follow the OS light/dark
	 * setting, the default), {@code light} or {@code dark}; {@code darkTrayIcon} is whether the
	 * Windows/Linux tray icon is black line art rather than the white default, and {@code null} on
	 * macOS, where the OS tints the icon and there is no choice (the page hides the row). The
	 * handshake response carries the same {@code theme} so the page can apply it before anything
	 * renders.
	 */
	public static final String CMD_GET_APPEARANCE_PREFERENCES = "getAppearancePreferences";

	/**
	 * Sets appearance preferences. Payload: any of {@code { theme?, darkTrayIcon? }}, at least one
	 * present; {@code theme} is one of {@code system|light|dark}, {@code darkTrayIcon} a boolean
	 * (400 on macOS). Every value is checked before any is written; anything else fails with 400.
	 * The tray icon redraws at once. Responds with the refreshed
	 * {@link #CMD_GET_APPEARANCE_PREFERENCES} shape.
	 */
	public static final String CMD_SET_APPEARANCE_PREFERENCE = "setAppearancePreference";

	/**
	 * Tells the shell the page's current chrome colour (the title bar strip's), so the native window
	 * behind the browser matches it — what shows before the first paint and during a live resize
	 * (Rule J-11). Sent after the handshake and whenever the theme, or the OS setting it follows,
	 * changes. Payload {@code {colour, palette}}: {@code colour} as {@code #RRGGBB} (400 otherwise),
	 * stored for the next launch; {@code palette} is {@code {surface3, surface4, text, text2, brand,
	 * surface2, border, text3, font?}}, the colours all {@code #RRGGBB} ({@code border} already flattened
	 * over {@code surface2}) and {@code font} the UI font stack. It styles the Windows/Linux title bar
	 * strip and its menus, is stored for the next launch, and is ignored if incomplete.
	 * Responds {@code {}}.
	 */
	public static final String CMD_SET_WINDOW_BACKGROUND = "setWindowBackground";

	/**
	 * Tells the shell where the clickable parts of the page are in the custom title bar strip. Payload
	 * {@code {hotspots: [{id, x, y, width, height}]}} in CSS pixels from the page's top-left (400 if
	 * the array, an {@code id}, or a number is missing or malformed); replaces the previous set, so
	 * {@code []} clears it. JBR's native title bar takes every mouse event in the strip and hands it to
	 * AWT, never to the browser, so a press on the page's own control there is relayed back as
	 * {@link #PUSH_TITLE_BAR_PRESS} (Rule J-10). Responds {@code {}}; a no-op off JBR.
	 */
	public static final String CMD_SET_TITLE_BAR_HOTSPOTS = "setTitleBarHotspots";

	/**
	 * Reads the Settings &gt; Notifications page's preferences. Payload {@code {}}. Responds
	 * {@code { enabled, delivery, printFinished, printFailed, printerOffline, reelLow, sliceFinished,
	 * sliceFailed, reelLowThresholdM }}: {@code enabled} is the master switch, {@code delivery} one of
	 * {@code app} (the title bar's list only), {@code native} (the operating system's notification centre
	 * only) or {@code both} (the default), the event fields are booleans (all on by default) and
	 * {@code reelLowThresholdM} the whole metres of filament left below which a reel counts as running low
	 * (default 20, 1-200).
	 */
	public static final String CMD_GET_NOTIFICATION_PREFERENCES = "getNotificationPreferences";

	/**
	 * Sets notification preferences. Payload: any of the {@link #CMD_GET_NOTIFICATION_PREFERENCES} fields,
	 * at least one; all are validated first and none stored if any is invalid (400). Responds with the
	 * refreshed {@link #CMD_GET_NOTIFICATION_PREFERENCES} shape.
	 */
	public static final String CMD_SET_NOTIFICATION_PREFERENCE = "setNotificationPreference";

	/** Removes one notification from the title bar's list. Payload {@code {id}} (400 unless a string); an unknown id is ignored. Responds {@code {}}; the list arrives by push. */
	public static final String CMD_DISMISS_NOTIFICATION = "dismissNotification";

	/** Empties the title bar's notification list. Payload {@code {}}. Responds {@code {}}; the list arrives by push. */
	public static final String CMD_CLEAR_NOTIFICATIONS = "clearNotifications";

	/** Marks every notification read (the bell pop-over was closed). Payload {@code {}}. Responds {@code {}}; the list arrives by push. */
	public static final String CMD_MARK_NOTIFICATIONS_SEEN = "markNotificationsSeen";

	// -------------------------------------------------------------------------
	// Push events (Java → JS) — Java calls executeJavaScript with these names
	// -------------------------------------------------------------------------

	/** JS receiver for menu actions (Rule M-1). */
	public static final String PUSH_MENU_ACTION = "window.__appBridge.onMenuAction";

	/**
	 * JS receiver for files the OS asked the app to open — a double-click on an associated file,
	 * "Open with", or a second launch on Windows/Linux (see {@code OpenFileQueue}). Called with an
	 * array of absolute paths, never before the bridge handshake has succeeded (anything earlier is
	 * held and delivered then). The UI opens each by extension: {@code .rbxproj} through
	 * {@link #CMD_OPEN_PROJECT} and {@code .rbxmlib} through {@link #CMD_OPEN_LIBRARY}, both with
	 * their {@code path} payload; the other associated types have no import path yet and are
	 * reported to the user instead.
	 */
	public static final String PUSH_OPEN_FILES = "window.__appBridge.onOpenFiles";

	/**
	 * JS receiver called, with no arguments, each time a native file dialog the host popped has
	 * closed — whether a file was chosen or the dialog was cancelled. The page greys itself out
	 * from the moment it issues a dialog-opening command ({@link #CMD_CREATE_PROJECT},
	 * {@link #CMD_OPEN_PROJECT}, {@link #CMD_CREATE_LIBRARY}, {@link #CMD_OPEN_LIBRARY},
	 * {@link #CMD_ADD_MODEL}, {@link #CMD_ADD_PROJECT_MODEL_FROM_FILE}, {@link #CMD_EXPORT_GCODE})
	 * and stays greyed until this arrives, because those commands' own responses can settle much
	 * later (an import runs after the dialog has closed).
	 */
	public static final String PUSH_NATIVE_DIALOG_CLOSED = "window.__appBridge.onNativeDialogClosed";

	/**
	 * JS receiver for state updates from background work (Rule B-6). First production callers:
	 * {@code PrinterPanelCoordinator} pushes {@code {printers: [...], activePrinterId: ...}} on
	 * every registered-printer or active-selection change, {@code PrinterDiscoveryCoordinator}
	 * pushes {@code {discovery: {...}}} on every discovery-scan tick, and {@code MonitorCoordinator}
	 * pushes {@code {printerState: {...}}} on every state change of whichever printer is active
	 * while {@link #CMD_START_PRINTER_DETAIL} is running — see each class's own Javadoc.
	 */
	public static final String PUSH_STATE_UPDATE = "window.__appBridge.onStateUpdate";

	/**
	 * JS receiver for a press on one of the title bar hotspots the page reported with
	 * {@link #CMD_SET_TITLE_BAR_HOTSPOTS}. Called with the hotspot's {@code id} string; the page acts on
	 * it as if it had been clicked. A press anywhere else in the strip is sent as {@code "titlebar"}.
	 */
	public static final String PUSH_TITLE_BAR_PRESS = "window.__appBridge.onTitleBarPress";

	/** JS receiver for title bar metric changes, e.g. on fullscreen/maximize transitions. */
	public static final String PUSH_TITLE_BAR_CHANGED = "window.__appBridge.onTitleBarChanged";

	private BridgeContract() {}
}
