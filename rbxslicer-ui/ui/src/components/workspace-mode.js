import { LitElement, html, css } from 'lit';
import { classMap } from 'lit/directives/class-map.js';
import { repeat } from 'lit/directives/repeat.js';
import { styleMap } from 'lit/directives/style-map.js';
import { bridge } from '../bridge/java-bridge.js';
import { AppStateController } from '../state/app-state.js';
import '../design-system/rbx-icon.js';
import '../design-system/rbx-button.js';
import '../design-system/icon-button.js';
import '../design-system/status-dot.js';
import { STATUS_LABEL } from './printer-card.js';
import { setWorkspaceCommands, workspaceCommand } from '../state/workspace-commands.js';
import { exportBlockedReason, formatStarted, isLivePrint, jobProgress, printControls, sendBlockedReason } from './print-job.js';
import './project-list.js';
import './add-printer-modal.js';
import './add-project-modal.js';
import './printer-choice-modal.js';
import './add-model-modal.js';
import './add-model-library-modal.js';
import './slice-progress-modal.js';
import './monitor-idle-mode.js';
import './prepare-view.js';
import './preview-view.js';
import '../design-system/tabs.js';
import { cssColour } from '../design-system/css-colour.js';

/** @typedef {import('../bridge/bridge-contract.js').PrinterSummary} PrinterSummary */
/** @typedef {import('../bridge/bridge-contract.js').ProjectSummary} ProjectSummary */

/**
 * The Workspace mode: a printers panel sidebar (this increment's real content) plus a main area
 * with a tab bar (Prepare/Preview, or Status plus Camera while Monitor is open), an info bar
 * naming the current project or printer, a per-view action strip, and the content itself —
 * `<prepare-view>`'s shell, a Preview placeholder, or `<monitor-idle-mode>`. Ported from
 * `ui_kits/rbxslicer/App.jsx`'s Workspace branch + `PrintersSidebar.jsx`. Clicking a card's Monitor
 * header action (`#openMonitor`) selects that printer and opens the Monitor idle status page for
 * it; clicking it again for the already-active, already-open printer closes Monitor and returns to
 * `_view` (Prepare or Preview) — same as `App.jsx`'s own `openMonitor`. A second header action,
 * eject, is real too (see `#removePrinter`). Selecting a card (`printer-card`'s `card-click`) calls
 * `setActivePrinter`; the active card alone renders its `<project-list>` (Rule L-9's own "restore
 * the design's `children`" — see `printer-card.js`). Clicking a row in that list activates a
 * different open project for the same printer (`CMD_SET_ACTIVE_PROJECT`, see `#onProjectSelect`)
 * and restores whichever of Prepare/Preview that project was last showing (`#viewByProject`, a
 * session-scoped map — only *which* project is active survives a restart, not the per-project tab).
 *
 * "Add model" is live: enabled with a saved active project, it asks `<add-model-modal>` for a
 * source — "From library" navigates to Library mode (`navigate` event, whose detail dialog has the
 * matching "Add to project"), "From file" pops a native chooser and adds the file to the project
 * (`CMD_ADD_PROJECT_MODEL_FROM_FILE`), then offers to import it into a writable library too. The
 * "Slice" is live too: `CMD_SLICE_PROJECT` runs the whole pipeline on a project while
 * `<slice-progress-modal>` shows that project's pushed progress (the `slices` map; Cancel →
 * `CMD_CANCEL_SLICE`). Projects slice independently: the modal is scoped to the *active* project
 * and sits over this mode's content area only (Prepare or Preview, never Monitor), not the
 * printers panel, so printers and projects can be switched meanwhile — switching away removes it
 * and the project's row in the printers panel shows its progress; switching back shows it again.
 * A project that is slicing refuses edits, so Prepare and Preview are disabled for it. A
 * successful (or already-up-to-date) slice closes the modal and, if that project is still the
 * active one, switches to the Preview tab; a failure is kept per project and shown in the modal
 * whenever that project is active. Preview's "Send to <printer>" is live too (`print-job.js#sendBlockedReason` says when
 * it can't be; the card shows the transfer and then the print as a bar) and, while Monitor shows a
 * printing or paused printer, the strip is Pause/Resume and Cancel print. Prepare's Arrange is
 * live (`CMD_ARRANGE_PROJECT`; the host packs the models per the Settings > Print and Prepare > Arrange
 * preferences and the new placements arrive by push). Preview's Export G-code is live too
 * (`CMD_EXPORT_GCODE`: a native save dialog, then the cached slice written byte for byte;
 * `print-job.js#exportBlockedReason` says when it can't be, and the Project menu item follows the
 * same rule). The info bar likewise omits the design's per-view metrics (model count/size,
 * layer count/weight) — nothing in `AppState` carries them, and fabricating them would be a lie on
 * screen. It names the active project (each row's own `active` flag — see `ProjectJson`), or `—`
 * when the printer has none active.
 *
 * With an active printer but no open projects, Prepare shows its "no projects" overlay; its
 * create/open buttons fire the same `project-source-chosen` event as `<add-project-modal>`, so
 * `#onProjectSourceChosen` serves both.
 *
 * `printers`/`activePrinterId`/`projects` are read from the shared `AppStateController` (Rule
 * B-6), not fetched — hydrated once via `CMD_GET_APP_STATE` at handshake (see `app-root.js`) and
 * kept current by Java's `PUSH_STATE_UPDATE` pushes, with no bridge call of this component's own
 * for reads. Writes (pairing a Root, adding/activating/ejecting a printer, closing a project) still
 * go straight to the bridge; their responses are authoritative for the Add Printer modal's own
 * immediate state, and the push that follows keeps everything else (the printers panel included)
 * in sync.
 *
 * `activePrinterId` may genuinely be `null` — no card carries `active`, no `<project-list>`
 * renders, and Monitor can't be open (see `#renderSidebar`/`render`'s own null-checks) — Java never
 * silently re-points the selection at "the first printer" (see `PrinterPanelCoordinator`'s own
 * Javadoc), so this is a real, reachable state, not just a startup transient.
 */
class WorkspaceMode extends LitElement {
  appState = new AppStateController(this);

  /** Each project's own last-shown tab (`'prepare'`|`'preview'`), by `ProjectSummary.path` —
   *  session-scoped only (see class Javadoc); a project not yet in this map defaults to Prepare. */
  #viewByProject = new Map();

