import { LitElement, html, css } from 'lit';
import { BRIDGE_VERSION } from '../bridge/bridge-contract.js';
import { bridge } from '../bridge/java-bridge.js';
import { AppStateController } from '../state/app-state.js';
import { installEditMenuSync, isEditableFocus } from '../state/edit-focus.js';
import { undoTarget } from '../state/project-undo.js';
import { workspaceCommand, WORKSPACE_COMMAND_IDS } from '../state/workspace-commands.js';
import { installBrowserDefaultsGuard } from '../state/browser-defaults-guard.js';
import './window-chrome.js';
import { isEnabled } from '../state/menu-availability.js';
import { matchAccelerator, shouldHandle } from '../state/accelerators.js';
import './app-shell.js';
import './material-notice-dialog.js';
import './file-notice-dialog.js';
import { applyTheme, watchChromeColour } from '../state/theme.js';
import { isNativeDialogOpen, nativeDialogDismissed, onNativeDialogChange } from '../state/native-dialog.js';

/**
 * Root application component.
 *
 * Responsibilities:
 * - Run the bridge handshake on connect (Rule B-7)
 * - Expose window.__appBridge so Java can push updates (Rule B-6 / Rule M-1)
 * - Hold the AppStateController so child components can share state (Rule L-6)
 * - Render the top-level shell layout
 *
 * Rules honoured:
 * - L-1: Shadow DOM on by default (no createRenderRoot override)
 * - L-2: appState in static properties so Java can set it directly
 * - L-5: no direct DOM manipulation — all updates via reactive properties
 * - L-7: child-to-parent via composed CustomEvents (not implemented yet but pattern established)
 */
/**
 * File types rbxslicer associates (so the OS shows its icon and offers it in "Open with") but has
 * no import path for yet, by extension — what the notice calls them. Keep in step with
 * rbxslicer/src/build/java/BuildPackage.java's FILE_TYPES.
 */
const UNSUPPORTED_FILE_KINDS = {
  rbxmaterial: 'material',
  rbxprinthead: 'print head definition',
  rbxprintprofile: 'print profile',
  rbxprinter: 'printer definition',
};

class AppRoot extends LitElement {
  static properties = {
    /** External app state; settable by Java (Rule L-2). */
    appState: { type: Object },

    /** @private internal loading/error state (Rule L-3) */
    _bridgeStatus: { state: true },

    /** @private reel-material notices awaiting acknowledgement; the head one is on screen. */
    _materialNotices: { state: true },

    /** @private notices for files the OS asked us to open but we can't; the head one is on screen. */
    _fileNotices: { state: true },

    /** @private 'mac' | 'windows' | 'linux', from the handshake response — only macOS has the page
     *  under the title bar; elsewhere the shell draws the strip and its menus (Rule J-10). */
    _platform: { state: true },
  };

  static styles = css`
    :host {
      display: flex;
      flex-direction: column;
      height: 100vh;
      overflow: hidden;
      background: var(--bg);
      color: var(--text);
      font-family: var(--font-body);
      /* A desktop app, not a web page: drag, double-click and shift-click must not highlight UI
         text. Inherited through every shadow root; text fields stay selectable. Opt content the
         user may want to copy back in with user-select: text. */
      -webkit-user-select: none;
      user-select: none;
      cursor: default;
      /* Overridden per-instance from Java's title bar metrics (see _applyTitleBar) —
         these defaults apply in dev mode, where there is no live Java to ask. */
      --titlebar-height: 0px;
      --titlebar-inset-left: 0px;
      --titlebar-inset-right: 0px;
    }

    /*
     * Full-bleed custom title bar strip (Rule J-1 / MainWindow.java's CustomTitleBar).
     * window-chrome spans the whole strip, so its background reaches under the traffic lights, and
     * pads itself by their insets. Hidden entirely when Java reports the system title bar is in use
     * (--titlebar-height: 0px, off JBR).
     */
    .titlebar {
      flex: 0 0 var(--titlebar-height);
      height: var(--titlebar-height);
      display: flex;
      align-items: center;
      -webkit-user-select: none;
      user-select: none;
    }

    /* Over everything while a native file dialog is open, in the same tokens as every modal's scrim,
       so the app stays greyed from the in-app chooser until the OS dialog is dismissed. */
    .native-dialog-scrim {
      position: fixed;
      inset: 0;
      background: var(--scrim);
      backdrop-filter: var(--scrim-blur);
      z-index: 1000;
    }

    .fatal-error {
      display: flex;
      flex-direction: column;
      align-items: center;
      justify-content: center;
      height: 100%;
      gap: 12px;
      color: var(--danger-text);
      -webkit-user-select: text;
      user-select: text;
      cursor: auto;
    }

    .fatal-error h2 {
      margin: 0;
      font-size: 18px;
      font-weight: var(--fw-medium);
    }

    .fatal-error p {
      margin: 0;
      color: var(--text-3);
      font-size: 13px;
    }

  `;