  /** Per-printer main-area state ({ monitorOpen, view, monitorTab }), so switching printers restores
   *  the view that printer was last in rather than carrying over the previous printer's. Written when
   *  the active printer changes (`willUpdate`), not on every toggle.
   *  @type {Map<string, {monitorOpen: boolean, view: string, monitorTab?: string}>} */
  #viewByPrinter = new Map();

  /** The printer `_monitorOpen`/`_view`/`_monitorTab` currently describe; `null` before the first selection. */
  #shownPrinterId = null;

  static properties = {
    _collapsed: { state: true },
    _addPrinterOpen: { state: true },
    _addPrinterBusy: { state: true },
    _addPrinterError: { state: true },
    /** @type {import('../bridge/bridge-contract.js').PrintHeadSummary[]} the virtual-printer head dropdown's library */
    _printHeads: { state: true },
    _addProjectOpen: { state: true },
    _printerChoice: { state: true }, // CMD_OPEN_PROJECT's printerChoice while the user decides
    _addModelOpen: { state: true },
    /** @type {?{index: number, fileName: string, libraries: Array}} the "also add to a library?" prompt after a file import */
    _libraryPrompt: { state: true },
    _actionError: { state: true },
    _monitorOpen: { state: true },
    /** @type {'monitor'|'camera'} which Monitor tab is chosen; see `#monitorTab` for what is shown */
    _monitorTab: { state: true },
    _panelError: { state: true },
    _view: { state: true },
    _sliceFailures: { state: true },
    _slicesPending: { state: true },
    _slicesCancelling: { state: true },
    _printBusy: { state: true },
    _arrangeBusy: { state: true },
    _exportBusy: { state: true },
  };

  static styles = css`
    :host {
      flex: 1;
      display: grid;
      /* --workspace-sidebar-width is set from _collapsed in willUpdate() (Rule L-5's sanctioned
         custom-property exception — same pattern as app-root.js's --titlebar-height). */
      grid-template-columns: var(--workspace-sidebar-width, var(--w-sidebar-printers)) 1fr;
      overflow: hidden;
      min-height: 0;
    }

    .sidebar {
      border-right: var(--hairline) solid var(--border);
      background: var(--surface);
      display: flex;
      flex-direction: column;
      min-height: 0;
      overflow: hidden;
    }

    .sidebar-header {
      height: var(--h-tabs-bar);
      flex-shrink: 0;
      padding: 0 16px;
      display: flex;
      justify-content: space-between;
      align-items: center;
    }

    .sidebar-title {
      font-size: var(--fs-11);
      font-weight: var(--fw-semibold);
      text-transform: uppercase;
      letter-spacing: var(--ls-caps);
      color: var(--text-3);
      margin: 0;
    }

    .sidebar-scroll {
      flex: 1;
      min-height: 0;
      overflow-y: auto;
    }

    .empty-printers {
      padding: 12px 16px;
      font-size: var(--fs-12);
      color: var(--text-3);
    }

    .panel-error {
      padding: 8px 16px;
      font-size: var(--fs-12);
      color: var(--danger);
      background: var(--danger-bg);
    }

    .sidebar-footer {
      flex-shrink: 0;
      margin-top: auto;
      padding: 8px;
      border-top: var(--hairline) solid var(--border);
      display: flex;
      flex-direction: column;
      gap: 6px;
    }
    .sidebar-footer rbx-button {
      width: 100%;
      justify-content: center;
    }

    /* Collapsed rail */
    .rail {
      border-right: var(--hairline) solid var(--border);
      background: var(--surface);
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 4px;
      padding: 10px 0;
    }
    .rail-divider {
      width: 20px;
      height: 1px;
      background: var(--border);
      margin: 6px 0;
    }
    .rail-item {
      box-sizing: border-box;
      width: 30px;
      height: 30px;
      border-radius: var(--r-sm);
      border: none;
      cursor: pointer;
      display: grid;
      place-items: center;
      font-family: inherit;
      color: var(--text-3);
      background: transparent;
      position: relative;
    }
    .rail-item.active {
      color: var(--text);
      background: var(--surface-3);
    }
    .rail-item .dot {
      position: absolute;
      top: 3px;
      right: 3px;
    }
    .rail-footer {
      margin-top: auto;
      display: flex;
      flex-direction: column;
      gap: 4px;
    }

    .card-actions {
      display: flex;
      align-items: center;
      gap: 2px;
    }

    .main {
      display: grid;
      grid-template-rows: var(--h-tabs-bar) 1fr;
      overflow: hidden;
      min-width: 0;
    }

    .tabs-bar {
      display: flex;
      align-items: center;
      padding: 8px 16px;
      gap: 12px;
      background: var(--surface);
    }

    .info {
      font-size: var(--fs-12);
      color: var(--text-3);
      display: flex;
      align-items: center;
      gap: 8px;
      white-space: nowrap;
      min-width: 0;
      overflow: hidden;
      text-overflow: ellipsis;
    }
    .info strong {
      color: var(--text);
      font-weight: var(--fw-medium);
    }

    .spacer {
      flex: 1;
    }

    .actions {
      display: flex;
      gap: 4px;
      flex-shrink: 0;
    }

    .content {
      position: relative;
      overflow: hidden;
      min-height: 0;
    }

    .action-error {
      position: absolute;
      top: 0;
      left: 0;
      right: 0;
      z-index: 1;
      padding: 8px 16px;
      font-size: var(--fs-12);
      color: var(--danger);
      background: var(--danger-bg);
    }
  `;

  constructor() {
    super();
    this._collapsed = false;
    this._addPrinterOpen = false;
    this._addPrinterBusy = false;
    this._addPrinterError = '';
    this._printHeads = [];
    this._addProjectOpen = false;
    this._printerChoice = null;
    this._addModelOpen = false;
    this._libraryPrompt = null;
    this._actionError = '';
    this._monitorOpen = false;
    this._monitorTab = 'monitor';
    this._panelError = '';
    this._view = 'prepare';
    /** @type {Object<string, string>} failure message by project id, until its modal is closed */
    this._sliceFailures = {};
    /** @type {Set<string>} projects whose slice command is out but whose first `slices` push hasn't landed */
    this._slicesPending = new Set();
    /** @type {Set<string>} projects with a cancel requested that hasn't taken effect yet */
    this._slicesCancelling = new Set();
    /** @type {boolean} a send / pause / resume / cancel command is out (one at a time) */
    this._printBusy = false;
    this._arrangeBusy = false;
    this._exportBusy = false;
  }