  constructor() {
    super();
    this.appState = {};
    this._bridgeStatus = 'connecting'; // 'connecting' | 'ok' | 'error'
    this._platform = null; // set from the handshake response; null renders no menu bar (Rule M-1)
    /** @private keyboard accelerators from the handshake (empty on macOS — its menu bar owns them) */
    this._accelerators = [];
    this._appState = new AppStateController(this);
    this._errorMessage = '';
    this._materialNotices = [];
    this._fileNotices = [];
    /** @private absolute paths the OS asked us to open, not yet handled (see _drainOpenFiles) */
    this._openQueue = [];
    this._draining = false;
  }

  connectedCallback() {
    super.connectedCallback();

    installBrowserDefaultsGuard();
    window.addEventListener('keydown', this._onAcceleratorKeyDown, true);

    // Expose the stable receiver for Java → JS pushes (Rule B-6 / Rule M-1)
    window.__appBridge = {
      onStateUpdate: (state) => {
        this._appState.update(state);
        if (state.materialNotice) this._onMaterialNotice(state.materialNotice);
      },
      onMenuAction: (action) => {
        this._handleMenuAction(action);
      },
      onTitleBarChanged: (state) => {
        this._applyTitleBar(state);
      },
      onTitleBarPress: (id) => {
        this.shadowRoot.querySelector('window-chrome')?.press(id);
      },
      onOpenFiles: (paths) => {
        this._openQueue.push(...paths);
        this._drainOpenFiles();
      },
      onNativeDialogClosed: () => {
        nativeDialogDismissed();
      },
    };
    this._stopNativeDialogWatch = onNativeDialogChange(() => this.requestUpdate());

    // Apply locale from query param if Java passed one (Rule I-1 / I-4)
    const params = new URLSearchParams(window.location.search);
    const locale = params.get('locale');
    if (locale) {
      document.documentElement.lang = locale;
      // RTL locales: Java sets dir appropriately via the load URL; mirror it here
      const rtlLocales = ['ar', 'he', 'fa', 'ur'];
      if (rtlLocales.some(l => locale.startsWith(l))) {
        document.documentElement.dir = 'rtl';
      }
    }

    this._runHandshake();
  }

  disconnectedCallback() {
    window.removeEventListener('keydown', this._onAcceleratorKeyDown, true);
    this._stopChromeWatch?.();
    this._stopNativeDialogWatch?.();
    super.disconnectedCallback();
  }

  // ── Rendering ─────────────────────────────────────────────────────────────