  willUpdate(changed) {
    // Runs on every shared-state push too (activePrinterId arrives via Java), so this is the one
    // place that catches every way the active printer can change, UI click or not.
    const activeId = this.appState.state.activePrinterId ?? null;
    if (activeId !== this.#shownPrinterId) {
      if (this.#shownPrinterId !== null)
        this.#viewByPrinter.set(this.#shownPrinterId, {
          monitorOpen: this._monitorOpen, view: this._view, monitorTab: this._monitorTab,
        });
      const saved = activeId === null ? null : this.#viewByPrinter.get(activeId);
      this._monitorOpen = saved?.monitorOpen ?? false;
      this._view = saved?.view ?? 'prepare';
      this._monitorTab = saved?.monitorTab ?? 'monitor';
      this.#shownPrinterId = activeId;
    }
    // With no project open the Prepare/Preview tabs are disabled, so neither can be left showing
    // Preview (e.g. the last project was closed while on it).
    if (this.#noProjects()) this._view = 'prepare';
    if (changed.has('_collapsed')) {
      this.style.setProperty('--workspace-sidebar-width', this._collapsed ? '46px' : 'var(--w-sidebar-printers)');
    }
  }

  connectedCallback() {
    super.connectedCallback();
    if (this.hasUpdated) this.#registerCommands(); // re-attached without a render: register again
  }

  disconnectedCallback() {
    super.disconnectedCallback();
    // Withdraw only what this element registered.
    if (this.#commands && workspaceCommand('view.togglePrinters') === this.#commands['view.togglePrinters'])
      setWorkspaceCommands(null);
  }

  updated() {
    this.#registerCommands();
  }

  /** The commands this element last registered. */
  #commands = null;

  /** Offers the menus what this view can do right now, under the same gates as its own buttons. */
  #registerCommands() {
    const state = this.appState.state;
    const printer = (state.printers || []).find((p) => p.identity === state.activePrinterId) ?? null;
    const project = (state.projects || []).find((p) => p.active) ?? null;
    const slicing = !!state.slices?.[project?.id];
    const hasTabs = !this.#noProjects();
    // The Project menu works on what Prepare shows; Preview offers only Slice, and only when its
    // gcode is out of date or there is none yet.
    const monitorActive = this._monitorOpen && !!printer;
    const inPrepare = !monitorActive && this._view === 'prepare';
    const inPreview = !monitorActive && this._view === 'preview';
    const canAdd = inPrepare && project?.state === 'saved' && !slicing;
    const canSlice = (inPrepare || (inPreview && (state.sliceStatus?.stale ?? true)))
      && !this.#sliceBlockedReason(project) && !this._slicesPending.has(project?.id);
    const controls = printControls(printer);
    const canControl = (action) => controls?.action === action && !controls.actionDisabled && !this._printBusy;
    const command = (enabled, run) => ({ enabled: !!enabled, run });
    // Available in Prepare and Preview alike (not Monitor): it acts on the cached slice, not the view.
    const canExport = !monitorActive && !exportBlockedReason({
      project, sliceStatus: state.sliceStatus, slicing, exporting: this._exportBusy,
    });

    this.#commands = {
      'file.closeProject': command(project, () => this.#onProjectClose({ detail: { path: project.path } })),
      'view.prepare': command(hasTabs, () => this.#showView('prepare')),
      'view.preview': command(hasTabs, () => this.#showView('preview')),
      'view.monitor': command(printer, () => { this._monitorOpen = true; }),
      'view.togglePrinters': command(true, () => this.#toggleCollapsed()),
      'project.addFromFile': command(canAdd, () => this.#addModelFromFile()),
      'project.addFromLibrary': command(canAdd, () => this.#onModelSourceChosen({ detail: { mode: 'library' } })),
      'project.arrange': command(inPrepare && !this.#arrangeBlockedReason(project) && !this._arrangeBusy,
        () => this.#onArrangeClick()),
      'project.slice': command(canSlice, () => this.#onSliceClick(project)),
      'project.exportGcode': command(canExport, () => this.#onExportClick(project)),
      'printer.send': command(!sendBlockedReason({
        project,
        printer,
        sliceStatus: state.sliceStatus,
        printJob: this.#printJobOf(printer),
        sending: this._printBusy,
        slicing,
      }), () => this.#onSendClick(project)),
      'printer.pause': command(canControl('pause'),
        () => this.#runPrintCommand('pausePrint', () => bridge.pausePrint())),
      'printer.resume': command(canControl('resume'),
        () => this.#runPrintCommand('resumePrint', () => bridge.resumePrint())),
      'printer.cancel': command(controls && !controls.cancelDisabled && !this._printBusy,
        () => this.#runPrintCommand('cancelPrint', () => bridge.cancelPrint())),
    };
    setWorkspaceCommands(this.#commands);
  }

  /** Closes Monitor and shows Prepare or Preview, remembered against the active project. */
  #showView(view) {
    this._monitorOpen = false;
    this._view = view;
    const project = (this.appState.state.projects || []).find((p) => p.active);
    if (project) this.#viewByProject.set(project.path, view);
  }

  #toggleCollapsed() {
    this._collapsed = !this._collapsed;
  }

  /** Opens `<add-printer-modal>` and starts discovery — also called by `app-shell.js#addPrinter`. */
  async openAddPrinter() {
    this._addPrinterOpen = true;
    this._addPrinterError = '';
    // Best-effort: only the virtual sub-view's head dropdown needs it, and it stays empty (so
    // "Create" stays disabled) rather than blocking discovery if the read fails.
    bridge.getPrintHeads().then((heads) => { this._printHeads = heads; })
      .catch((err) => console.error('getPrintHeads failed:', err));
    try {
      await bridge.startPrinterDiscovery();
    } catch (err) {
      // In dev mode (Vite server, no live Java) there's nothing to start — let the modal render
      // its empty state rather than a hard error, matching the read-side dev-mode convention.
      if (window.location.hostname !== 'localhost') {
        console.error('startPrinterDiscovery failed:', err);
        this._addPrinterError = err.message;
      }
    }
  }

  #closeAddPrinter() {
    this._addPrinterOpen = false;
    bridge.stopPrinterDiscovery().catch((err) => {
      // Best-effort — the modal is already closed either way; nothing left to show an error in.
      console.error('stopPrinterDiscovery failed:', err);
    });
  }

  /** Runs one Add Printer modal action (pair/probe/add-network/add-virtual), tracking
   *  `_addPrinterBusy`/`_addPrinterError` — the four callers below were identical apart from
   *  which single `bridge.*` call they made. Deliberately separate from `_panelError`, which
   *  covers the sidebar's unrelated project/eject flows (those have their own cancelled-is-silent
   *  handling `#write`-style helpers elsewhere don't need). */
  async #addPrinterAction(fn) {
    this._addPrinterBusy = true;
    this._addPrinterError = '';
    try {
      await fn();
      return true;
    } catch (err) {
      console.error('add printer action failed:', err);
      this._addPrinterError = err.message;
      return false;
    } finally {
      this._addPrinterBusy = false;
    }
  }

  #onPairRoot(e) {
    const { serverAddress, pin } = e.detail;
    this.#addPrinterAction(() => bridge.pairRoot(serverAddress, pin));
  }

  #onProbeRoot(e) {
    const { address } = e.detail;
    this.#addPrinterAction(() => bridge.probeRoot(address));
  }

  #onAddNetworkPrinter(e) {
    const { printerId, serverAddress } = e.detail;
    this.#addPrinterAction(() => bridge.addNetworkPrinter(printerId, serverAddress));
  }

  async #onAddVirtualPrinter(e) {
    const { model, displayName, head } = e.detail;
    // The virtual sub-view has nothing left to do once the printer exists, so close the modal.
    if (await this.#addPrinterAction(() => bridge.addVirtualPrinter(model, displayName, head)))
      this.#closeAddPrinter();
  }

  /** Activates a card. The push that follows is what actually updates `active` everywhere — this
   *  call's own response is just confirmation (Rule B-6, same convention as every other printer
   *  write in this component). */
  #setActivePrinter(identity) {
    bridge.setActivePrinter(identity).catch((err) => {
      console.error('setActivePrinter failed:', err);
    });
  }

  /** The collapsed rail's per-printer status button. Selecting a *different* printer activates it
   *  and shows whichever view that printer was last in (`#viewByPrinter`). Clicking the
   *  already-active printer toggles between the status page and the active project
   *  (Prepare/Preview). */
  #onRailPrinterClick(identity) {
    if (identity !== this.appState.state.activePrinterId) {
      this.#setActivePrinter(identity);
      return;
    }
    this._monitorOpen = !this._monitorOpen;
  }

  /** Opens the Monitor idle status page for this card — activates the printer (same call
   *  `#setActivePrinter` makes) and switches the main area to `<monitor-idle-mode>`. Clicking it
   *  again for the printer that's already active and already showing Monitor toggles back to
   *  `_view` instead (Prepare or Preview) — matches `ui_kits/rbxslicer/App.jsx`'s own `openMonitor`.
   *  `e.stopPropagation()` keeps the click from also firing the card's own `card-click`, same
   *  convention as `#removePrinter`. */
  #openMonitor(identity, e) {
    e.stopPropagation();
    if (this._monitorOpen && identity === this.appState.state.activePrinterId) {
      this._monitorOpen = false;
      return;
    }
    // Switching printers: seed the target's saved view so `willUpdate` restores Monitor when the
    // activation push lands. Already-active printer: just open it.
    if (identity === this.appState.state.activePrinterId) this._monitorOpen = true;
    else
      this.#viewByPrinter.set(identity, {
        monitorOpen: true,
        view: this.#viewByPrinter.get(identity)?.view ?? 'prepare',
        monitorTab: this.#viewByPrinter.get(identity)?.monitorTab ?? 'monitor',
      });
    this.#setActivePrinter(identity);
  }

  /** Ejects a card. `e.stopPropagation()` keeps the click from also selecting the card it's
   *  removing. No confirm — non-destructive, same convention as `model-library-mode.js`'s
   *  `#ejectLibrary`. A rejection is surfaced in `_panelError` (cleared on the next successful
   *  eject) rather than only logged — silently doing nothing was indistinguishable from working. */
  #removePrinter(identity, e) {
    e.stopPropagation();
    this._panelError = '';
    bridge.removePrinter(identity).catch((err) => {
      console.error('removePrinter failed:', err);
      this._panelError = err.message;
    });
  }