  render() {
    if (this._bridgeStatus === 'error') {
      return html`
        <div class="fatal-error">
          <h2>Bridge error</h2>
          <p>${this._errorMessage}</p>
          <p>Restart the application to try again.</p>
        </div>
      `;
    }

    // Off macOS the shell's own strip sits above the page. Before the handshake the platform is unknown.
    const chrome = !this._platform || this._platform === 'mac';
    // The bell sits in the title bar on macOS and in the status bar everywhere else (null = not yet known).
    const bellInStatusBar = !!this._platform && this._platform !== 'mac';

    return html`
      ${chrome ? html`
        <div class="titlebar">
          <window-chrome
            .showBell=${this._platform === 'mac'}
            .notifications=${this._appState.state.notifications}
            @notification-dismiss=${this._onNotificationDismiss}
            @notifications-clear=${this._onNotificationsClear}
            @notifications-seen=${this._onNotificationsSeen}
            @notification-open=${this._onNotificationOpen}
            @titlebar-hotspots=${this._onTitleBarHotspots}></window-chrome>
        </div>` : ''}
      <app-shell id="shell" .bellInStatusBar=${bellInStatusBar}
        @notification-dismiss=${this._onNotificationDismiss}
        @notifications-clear=${this._onNotificationsClear}
        @notifications-seen=${this._onNotificationsSeen}
        @notification-open=${this._onNotificationOpen}></app-shell>
      <material-notice-dialog
        .notice=${this._materialNotices[0] || null}
        @close=${() => { this._materialNotices = this._materialNotices.slice(1); }}
      ></material-notice-dialog>
      <file-notice-dialog
        .notice=${this._fileNotices[0] || null}
        @close=${() => { this._fileNotices = this._fileNotices.slice(1); }}
      ></file-notice-dialog>
      ${isNativeDialogOpen() ? html`<div class="native-dialog-scrim" aria-hidden="true"></div>` : ''}
    `;
  }

  // ── Keyboard accelerators (Rule M-2) ──────────────────────────────────────

  /**
   * Runs the command a key press is bound to, exactly as the menu item would. Java's table says which
   * keys; see `state/accelerators.js` for why the page, not Java, listens. A press the app doesn't
   * take (unavailable command, native text editing) is left untouched for the browser.
   */
  _onAcceleratorKeyDown = (e) => {
    const id = matchAccelerator(this._accelerators, e);
    if (!id || !shouldHandle(id, { editable: isEditableFocus(), enabled: isEnabled(id) })) return;
    e.preventDefault();
    if (!e.repeat) this._handleMenuAction(id);
  };

  // ── Title bar hotspots (Rule J-10) ────────────────────────────────────────

  /** Tells Java where the clickable parts of the title bar strip are; it relays presses on them back. */
  _onTitleBarHotspots = (e) => {
    bridge.setTitleBarHotspots(e.detail.hotspots).catch((err) => console.error('setTitleBarHotspots failed:', err));
  };

  // ── Notifications (the title bar's bell) ──────────────────────────────────

  _onNotificationDismiss = (e) => {
    bridge.dismissNotification(e.detail.id).catch((err) => console.error('dismissNotification failed:', err));
  };

  _onNotificationsClear = () => {
    bridge.clearNotifications().catch((err) => console.error('clearNotifications failed:', err));
  };

  _onNotificationsSeen = () => {
    bridge.markNotificationsSeen().catch((err) => console.error('markNotificationsSeen failed:', err));
  };

  /** A row was clicked: go to the printer (and project) it is about, when it names one that still exists. */
  _onNotificationOpen = async (e) => {
    const { printerId, projectId } = e.detail.notification;
    const state = this._appState.state;
    if (!printerId || !(state.printers || []).some((p) => p.identity === printerId)) return;
    try {
      await bridge.setActivePrinter(printerId);
      const project = projectId && (state.projects || []).find((p) => p.id === projectId);
      if (project) await bridge.setActiveProject(project.path);
    } catch (err) {
      console.error('Opening a notification failed:', err);
      return;
    }
    await this.updateComplete;
    this.renderRoot.getElementById('shell')?.showMode('workspace');
  };

  // ── Files the OS asked us to open ─────────────────────────────────────────

  /**
   * Opens the files in `_openQueue`, one at a time. Java only pushes after the handshake, but the
   * shell this routes through is rendered by the same update that flips `_bridgeStatus` to 'ok', so
   * this waits for it and is also called when the handshake finishes (a file can be queued by then).
   */
  async _drainOpenFiles() {
    if (this._draining || this._bridgeStatus !== 'ok') return;
    this._draining = true;
    try {
      await this.updateComplete;
      const shell = this.renderRoot.getElementById('shell');
      if (!shell) return;
      while (this._openQueue.length) {
        await this._openFile(shell, this._openQueue.shift());
      }
    } finally {
      this._draining = false;
    }
  }

  /** Projects and model libraries open; the other associated types have no import path yet. */
  async _openFile(shell, path) {
    console.info('Opening file from the OS:', path);
    const name = path.split(/[\\/]/).pop();
    const ext = name.slice(name.lastIndexOf('.') + 1).toLowerCase();
    switch (ext) {
      case 'rbxproj':
        await shell.openProject('open', path);
        break;
      case 'rbxmlib':
        await shell.openLibrary('open', path);
        break;
      default: {
        const kind = UNSUPPORTED_FILE_KINDS[ext];
        this._fileNotices = [...this._fileNotices, {
          title: "Can't open this file yet",
          message: kind
            ? `${name} is a ${kind} file. rbxslicer can't import those yet.`
            : `${name} isn't a file rbxslicer can open.`,
        }];
      }
    }
  }

  // ── Bridge handshake (Rule B-7) ───────────────────────────────────────────

  async _runHandshake() {
    try {
      const { ok, javaVersion, platform, theme, accelerators } = await bridge.handshake();
      if (!ok) {
        this._fatalError(
          `Bridge version mismatch: ui=${BRIDGE_VERSION}, java=${javaVersion}. ` +
          `Update both sides together (Rule B-7).`
        );
        return;
      }

      this._platform = platform;
      this._accelerators = accelerators ?? [];
      applyTheme(theme);
      this._stopChromeWatch?.();
      this._stopChromeWatch = watchChromeColour((colour, palette) => {
        bridge.setWindowBackground(colour, palette).catch((e) => console.warn('Window background not set', e));
      });
      this._bridgeStatus = 'ok';
      // Edit menu enable/disable follows text-field focus (Rule M-3); runs on every platform
      // because macOS's native screen-menu items are driven by it.
      installEditMenuSync();
      // Load initial state from Java
      const state = await bridge.getAppState();
      this._appState.update(state);

      // Full-bleed title bar metrics (no-op off JBR — Java reports supported: false there).
      const titleBar = await bridge.getTitleBar();
      this._applyTitleBar(titleBar);

      // Anything the OS asked us to open before we were ready (Java pushes after the handshake).
      this._drainOpenFiles();
    } catch (err) {
      console.warn('Bridge handshake failed:', err.message);
      // In dev mode (Vite server, no live Java), degrade gracefully
      if (window.location.hostname === 'localhost') {
        console.info('Running without live Java backend — bridge calls will fail');
        this._bridgeStatus = 'ok'; // allow UI to render for frontend dev
        // No Java to report real title-bar metrics — fall back to the chrome's own
        // fixed height so window-chrome is visible under `npm run dev` (Rule J-10
        // still governs the real, JBR-reported value once Java is live).
        this.style.setProperty('--titlebar-height', 'var(--h-chrome)');
      } else {
        this._fatalError(err.message);
      }
    }
  }

  /**
   * Applies title bar metrics from Java as CSS custom properties (see TitleBarState in
   * bridge-contract.js). Called on initial handshake and again on PUSH_TITLE_BAR_CHANGED
   * (fullscreen/maximize transitions move the traffic-light insets).
   *
   * @param {import('../bridge/bridge-contract.js').TitleBarState} state
   */
  _applyTitleBar(state) {
    const height = state?.supported ? state.height : 0;
    const left = state?.supported ? state.leftInset : 0;
    const right = state?.supported ? state.rightInset : 0;
    this.style.setProperty('--titlebar-height', `${height}px`);
    this.style.setProperty('--titlebar-inset-left', `${left}px`);
    this.style.setProperty('--titlebar-inset-right', `${right}px`);
  }