  /** Closes a project on the active printer's list. No confirm — non-destructive, same convention
   *  as `#removePrinter`/`model-library-mode.js`'s `#ejectLibrary`. */
  #onProjectClose(e) {
    bridge.closeProject(e.detail.path).catch((err) => {
      console.error('closeProject failed:', err);
    });
  }

  /** Activates a different open project for the active printer. Fire-and-forget, same convention
   *  as `#setActivePrinter` — the push that follows is what actually moves the highlight. Also
   *  closes Monitor (a project selection is a Prepare/Preview concern) and restores whichever tab
   *  that project last showed (see `#viewByProject`). */
  #onProjectSelect(e) {
    const path = e.detail.path;
    this._monitorOpen = false;
    this._view = this.#viewByProject.get(path) ?? 'prepare';
    bridge.setActiveProject(path).catch((err) => {
      console.error('setActiveProject failed:', err);
    });
  }

  /** "Add project" click: opens `<add-project-modal>` to ask create-vs-open first, same pattern as
   *  `model-library-mode.js`'s `#onAddLibraryClick`. */
  #onAddProjectClick() {
    this._panelError = '';
    this._addProjectOpen = true;
  }

  #onAddProjectClose() {
    this._addProjectOpen = false;
  }

  #onProjectSourceChosen(e) {
    this._addProjectOpen = false;
    if (e.detail.mode === 'create') this.#createProject();
    else this.#openProject();
  }

  /** Pops a native SAVE-mode file chooser (`AppBridge#handleCreateProject`) and, on a typed name,
   *  creates a new project there against the active printer. A cancelled dialog rejects with
   *  message 'cancelled' — treated as a silent no-op, not an error, same convention as
   *  `model-library-mode.js`'s `#createLibrary`. The refreshed project list arrives via
   *  `PUSH_STATE_UPDATE` (Rule B-6), not this call's own response. */
  async #createProject() {
    this._panelError = '';
    try {
      await bridge.createProject();
    } catch (err) {
      if (err.message === 'cancelled') return;
      console.error('createProject failed:', err);
      this._panelError = err.message;
    }
  }

  /** Pops a native file chooser restricted to `.rbxproj` files (`AppBridge#handleOpenProject`)
   *  and, on a selection, registers it on the active printer's project list. Same
   *  cancelled-is-silent-no-op convention as `#createProject`. */
  async #openProject(path, target) {
    this._panelError = '';
    try {
      const response = await bridge.openProject(path, target);
      if (response?.printerChoice) this.showPrinterChoice(response.printerChoice);
    } catch (err) {
      if (err.message === 'cancelled') return;
      console.error('openProject failed:', err);
      this._panelError = err.message;
    }
  }

  /** Asks which printer to open a project on. Also called by `app-shell.js#openProject`. */
  showPrinterChoice(choice) {
    this._printerChoice = choice;
  }

  #onPrinterChoiceClose() {
    this._printerChoice = null;
  }

  #onPrinterChoiceChosen(e) {
    this._printerChoice = null;
    this.#openProject(e.detail.path, e.detail.target);
  }

  /** "Slice" click on `project`: its progress modal opens (from the pushed `slices` entry) and we
   *  wait for the slice to end. The modal goes by itself on success/up-to-date (switching to
   *  Preview if `project` is still the active one) or on cancel; a failure — a reported `FAILED`
   *  or a rejected command — is kept against the project and shown until the user closes it. */
  async #onSliceClick(project) {
    if (!project || this.appState.state.slices?.[project.id]) return;
    const id = project.id;
    this._sliceFailures = this.#without(this._sliceFailures, id);
    this._slicesCancelling = this.#withoutMember(this._slicesCancelling, id);
    this._slicesPending = new Set(this._slicesPending).add(id);
    try {
      const { status, message } = await bridge.sliceProject(id);
      if (status === 'FAILED') {
        this._sliceFailures = { ...this._sliceFailures, [id]: message };
        return;
      }
      if (status === 'SUCCEEDED' || status === 'NOT_STALE') {
        if (project.path) this.#viewByProject.set(project.path, 'preview');
        const active = (this.appState.state.projects || []).find((p) => p.active);
        if (active?.id === id) this._view = 'preview';
      }
    } catch (err) {
      console.error('sliceProject failed:', err);
      this._sliceFailures = { ...this._sliceFailures, [id]: err.message };
    } finally {
      this._slicesPending = this.#withoutMember(this._slicesPending, id);
      this._slicesCancelling = this.#withoutMember(this._slicesCancelling, id);
    }
  }

  /** `printer`'s card progress (percentage + text), or `null` — see `print-job.js#jobProgress`. */
  #progressOf(printer) {
    return jobProgress(printer, this.#printJobOf(printer));
  }

  /** `printer`'s entry in the push's `printJobs` — a job this app started on it — or `null`. */
  #printJobOf(printer) {
    return printer ? this.appState.state.printJobs?.[printer.identity] ?? null : null;
  }

  /** "Send to <printer>" click on `project`: the bridge resolves once the printer has been told to
   *  start; until then the card shows the transfer's progress (the pushed `printJobs` entry). A
   *  refusal — an out-of-date slice, an open door, a Root that can't be reached — shows in the same
   *  error slot as the other actions. Once the print is under way the main area moves to Monitor,
   *  which follows it (`App.jsx`'s Send → Monitor); `_view` is left alone so the Monitor action
   *  toggles back to Preview. */
  async #onSendClick(project) {
    if (!project) return;
    if (await this.#runPrintCommand('sendToPrinter', () => bridge.sendToPrinter(project.id))) this._monitorOpen = true;
  }

  /** Runs one print command (send, pause, resume, cancel) under the in-flight lock.
   *  @returns {Promise<boolean>} whether the command ran and succeeded (not refused, not already busy) */
  async #runPrintCommand(label, command) {
    if (this._printBusy) return false;
    this._actionError = '';
    this._printBusy = true;
    try {
      await command();
      return true;
    } catch (err) {
      console.error(`${label} failed:`, err);
      this._actionError = err.message;
      return false;
    } finally {
      this._printBusy = false;
    }
  }

  /** "Export G-code" click on `project`: the host asks where to save the cached slice and writes it.
   *  A dismissed dialog rejects with `cancelled` — a silent no-op, as with `#createProject`. One
   *  export at a time; a refusal (a slice that went stale while the dialog was open, a write
   *  failure) shows in the action-error slot. */
  async #onExportClick(project) {
    if (!project || this._exportBusy) return;
    this._actionError = '';
    this._exportBusy = true;
    try {
      await bridge.exportGcode(project.id);
    } catch (err) {
      if (err.message === 'cancelled') return;
      console.error('exportGcode failed:', err);
      this._actionError = err.message;
    } finally {
      this._exportBusy = false;
    }
  }

  async #onSliceCancel(id) {
    this._slicesCancelling = new Set(this._slicesCancelling).add(id);
    try {
      await bridge.cancelSlice(id);
    } catch (err) {
      console.error('cancelSlice failed:', err);
    }
  }

  /** `obj` without `key`, as a new object (Lit only re-renders on a new reference). */
  #without(obj, key) {
    const { [key]: _removed, ...rest } = obj;
    return rest;
  }

  #withoutMember(set, member) {
    const next = new Set(set);
    next.delete(member);
    return next;
  }

  /** Why the active project can't be arranged right now, or `''` when it can — Arrange's disabled title. */
  #arrangeBlockedReason(activeProject) {
    const state = this.appState.state;
    if (activeProject?.state !== 'saved') return 'Select or create a saved project first';
    if (state.slices?.[activeProject.id]) return 'This project is being sliced';
    if (!(state.projectModels?.length > 0)) return 'Add a model first';
    return '';
  }

  /** "Arrange" click: the host packs the active project's models onto the build volume. Nothing moves
   *  locally — the new placements arrive by the `projectModels` push (indices don't change, so the
   *  selection survives). Anything too big to fit is left where it was and named in the error slot,
   *  as is a refusal. One call at a time. */
  async #onArrangeClick() {
    if (this._arrangeBusy) return;
    this._actionError = '';
    this._arrangeBusy = true;
    try {
      const { unplaced } = await bridge.arrangeProject();
      if (unplaced?.length)
        this._actionError = `${unplaced.length === 1 ? '1 model' : `${unplaced.length} models`} didn't fit on the build plate: ${unplaced.join(', ')}`;
    } catch (err) {
      console.error('arrangeProject failed:', err);
      this._actionError = err.message;
    } finally {
      this._arrangeBusy = false;
    }
  }

  /** "Add model" click: asks library-vs-file first (`<add-model-modal>`). */
  #onAddModelClick() {
    this._actionError = '';
    this._addModelOpen = true;
  }

  #onModelSourceChosen(e) {
    this._addModelOpen = false;
    if (e.detail.mode === 'library') {
      // The library detail dialog's "Add to project" is the other half of this flow.
      this.dispatchEvent(new CustomEvent('navigate', { detail: { mode: 'library' }, bubbles: true, composed: true }));
    } else {
      this.#addModelFromFile();
    }
  }

  /** Pops a native `.stl`/`.obj`/`.step`/`.stp` chooser and adds the selection to the active project
   *  (`AppBridge#handleAddProjectModelFromFile`); the model itself arrives via the `projectModels`
   *  push. Cancelled is a silent no-op. Afterwards, if any open library is writable, asks whether
   *  to import the file there too (`<add-model-library-modal>`, reused with its own copy). */
  async #addModelFromFile() {
    this._actionError = '';
    let added;
    try {
      added = await bridge.addProjectModelFromFile();
    } catch (err) {
      if (err.message === 'cancelled') return;
      console.error('addProjectModelFromFile failed:', err);
      this._actionError = err.message;
      return;
    }
    // No index: the user moved to another project while the file was being read.
    if (added.index === undefined) return;
    try {
      const state = await bridge.getModelLibraries();
      const libraries = (state.libraries ?? []).filter((l) => l.writable);
      if (libraries.length) this._libraryPrompt = { index: added.index, fileName: added.fileName, libraries };
    } catch (err) {
      console.error('getModelLibraries failed:', err); // the model is in the project either way
    }
  }

  async #onPromptLibraryChosen(e) {
    const prompt = this._libraryPrompt;
    this._libraryPrompt = null;
    if (!prompt) return;
    try {
      await bridge.addProjectModelToLibrary(prompt.index, e.detail.libraryId);
    } catch (err) {
      console.error('addProjectModelToLibrary failed:', err);
      this._actionError = err.message;
    }
  }

  /** Surfaces an error from the File menu's create/open flow (`app-shell.js#openProject` pops the
   *  dialog before navigating here) in the same panel-error slot the in-mode "Add project" flow
   *  uses — mirrors `model-library-mode.js`'s `showAddLibraryError`. */
  showAddProjectError(message) {
    this._panelError = message;
  }

  render() {
    /** @type {PrinterSummary[]} */
    const printers = this.appState.state.printers || [];
    const activePrinterId = this.appState.state.activePrinterId;
    /** @type {ProjectSummary[]} */
    const projects = this.appState.state.projects || [];
    const discovery = this.appState.state.discovery || { scanning: false, roots: [], discoveredPrinters: [] };
    const activePrinter = printers.find((p) => p.identity === activePrinterId) || null;
    const activeProject = projects.find((p) => p.active) ?? null;
    const monitorActive = this._monitorOpen && !!activePrinter;
    const slices = this.appState.state.slices || {};
    const sliceProgress = activeProject ? slices[activeProject.id] ?? null : null;
    const sliceError = activeProject ? this._sliceFailures[activeProject.id] ?? '' : '';

    return html`
      ${this._collapsed
        ? this.#renderRail(printers, activePrinterId)
        : this.#renderSidebar(printers, activePrinterId, projects)}
      <div class="main">
        ${this.#renderTabsBar(monitorActive, activePrinter, projects)}
        <div class="content">
          ${this._actionError ? html`<div class="action-error">${this._actionError}</div>` : ''}
          ${monitorActive
            ? html`<monitor-idle-mode .printer=${activePrinter}
                .printJob=${this.#printJobOf(activePrinter)}
                .tab=${this.#monitorTab(activePrinter)}></monitor-idle-mode>`
            : this._view === 'prepare'
              ? html`<prepare-view .printer=${activePrinter}
                .printProfiles=${this.appState.state.printProfiles}
                .printSettingSpecs=${this.appState.state.printSettingSpecs}
                .models=${this.appState.state.projectModels}
                .projectKey=${activeProject?.id}
                .projectUndo=${this.appState.state.projectUndo}
                ?noProjects=${this.#noProjects()}
                ?slicing=${!!sliceProgress}
                @project-source-chosen=${this.#onProjectSourceChosen}></prepare-view>`
              : html`<preview-view .printer=${activePrinter}
                .sliceStatus=${this.appState.state.sliceStatus}
                .sliceBlockedReason=${this.#sliceBlockedReason(activeProject)}
                ?slicing=${!!sliceProgress}
                @slice-request=${() => this.#onSliceClick(activeProject)}></preview-view>`}
          ${monitorActive ? '' : html`
            <slice-progress-modal
              ?open=${!!sliceError || !!sliceProgress || this._slicesPending.has(activeProject?.id)}
              .progress=${sliceProgress}
              .error=${sliceError}
              ?cancelling=${this._slicesCancelling.has(activeProject?.id)}
              @cancel=${() => this.#onSliceCancel(activeProject.id)}
              @close=${() => { this._sliceFailures = this.#without(this._sliceFailures, activeProject.id); }}
            ></slice-progress-modal>`}
        </div>
      </div>

      <add-printer-modal
        ?open=${this._addPrinterOpen}
        .roots=${discovery.roots}
        .discoveredPrinters=${discovery.discoveredPrinters}
        .printerModels=${this.appState.state.printerModels || []}
        .printHeads=${this._printHeads}
        ?scanning=${discovery.scanning}
        ?busy=${this._addPrinterBusy}
        .errorMessage=${this._addPrinterError}
        @close=${this.#closeAddPrinter}
        @pair-root=${this.#onPairRoot}
        @probe-root=${this.#onProbeRoot}
        @add-network-printer=${this.#onAddNetworkPrinter}
        @add-virtual-printer=${this.#onAddVirtualPrinter}
      ></add-printer-modal>

      <add-project-modal
        ?open=${this._addProjectOpen}
        @close=${this.#onAddProjectClose}
        @project-source-chosen=${this.#onProjectSourceChosen}
      ></add-project-modal>

      <printer-choice-modal
        .choice=${this._printerChoice}
        @close=${this.#onPrinterChoiceClose}
        @printer-choice-chosen=${this.#onPrinterChoiceChosen}
      ></printer-choice-modal>

      <add-model-modal
        ?open=${this._addModelOpen}
        @close=${() => { this._addModelOpen = false; }}
        @model-source-chosen=${this.#onModelSourceChosen}
      ></add-model-modal>

      <add-model-library-modal
        ?open=${!!this._libraryPrompt}
        .libraries=${this._libraryPrompt?.libraries ?? []}
        heading=${this._libraryPrompt ? `Also add ${this._libraryPrompt.fileName} to a library?` : ''}
        message="It's already in your project. Adding it to a library lets you reuse it in other projects."
        confirmLabel="Add to library"
        cancelLabel="Not now"
        @close=${() => { this._libraryPrompt = null; }}
        @library-chosen=${this.#onPromptLibraryChosen}
      ></add-model-library-modal>
    `;
  }

  /** True for an active printer that has no open project — the state the Prepare/Preview tabs are
   *  disabled in and `prepare-view`'s `noProjects` overlay is shown for. */
  #noProjects() {
    const state = this.appState.state;
    const hasPrinter = (state.printers || []).some((p) => p.identity === state.activePrinterId);
    return hasPrinter && !(state.projects?.length > 0);
  }

  /** The Monitor tab actually shown for `printer`: the chosen one, except that Camera is only
   *  available while the printer has a camera — a camera that goes away (its Root disconnected)
   *  drops back to Status without touching the choice, so it returns with the camera. */
  #monitorTab(printer) {
    return printer?.hasCamera && this._monitorTab === 'camera' ? 'camera' : 'monitor';
  }

  /** The main area's tab bar: Prepare/Preview while Monitor is closed; while it's open, Status —
   *  "G-code" while it follows a print this app started — plus Camera when the printer's Root has
   *  one (`App.jsx`'s monitor tabs; hidden without a camera, as the design does with `p.camera`).
   *  A Monitor tab change is recorded in `_monitorTab`, never `_view`, which is Prepare/Preview's
   *  (`rbx-tabs`'s own `#select` already no-ops when clicking the already-active tab, so no extra
   *  guard is needed here); an info bar naming the
   *  current printer (Monitor), the print and when it started (Monitor, following a print) or the
   *  project (Prepare/Preview); and the view's action strip. A tab change is recorded
   *  into `#viewByProject` for the active project, if any, so `#onProjectSelect` can restore it. */
  #renderTabsBar(monitorActive, activePrinter, projects) {
    const printJob = monitorActive ? this.#printJobOf(activePrinter) : null;
    const following = isLivePrint(printJob);
    const noProjects = this.#noProjects();
    const items = monitorActive
      ? [
        { id: 'monitor', label: following ? 'G-code' : 'Status' },
        ...(activePrinter.hasCamera ? [{ id: 'camera', label: 'Camera' }] : []),
      ]
      : [
        { id: 'prepare', label: 'Prepare', disabled: noProjects },
        { id: 'preview', label: 'Preview', disabled: noProjects },
      ];
    const value = monitorActive ? this.#monitorTab(activePrinter) : this._view;
    const activeProject = projects.find((p) => p.active) ?? null;

    return html`
      <div class="tabs-bar">
        <rbx-tabs .items=${items} value=${value}
          @tab-change=${(e) => {
            if (monitorActive) {
              this._monitorTab = e.detail.id;
              return;
            }
            this._view = e.detail.id;
            if (activeProject) this.#viewByProject.set(activeProject.path, e.detail.id);
          }}></rbx-tabs>
        <div class="info">
          ${following
            ? html`<strong>${printJob.projectName}</strong><span>·</span>
                <span>${formatStarted(printJob.startedAt, Date.now())}</span>`
            : monitorActive
              ? html`<strong>${activePrinter.name}</strong><span>·</span>
                  <span>${STATUS_LABEL[activePrinter.status] || activePrinter.status}</span>`
              : html`<strong>${activeProject?.projectName ?? '—'}</strong>`}
        </div>
        <div class="spacer"></div>
        <div class="actions">${this.#renderActions(monitorActive, activePrinter, activeProject)}</div>
      </div>
    `;
  }

  /** Why the active project can't be sliced right now, or `''` when it can — the Slice buttons'
   *  (Prepare's action strip, Preview's empty card and stale banner) disabled title. */
  #sliceBlockedReason(activeProject) {
    const state = this.appState.state;
    if (activeProject?.state !== 'saved') return 'Select or create a saved project first';
    if (state.slices?.[activeProject.id]) return 'This project is already being sliced';
    if (!(state.projectModels?.length > 0)) return 'Add a model first';
    if (state.printProfiles?.unavailable) return 'Fit a print head and choose a print profile first';
    const printer = state.printers?.find((p) => p.identity === state.activePrinterId);
    if (!printer?.reels?.some((r) => r.present)) return 'Load a material on the printer first';
    return '';
  }

  /** The tab bar's per-view action strip. Add model and Slice are live (see the class Javadoc), as
   *  is Preview's "Send to <printer>" (`print-job.js#sendBlockedReason` says when it can't be) and
   *  Prepare's Arrange (`#arrangeBlockedReason`), and Export G-code (`exportBlockedReason`, which
   *  puts the reason in the disabled button's `title` — Rule L-9's "never hide an unavailable
   *  action"). While
   *  Monitor shows a printer that is printing or paused, the strip is Pause/Resume and Cancel print
   *  (`App.jsx`'s `actions.monitor`); `App.jsx` renders no actions on the Monitor idle branch, so
   *  neither does this. */
  #renderActions(monitorActive, activePrinter, activeProject) {
    if (monitorActive) return this.#renderPrintControls(activePrinter);
    if (this._view === 'prepare') {
      const canAdd = activeProject?.state === 'saved' && !this.appState.state.slices?.[activeProject.id];
      const sliceBlocked = this.#sliceBlockedReason(activeProject);
      const arrangeBlocked = this.#arrangeBlockedReason(activeProject);
      return html`
        <rbx-button variant="toolbar" ?disabled=${!canAdd}
          title=${canAdd ? 'Add a model to this project'
            : activeProject?.state === 'saved' ? 'This project is being sliced' : 'Select or create a saved project first'}
          @click=${this.#onAddModelClick}>
          <rbx-icon name="plus" size="12"></rbx-icon> Add model
        </rbx-button>
        <rbx-button variant="toolbar" ?disabled=${!!arrangeBlocked || this._arrangeBusy}
          title=${arrangeBlocked || 'Pack the models onto the build plate'}
          @click=${this.#onArrangeClick}>
          <rbx-icon name="arrange" size="12"></rbx-icon> Arrange
        </rbx-button>
        <rbx-button variant="primary" ?disabled=${!!sliceBlocked} title=${sliceBlocked || 'Slice this project'}
          @click=${() => this.#onSliceClick(activeProject)}>
          <rbx-icon name="play" size="11"></rbx-icon> Slice
        </rbx-button>
      `;
    }
    const state = this.appState.state;
    const sendBlocked = sendBlockedReason({
      project: activeProject,
      printer: activePrinter,
      sliceStatus: state.sliceStatus,
      printJob: this.#printJobOf(activePrinter),
      sending: this._printBusy,
      slicing: !!state.slices?.[activeProject?.id],
    });
    const exportBlocked = exportBlockedReason({
      project: activeProject,
      sliceStatus: state.sliceStatus,
      slicing: !!state.slices?.[activeProject?.id],
      exporting: this._exportBusy,
    });
    return html`
      <rbx-button variant="outlined" ?disabled=${!!exportBlocked}
        title=${exportBlocked || 'Save the sliced G-code to a file'}
        @click=${() => this.#onExportClick(activeProject)}>
        Export G-code
      </rbx-button>
      <rbx-button variant="info" ?disabled=${!!sendBlocked}
        title=${sendBlocked || `Send the sliced project to ${activePrinter.name} and start printing`}
        @click=${() => this.#onSendClick(activeProject)}>
        <rbx-icon name="download" size="12"></rbx-icon> Send to ${activePrinter?.name ?? 'printer'}
      </rbx-button>
    `;
  }

  /** Monitor's Pause/Resume and Cancel print, shown only while `printer` is printing or paused. */
  #renderPrintControls(printer) {
    const controls = printControls(printer);
    if (!controls) return '';
    const pausing = controls.action === 'pause';
    return html`
      <rbx-button variant="outlined" ?disabled=${this._printBusy || controls.actionDisabled}
        @click=${() => this.#runPrintCommand(pausing ? 'pausePrint' : 'resumePrint',
          () => (pausing ? bridge.pausePrint() : bridge.resumePrint()))}>
        <rbx-icon name=${pausing ? 'pause' : 'play'} size="11"></rbx-icon> ${pausing ? 'Pause' : 'Resume'}
      </rbx-button>
      <rbx-button variant="danger" ?disabled=${this._printBusy || controls.cancelDisabled}
        title=${controls.cancelDisabled ? 'Pause the print before cancelling it' : ''}
        @click=${() => this.#runPrintCommand('cancelPrint', () => bridge.cancelPrint())}>
        <rbx-icon name="stop" size="11"></rbx-icon> Cancel print
      </rbx-button>
    `;
  }

  #renderSidebar(printers, activePrinterId, projects) {
    return html`
      <div class="sidebar">
        <div class="sidebar-header">
          <h3 class="sidebar-title">Printers</h3>
          <icon-button variant="sidebar" icon="chevronLeft" label="Collapse printers panel"
            @click=${this.#toggleCollapsed}></icon-button>
        </div>
        ${this._panelError ? html`<div class="panel-error">${this._panelError}</div>` : ''}
        <div class="sidebar-scroll">
          ${printers.length === 0
            ? html`<div class="empty-printers">No printers yet.</div>`
            : repeat(printers, (p) => p.identity, (p) => html`
              <printer-card
                .name=${p.name}
                .model=${p.model}
                .status=${p.status}
                .detailToken=${p.detailToken}
                .jobLine=${p.jobLine}
                .progress=${this.#progressOf(p)?.percent ?? null}
                .progressText=${this.#progressOf(p)?.text ?? ''}
                .meta=${p.meta}
                .colourHex=${p.colourHex}
                .connection=${p.connection}
                .link=${p.connectionType === 'NETWORK' ? 'network' : 'direct'}
                ?active=${p.identity === activePrinterId}
                @card-click=${() => this.#setActivePrinter(p.identity)}
              >
                <div slot="header-action" class="card-actions">
                  <icon-button variant="sidebar" icon="activity"
                    label=${p.connectionType === 'VIRTUAL'
                      ? `${p.name} is virtual — nothing to monitor`
                      : p.status === 'offline'
                      ? `${p.name} is offline`
                      : p.identity === activePrinterId && this._monitorOpen
                        ? 'Back to project prep'
                        : `Monitor ${p.name}`}
                    ?disabled=${p.status === 'offline' || p.connectionType === 'VIRTUAL'}
                    ?active=${p.identity === activePrinterId && this._monitorOpen}
                    tone=${p.status === 'printing' || (p.identity === activePrinterId && this._monitorOpen) ? 'info' : ''}
                    @click=${(e) => this.#openMonitor(p.identity, e)}></icon-button>
                  <icon-button variant="sidebar" icon="eject"
                    label=${p.status === 'printing'
                      ? `${p.name} is printing`
                      : p.removable ? `Remove ${p.name}` : `Unplug ${p.name} to remove it`}
                    ?disabled=${!p.removable || p.status === 'printing'}
                    @click=${(e) => this.#removePrinter(p.identity, e)}></icon-button>
                </div>
                ${p.identity === activePrinterId
                  ? html`<project-list .projects=${projects}
                      .slices=${this.appState.state.slices || {}}
                      .activeId=${projects.find((proj) => proj.active)?.path ?? null}
                      @project-select=${this.#onProjectSelect}
                      @project-close=${this.#onProjectClose}></project-list>`
                  : ''}
              </printer-card>
            `)}
        </div>
        <div class="sidebar-footer">
          <rbx-button variant="outlined" ?disabled=${!activePrinterId}
            title=${activePrinterId ? '' : 'Select a printer first — projects belong to a printer'}
            @click=${this.#onAddProjectClick}>
            <rbx-icon name="folder" size="12"></rbx-icon> Add project
          </rbx-button>
          <rbx-button variant="outlined" @click=${this.openAddPrinter}>
            <rbx-icon name="printer" size="12"></rbx-icon> Add printer
          </rbx-button>
        </div>
      </div>
    `;
  }

  #renderRail(printers, activePrinterId) {
    return html`
      <div class="rail">
        <icon-button variant="sidebar" icon="chevronRight" label="Show printers"
          @click=${this.#toggleCollapsed}></icon-button>
        <div class="rail-divider"></div>
        ${repeat(printers, (p) => p.identity, (p) => html`
          <button type="button" class=${classMap({ 'rail-item': true, active: p.identity === activePrinterId })}
            title=${`${p.name} · ${STATUS_LABEL[p.status] || p.status}`}
            aria-label=${`${p.name} · ${STATUS_LABEL[p.status] || p.status}`}
            @click=${() => this.#onRailPrinterClick(p.identity)}>
            <rbx-icon name="printer" size="14"
              style=${styleMap({ color: cssColour(p.colourHex, null) })}></rbx-icon>
            <span class="dot"><status-dot .status=${p.status} size="4"></status-dot></span>
          </button>
        `)}
        <div class="rail-footer">
          <icon-button variant="sidebar" icon="folder"
            label=${activePrinterId ? 'Add project' : 'Select a printer first — projects belong to a printer'}
            ?disabled=${!activePrinterId}
            @click=${this.#onAddProjectClick}></icon-button>
          <icon-button variant="sidebar" icon="printer" label="Add printer" @click=${this.openAddPrinter}></icon-button>
        </div>
      </div>
    `;
  }
}

customElements.define('workspace-mode', WorkspaceMode);