  _fatalError(message) {
    console.error('Fatal bridge error:', message);
    this._bridgeStatus = 'error';
    this._errorMessage = message;
  }

  // ── Menu action handler (Rule M-1) ────────────────────────────────────────

  _handleMenuAction(action) {
    console.debug('[menu]', action);
    switch (action) {
      case 'file.newProject':
        this.renderRoot.getElementById('shell')?.openProject('create');
        break;
      case 'file.openProject':
        this.renderRoot.getElementById('shell')?.openProject('open');
        break;
      case 'file.newLibrary':
        this.renderRoot.getElementById('shell')?.openLibrary('create');
        break;
      case 'file.openLibrary':
        this.renderRoot.getElementById('shell')?.openLibrary('open');
        break;
      case 'help.about':
        // The Java menus open the native dialog directly; this is the page-side route to it.
        bridge.showAbout().catch(err => console.error('showAbout error:', err));
        break;
      case 'file.quit':
        // The Java menus close the window directly; this is the page-side route to it.
        bridge.requestQuit().catch(err => console.error('requestQuit error:', err));
        break;
      case 'edit.undo':
      case 'edit.redo': {
        // Text undo while a text field is focused (so the group-name field keeps its own history);
        // otherwise the Prepare view's active project, if one is showing. Reached from the mac
        // accelerators too: MenuBarFactory pushes these instead of calling Java's edit directly.
        if (isEditableFocus()) {
          bridge.edit(action.slice('edit.'.length)).catch(err => console.error('edit error:', err));
          break;
        }
        const target = undoTarget();
        const undo = action === 'edit.undo';
        if (!target || !(undo ? target.canUndo : target.canRedo)) break;
        // The view's own in-flight lock and error slot handle a failure; nothing to catch here.
        undo ? target.undo() : target.redo();
        break;
      }
      case 'edit.copy':
      case 'edit.paste': {
        // A focused text field keeps its own clipboard; otherwise the Prepare view's selected model
        // (Copy) or copied model (Paste); otherwise the browser's own, which copies selected page text.
        // Reached from the accelerators on every platform: MenuBarFactory pushes these like Undo/Redo.
        const target = isEditableFocus() ? null : undoTarget();
        const copy = action === 'edit.copy';
        if (target && (copy ? target.canCopy : target.canPaste)) {
          copy ? target.copy() : target.paste();
          break;
        }
        bridge.edit(action.slice('edit.'.length)).catch(err => console.error('edit error:', err));
        break;
      }
      case 'edit.cut':
      case 'edit.selectAll':
        // Reached from the accelerators off macOS; the Java menu items call the browser directly.
        bridge.edit(action.slice('edit.'.length)).catch(err => console.error('edit error:', err));
        break;
      case 'edit.delete':
        if (!isEditableFocus() && undoTarget()?.canDelete) undoTarget().delete();
        break;
      case 'project.group':
        if (undoTarget()?.canGroup) undoTarget().group();
        break;
      case 'project.ungroup':
        if (undoTarget()?.canUngroup) undoTarget().ungroup();
        break;
      case 'app.settings':
        this.renderRoot.getElementById('shell')?.openSettings();
        break;
      case 'view.workspace':
      case 'view.library':
      case 'view.materials':
      case 'view.heads':
        this.renderRoot.getElementById('shell')?.showMode(action.slice('view.'.length));
        break;
      case 'printer.add':
        this.renderRoot.getElementById('shell')?.addPrinter();
        break;
      default: {
        if (!WORKSPACE_COMMAND_IDS.includes(action)) {
          console.warn('Unhandled menu action:', action);
          break;
        }
        const command = workspaceCommand(action);
        if (command?.enabled) command.run();
      }
    }
  }
}

customElements.define('app-root', AppRoot);
