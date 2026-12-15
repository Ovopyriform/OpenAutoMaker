import { LitElement, html, css } from 'lit';
import { classMap } from 'lit/directives/class-map.js';
import { bridge } from '../bridge/java-bridge.js';
import '../design-system/rbx-icon.js';
import '../design-system/rbx-button.js';
import '../design-system/rbx-toggle.js';
import '../design-system/rbx-slider.js';
import '../design-system/segmented-control.js';
import { nativeSelectBase } from '../design-system/native-select-styles.js';
import '../design-system/settings-section.js';
import '../design-system/settings-row.js';
import '../design-system/text-input.js';
import { applyTheme } from '../state/theme.js';

/** @typedef {import('../bridge/bridge-contract.js').LibraryPreference} LibraryPreference */
/** @typedef {import('../bridge/bridge-contract.js').ArrangePreferences} ArrangePreferences */
/** @typedef {import('../bridge/bridge-contract.js').AppearancePreferences} AppearancePreferences */
/** @typedef {import('../bridge/bridge-contract.js').NotificationPreferences} NotificationPreferences */

/** Rotation choices for Arrange, in the order the segmented control shows them. */
const ARRANGE_ROTATIONS = [
  { value: 'none', label: 'None' },
  { value: 'quarter', label: '90°' },
  { value: 'fine', label: '15° steps' },
];

/** Where Arrange puts the packed cluster on the bed. */
const ARRANGE_ANCHORS = [
  { value: 'centre', label: 'Centre' },
  { value: 'frontLeft', label: 'Front left' },
  { value: 'frontRight', label: 'Front right' },
  { value: 'backLeft', label: 'Back left' },
  { value: 'backRight', label: 'Back right' },
];

/** Theme choices, in the order the segmented control shows them (`Settings.jsx`'s Appearance page). */
const THEMES = [
  { value: 'light', label: 'Light' },
  { value: 'dark', label: 'Dark' },
  { value: 'system', label: 'Match system' },
];

/** How a notification is delivered, in the order the segmented control shows them. */
const NOTIFICATION_DELIVERIES = [
  { value: 'app', label: 'In app' },
  { value: 'native', label: 'System' },
  { value: 'both', label: 'Both' },
];

/** The events that can notify, in the order the Events card lists them. `printFailed` covers a print that
 *  stopped part way, never started or couldn't be sent; `printerOffline` also covers it coming back. */
const NOTIFICATION_EVENTS = [
  { key: 'printFinished', label: 'Print finished', note: 'A print you sent from rbxslicer reached the end.' },
  { key: 'printFailed', label: 'Print stopped or failed', note: 'A print stopped part way, never started, or could not be sent. Cancelling it yourself does not notify.' },
  { key: 'printerOffline', label: 'Printer lost connection', note: 'A connected printer went offline, and when it is back.' },
  { key: 'reelLow', label: 'Reel running low', note: 'A reel dropped below the level set underneath.' },
  { key: 'sliceFinished', label: 'Slice finished', note: 'A slice completed and is ready to preview.' },
  { key: 'sliceFailed', label: 'Slice failed', note: 'A slice could not be completed.' },
];

/** The stored notification defaults, shown when there is no live Java backend (Vite dev server). */
const NOTIFICATION_DEFAULTS = {
  enabled: true, delivery: 'both', printFinished: true, printFailed: true, printerOffline: true,
  reelLow: true, sliceFinished: true, sliceFailed: true, reelLowThresholdM: 20,
};

/** The stored defaults, shown when there is no live Java backend (Vite dev server). */
const ARRANGE_DEFAULTS = { spacingMm: 2.5, rotation: 'quarter', anchor: 'centre', regroupUserGroups: false };

/** Placeholder app metadata for the Information page's About card — see `pom.xml`; not backed by
 *  a real build-info source yet, so this is presentational, not wired to a live version check. */
const APP_VERSION = '1.0-SNAPSHOT';

/**
 * Libraries distributed with the app, for the Information page's Libraries card — an open-source
 * attribution list of rbxslicer's *direct* dependencies only: what the `rbxslicer-*` poms declare,
 * the bundled CuraEngine and JetBrains Runtime, and the web UI's runtime npm dependencies.
 * Anything those pull in (CuraEngine's native libraries, JBR's JCEF, Avaje's helpers, …) is
 * covered by the dependency that brings it. Just a name plus where to find it: `website` is the
 * project's own site (omitted when it has none distinct from its source repo — the name then
 * renders as plain text instead of a link), `repo` is always shown, labelled by where it is
 * hosted (see `repoLabel`).
 */
const RUNTIME_LIBRARIES = [
  { name: 'JetBrains Runtime (JBR)', repo: 'https://github.com/JetBrains/JetBrainsRuntime' },
  { name: 'JBR API', repo: 'https://github.com/JetBrains/JetBrainsRuntimeApi' },
  { name: 'CuraEngine', repo: 'https://github.com/Ultimaker/CuraEngine' },
  { name: 'Jackson', repo: 'https://github.com/FasterXML/jackson' },
  {
    name: 'Apache Commons Lang',
    website: 'https://commons.apache.org/proper/commons-lang/',
    repo: 'https://github.com/apache/commons-lang',
  },
  {
    name: 'jSerialComm',
    website: 'https://fazecast.github.io/jSerialComm/',
    repo: 'https://github.com/Fazecast/jSerialComm',
  },
  { name: 'JavaDoesUSB', repo: 'https://github.com/manuelbl/JavaDoesUSB' },
  { name: 'JSch (mwiede fork)', repo: 'https://github.com/mwiede/jsch' },
  {
    name: 'Protocol Buffers',
    website: 'https://protobuf.dev',
    repo: 'https://github.com/protocolbuffers/protobuf',
  },
  {
    name: 'Avaje Inject',
    website: 'https://avaje.io/inject/',
    repo: 'https://github.com/avaje/avaje-inject',
  },
  {
    name: 'Log4j 2',
    website: 'https://logging.apache.org/log4j/2.x/',
    repo: 'https://github.com/apache/logging-log4j2',
  },
  { name: 'Lit', website: 'https://lit.dev', repo: 'https://github.com/lit/lit' },
  { name: 'three.js', website: 'https://threejs.org', repo: 'https://github.com/mrdoob/three.js' },
];

/** Hosts whose link text differs from their bare hostname. */
const HOST_LABELS = {
  'github.com': 'GitHub',
};

/**
 * Link text for a library's repository URL — where it is hosted (e.g. "GitHub"), falling back to
 * the bare hostname for a host not in `HOST_LABELS`.
 *
 * @param {string} url
 * @returns {string}
 */
function repoLabel(url) {
  const host = new URL(url).hostname.replace(/^www\./, '');
  return HOST_LABELS[host] ?? host;
}

const PAGES = [
  { id: 'libraries', label: 'Model Libraries', icon: 'folder' },
  { id: 'printing', label: 'Print and Prepare', icon: 'printer' },
  { id: 'notifications', label: 'Notifications', icon: 'bell' },
  { id: 'appearance', label: 'Appearance', icon: 'contrast' },
  { id: 'information', label: 'Information', icon: 'infoCircle' },
];

/**
 * The Settings mode: a five-item sidebar (Model Libraries, Print and Prepare, Notifications, Appearance, Information) over a card-style main pane,
 * styled after `ui_kits/rbxslicer/Settings.jsx` (`SettingsSection`/`SettingsRow` cards) — but
 * scoped to only the pages this increment actually backs with real data, unlike the design's
 * much larger multi-page mockup (Printers/Account/Materials/Profiles/Network/... aren't built
 * here).
 *
 * `initialPage` is read once on connect so the Help > About native menu path
 * (`app-root.js#_handleMenuAction` → `app-shell.js#openSettings`) can land directly on the
 * Information page; later plain nav-rail clicks into Settings re-mount this element with
 * `initialPage` unset and get the default (Model Libraries).
 */
class SettingsMode extends LitElement {
  static properties = {
    initialPage: { type: String },
    _page: { state: true },
    /** @type {LibraryPreference[]} */
    _libraries: { state: true },
    _status: { state: true }, // 'loading' | 'ok' | 'error'
    _errorMessage: { state: true },
    /** @type {?boolean} null until loaded */
    _enforceHardened: { state: true },
    _safetyFeatures: { state: true },
    _printingError: { state: true },
    /** @type {?ArrangePreferences} null until loaded */
    _arrange: { state: true },
    /** @type {?number} the spacing slider's value while it is being dragged (written on release) */
    _spacingDraft: { state: true },
    _arrangeError: { state: true },
    /** @type {?AppearancePreferences} null until loaded */
    _appearance: { state: true },
    _appearanceError: { state: true },
    /** @type {?NotificationPreferences} null until loaded */
    _notifications: { state: true },
    _notificationsError: { state: true },
    _pendingId: { state: true },
    _writeError: { state: true },
  };

  static styles = css`
    :host {
      flex: 1;
      display: grid;
      grid-template-columns: var(--w-sidebar) 1fr;
      overflow: hidden;
      min-height: 0;
      background: var(--surface);
    }

    .sidebar {
      border-right: var(--hairline) solid var(--border);
      background: var(--surface);
      padding: var(--sp-4);
      overflow-y: auto;
    }

    .item {
      display: flex;
      align-items: center;
      gap: var(--sp-4);
      padding: var(--sp-3) var(--sp-5);
      font-size: var(--fs-12);
      border-radius: var(--r-sm);
      cursor: pointer;
      user-select: none;
      color: var(--text-2);
    }
    .item:hover {
      background: var(--surface-2);
      color: var(--text);
    }
    .item.active {
      background: var(--surface-2);
      color: var(--text);
      font-weight: var(--fw-medium);
    }
    .item rbx-icon {
      color: var(--text-3);
      flex-shrink: 0;
    }
    .item.active rbx-icon {
      color: var(--text);
    }

    .main {
      overflow-y: auto;
      padding: var(--sp-9);
    }

    .main h2 {
      margin: 0 0 var(--sp-2);
      font-size: var(--fs-22);
      font-weight: var(--fw-medium);
      color: var(--text);
    }

    .main .sub {
      margin: 0 0 var(--sp-7);
      font-size: var(--fs-13);
      color: var(--text-3);
    }

    .state {
      padding: var(--sp-9);
      font-size: var(--fs-12);
      color: var(--text-3);
    }
    .state.error {
      color: var(--danger);
    }

    .mono {
      font-family: var(--font-mono);
      font-size: var(--fs-12);
      color: var(--text-2);
    }

    .note {
      font-size: var(--fs-11);
      color: var(--text-3);
    }

    /* One fixed-width column for every input on the Print and Prepare page (slider, radio, dropdown), so the
       descriptions all start at the same x. A toggle is 28px wide, so it takes the same column as
       a right margin and stays left-aligned within it. */
    :host {
      --control-w: 240px;
    }
    .control {
      flex: none;
      width: var(--control-w);
    }
    .control.off {
      opacity: 0.5;
      pointer-events: none;
    }
    rbx-toggle.in-column {
      flex: none;
      margin-right: calc(var(--control-w) - 28px);
    }

    select {
      ${nativeSelectBase}
      padding: 5px 10px;
      width: 100%;
    }

    .about-description {
      padding: var(--sp-6) 0;
      font-size: var(--fs-11);
      color: var(--text-3);
      line-height: var(--lh-help);
    }

    .link {
      font-size: var(--fs-12);
      color: var(--text-2);
      text-decoration: none;
      cursor: pointer;
    }
    .link:hover {
      color: var(--text);
      text-decoration: underline;
    }
  `;

  constructor() {
    super();
    this.initialPage = null;
    this._page = 'libraries';
    this._libraries = /** @type {LibraryPreference[]} */ ([]);
    this._status = 'loading';
    this._errorMessage = '';
    this._pendingId = null;
    this._writeError = '';
    this._enforceHardened = null;
    this._safetyFeatures = null;
    this._printingError = '';
    this._arrange = null;
    this._spacingDraft = null;
    this._arrangeError = '';
    this._appearance = null;
    this._appearanceError = '';
    this._notifications = null;
    this._notificationsError = '';
  }

  connectedCallback() {
    super.connectedCallback();
    if (this.initialPage) this._page = this.initialPage;
    this._load();
    this._loadPrinting();
    this._loadArrange();
    this._loadAppearance();
    this._loadNotifications();
  }

  async _load() {
    this._status = 'loading';
    try {
      this._libraries = await bridge.getLibraryPreferences();
      this._status = 'ok';
    } catch (err) {
      console.error('getLibraryPreferences failed:', err);
      // Dev mode (Vite server, no live Java) — degrade gracefully, matching materials-mode.js.
      if (window.location.hostname === 'localhost') {
        console.info('Running without live Java backend — library list will be empty');
        this._libraries = [];
        this._status = 'ok';
        return;
      }
      this._errorMessage = err.message;
      this._status = 'error';
    }
  }

  async _loadPrinting() {
    try {
      const prefs = await bridge.getPrintingPreferences();
      this._enforceHardened = prefs.enforceHardenedHeadForFilled;
      this._safetyFeatures = prefs.safetyFeaturesEnabled;
    } catch (err) {
      console.error('getPrintingPreferences failed:', err);
      // Dev mode (Vite server, no live Java) — show the default rather than an error.
      if (window.location.hostname === 'localhost') {
        this._enforceHardened = true;
        this._safetyFeatures = true;
      } else this._printingError = err.message;
    }
  }

  async _loadArrange() {
    try {
      this._arrange = await bridge.getArrangePreferences();
    } catch (err) {
      console.error('getArrangePreferences failed:', err);
      // Dev mode (Vite server, no live Java) — show the defaults rather than an error.
      if (window.location.hostname === 'localhost') this._arrange = { ...ARRANGE_DEFAULTS };
      else this._arrangeError = err.message;
    }
  }

  async _loadAppearance() {
    try {
      const prefs = await bridge.getAppearancePreferences();
      this._appearance = {
        theme: THEMES.some((t) => t.value === prefs.theme) ? prefs.theme : 'system',
        darkTrayIcon: prefs.darkTrayIcon ?? null,
      };
    } catch (err) {
      console.error('getAppearancePreferences failed:', err);
      // Dev mode (Vite server, no live Java) — show the default rather than an error.
      if (window.location.hostname === 'localhost') this._appearance = { theme: 'system', darkTrayIcon: null };
      else this._appearanceError = err.message;
    }
  }

  async _loadNotifications() {
    try {
      this._notifications = await bridge.getNotificationPreferences();
    } catch (err) {
      console.error('getNotificationPreferences failed:', err);
      // Dev mode (Vite server, no live Java) — show the defaults rather than an error.
      if (window.location.hostname === 'localhost') this._notifications = { ...NOTIFICATION_DEFAULTS };
      else this._notificationsError = err.message;
    }
  }

  /** @param {Partial<NotificationPreferences>} changes
   *  Nothing flips locally: the controls show only what comes back, so a refusal leaves them where they were. */
  async #setNotifications(changes) {
    this._notificationsError = '';
    try {
      this._notifications = await bridge.setNotificationPreference(changes);
    } catch (err) {
      console.error('setNotificationPreference failed:', err);
      this._notificationsError = err.message;
      this.requestUpdate(); // an input the user typed into reverts to the stored value
    }
  }

  /** @param {AppearancePreferences['theme']} theme
   *  Nothing flips locally: the control and the app's colours change only once Java has stored it. */
  async #onTheme(theme) {
    this._appearanceError = '';
    try {
      this._appearance = await bridge.setAppearancePreference({ theme });
      applyTheme(this._appearance.theme);
    } catch (err) {
      console.error('setAppearancePreference failed:', err);
      this._appearanceError = err.message;
    }
  }

  /** @param {boolean} dark
   *  Nothing flips locally: the toggle shows only what Java stored, so a refusal leaves it where it was. */
  async #onDarkTrayIcon(dark) {
    this._appearanceError = '';
    try {
      this._appearance = await bridge.setAppearancePreference({ darkTrayIcon: dark });
    } catch (err) {
      console.error('setAppearancePreference failed:', err);
      this._appearanceError = err.message;
      this.requestUpdate(); // the toggle reverts to the stored value
    }
  }

  /** Writes arrange preferences (all or nothing). Nothing flips locally: the controls show only
   *  what comes back, so a refusal leaves them where they were and shows under the section title. */
  async #setArrange(changes) {
    this._arrangeError = '';
    try {
      this._arrange = await bridge.setArrangePreference(changes);
    } catch (err) {
      console.error('setArrangePreference failed:', err);
      this._arrangeError = err.message;
    } finally {
      this._spacingDraft = null;
    }
  }

  /** @param {boolean} enforce */
  async #onEnforceHardened(enforce) {
    this._printingError = '';
    try {
      this._enforceHardened = (await bridge.setEnforceHardenedHeadForFilled(enforce)).enforceHardenedHeadForFilled;
    } catch (err) {
      console.error('setPrintingPreference failed:', err);
      this._printingError = err.message;
    }
  }

  /** @param {boolean} enabled */
  async #onSafetyFeatures(enabled) {
    this._printingError = '';
    try {
      this._safetyFeatures = (await bridge.setSafetyFeaturesEnabled(enabled)).safetyFeaturesEnabled;
    } catch (err) {
      console.error('setPrintingPreference failed:', err);
      this._printingError = err.message;
    }
  }

  /**
   * @param {string} id
   * @param {boolean} enabled
   */
  async #onToggle(id, enabled) {
    this._pendingId = id;
    this._writeError = '';
    try {
      this._libraries = await bridge.setLibraryPreference(id, enabled);
    } catch (err) {
      console.error('setLibraryPreference failed:', err);
      this._writeError = err.message;
    } finally {
      this._pendingId = null;
    }
  }

  #selectPage(id) {
    this._page = id;
  }

  /**
   * Opens a library's website/license/repository link in the platform default browser rather
   * than navigating the embedded JCEF browser (which has no general external-navigation support).
   *
   * @param {Event} e
   * @param {string} url
   */
  #openLink(e, url) {
    e.preventDefault();
    bridge.openExternalUrl(url).catch((err) => console.error('openExternalUrl failed:', err));
  }

  render() {
    return html`
      <div class="sidebar">
        ${PAGES.map((p) => html`
          <div
            class=${classMap({ item: true, active: p.id === this._page })}
            role="button"
            tabindex="0"
            @click=${() => this.#selectPage(p.id)}
            @keydown=${(e) => (e.key === 'Enter' || e.key === ' ') && this.#selectPage(p.id)}
          >
            <rbx-icon name=${p.icon} size="14"></rbx-icon>
            <span>${p.label}</span>
          </div>
        `)}
      </div>
      <div class="main">${this.#renderPage()}</div>
    `;
  }

  #renderPage() {
    switch (this._page) {
      case 'information': return this.#renderInformation();
      case 'notifications': return this.#renderNotifications();
      case 'appearance': return this.#renderAppearance();
      case 'printing': return this.#renderPrinting();
      default: return this.#renderLibraries();
    }
  }

  #renderNotifications() {
    const n = this._notifications;
    return html`
      <h2>Notifications</h2>
      <p class="sub">Choose which events alert you, and how.</p>

      ${this._notificationsError ? html`<div class="state error">${this._notificationsError}</div>` : ''}

      ${n ? html`
        <settings-section title="Delivery">
          <settings-row first label="Notifications">
            <rbx-toggle class="in-column" ?checked=${n.enabled} label="Notifications"
              @toggle-change=${(e) => this.#setNotifications({ enabled: e.detail.checked })}></rbx-toggle>
            <span class="note">Turn off to silence every event below.</span>
          </settings-row>
          <settings-row label="Show notifications">
            <div class=${classMap({ control: true, off: !n.enabled })}>
              <rbx-segmented-control fill .options=${NOTIFICATION_DELIVERIES} .value=${n.delivery}
                @sc-change=${(e) => this.#setNotifications({ delivery: e.detail.value })}></rbx-segmented-control>
            </div>
            <span class="note">
              In app is the bell in the title bar. System is your computer's notification centre.
              Both does each.
            </span>
          </settings-row>
        </settings-section>

        <settings-section title="Events">
          ${NOTIFICATION_EVENTS.map((ev, i) => html`
            <settings-row ?first=${i === 0} label=${ev.label}>
              <rbx-toggle class="in-column" ?checked=${n[ev.key]} ?disabled=${!n.enabled} label=${ev.label}
                @toggle-change=${(e) => this.#setNotifications({ [ev.key]: e.detail.checked })}></rbx-toggle>
              <span class="note">${ev.note}</span>
            </settings-row>
            ${ev.key === 'reelLow' ? html`
              <settings-row label="Warn when reel below">
                <div class="control">
                  <text-input mono suffix="metres" .width=${110} min="1" max="200" step="1"
                    ?disabled=${!n.enabled || !n.reelLow} .value=${String(n.reelLowThresholdM)}
                    @input-commit=${(e) => this.#setNotifications({ reelLowThresholdM: Number(e.detail.value) })}></text-input>
                </div>
                <span class="note">Whole metres of filament left, 1 to 200.</span>
              </settings-row>` : ''}
          `)}
        </settings-section>
      ` : ''}
    `;
  }

  #renderAppearance() {
    const a = this._appearance;
    return html`
      <h2>Appearance</h2>
      <p class="sub">How rbxslicer looks.</p>

      ${this._appearanceError ? html`<div class="state error">${this._appearanceError}</div>` : ''}

      ${a ? html`
        <settings-section>
          <settings-row first label="Theme">
            <div class="control">
              <rbx-segmented-control fill .options=${THEMES} .value=${a.theme}
                @sc-change=${(e) => this.#onTheme(e.detail.value)}></rbx-segmented-control>
            </div>
            <span class="note">Match system follows your computer's light or dark setting.</span>
          </settings-row>
          ${a.darkTrayIcon !== null ? html`
            <settings-row label="Use dark tray icon">
              <rbx-toggle class="in-column" ?checked=${a.darkTrayIcon} label="Use dark tray icon"
                @toggle-change=${(e) => this.#onDarkTrayIcon(e.detail.checked)}></rbx-toggle>
              <span class="note">For a light taskbar or panel. The icon is white by default.</span>
            </settings-row>
          ` : ''}
        </settings-section>
      ` : ''}
    `;
  }

  #renderPrinting() {
    return html`
      <h2>Print and Prepare</h2>
      <p class="sub">How rbxslicer checks what you load on a printer.</p>

      ${this._printingError ? html`<div class="state error">${this._printingError}</div>` : ''}

      <settings-section title="Restrictions">
        <settings-row first label="Require a hardened head for filled materials">
          <rbx-toggle class="in-column"
            ?checked=${this._enforceHardened !== false}
            ?disabled=${this._enforceHardened === null}
            label="Require a hardened head for filled materials"
            @toggle-change=${(e) => this.#onEnforceHardened(e.detail.checked)}
          ></rbx-toggle>
          <span class="note">
            Carbon- and glass-filled filaments wear a standard nozzle. When on, they can't be chosen
            for a virtual printer unless its head is hardened.
          </span>
        </settings-row>
        <settings-row label="Safety features enabled">
          <rbx-toggle class="in-column"
            ?checked=${this._safetyFeatures !== false}
            ?disabled=${this._safetyFeatures === null}
            label="Safety features enabled"
            @toggle-change=${(e) => this.#onSafetyFeatures(e.detail.checked)}
          ></rbx-toggle>
          <span class="note">
            Applies to maintenance commands such as Remove head, which open the door. When off they use
            the unsafe variant and unlock it without the usual safety check. It does not change what
            slicing produces.
          </span>
        </settings-row>
      </settings-section>

      ${this.#renderArrange()}
    `;
  }

  /** Prepare's Arrange options. Hidden until the preferences have loaded (there is nothing true to show before). */
  #renderArrange() {
    if (this._arrangeError && !this._arrange) return html`<div class="state error">${this._arrangeError}</div>`;
    const a = this._arrange;
    if (!a) return '';
    const spacing = this._spacingDraft ?? a.spacingMm;
    return html`
      ${this._arrangeError ? html`<div class="state error">${this._arrangeError}</div>` : ''}
      <settings-section title="Arrange">
        <settings-row first label="Spacing between models">
          <div class="control">
            <rbx-slider label="Gap" min="0" max="20" step="0.5" .value=${spacing}
              display=${`${spacing} mm`} .marks=${['0 mm', '20 mm']}
              @slider-change=${(e) => { this._spacingDraft = e.detail.value; }}
              @slider-commit=${(e) => this.#setArrange({ spacingMm: e.detail.value })}></rbx-slider>
          </div>
          <span class="note">The least room Arrange leaves between any two models. It can end up a little more.</span>
        </settings-row>
        <settings-row label="Turning models">
          <div class="control">
            <rbx-segmented-control fill .options=${ARRANGE_ROTATIONS} .value=${a.rotation}
              @sc-change=${(e) => this.#setArrange({ rotation: e.detail.value })}></rbx-segmented-control>
          </div>
          <span class="note">
            Whether Arrange may turn models flat on the bed to fit more in. 90° tries each model as it is
            and turned a quarter; 15° steps tries every 15 degrees, which packs tighter but takes longer.
          </span>
        </settings-row>
        <settings-row label="Placement">
          <div class="control">
            <select aria-label="Placement" @change=${(e) => this.#setArrange({ anchor: e.target.value })}>
              ${ARRANGE_ANCHORS.map((o) => html`<option value=${o.value} ?selected=${o.value === a.anchor}>${o.label}</option>`)}
            </select>
          </div>
          <span class="note">Where the arranged models sit on the bed.</span>
        </settings-row>
        <settings-row label="Pack grouped models separately">
          <rbx-toggle class="in-column"
            ?checked=${a.regroupUserGroups}
            label="Pack grouped models separately"
            @toggle-change=${(e) => this.#setArrange({ regroupUserGroups: e.detail.checked })}
          ></rbx-toggle>
          <span class="note">
            For a group made from several models: pack its members one by one, keeping them in the group,
            instead of moving the group as one block. A group split from a single imported model always
            moves as one block.
          </span>
        </settings-row>
      </settings-section>
    `;
  }

  #renderLibraries() {
    return html`
      <h2>Model Libraries</h2>
      <p class="sub">Turn rbxslicer's bundled sample model libraries on or off.</p>

      ${this._status === 'loading' ? html`<div class="state">Loading libraries…</div>` : ''}
      ${this._status === 'error'
        ? html`<div class="state error">Could not load libraries: ${this._errorMessage}</div>`
        : ''}
      ${this._writeError ? html`<div class="state error">${this._writeError}</div>` : ''}

      ${this._status === 'ok' ? html`
        <settings-section>
          ${this._libraries.map((lib, i) => html`
            <settings-row ?first=${i === 0} label=${lib.displayName}>
              <rbx-toggle
                ?checked=${lib.enabled}
                ?disabled=${this._pendingId === lib.id}
                label=${lib.displayName}
                @toggle-change=${(e) => this.#onToggle(lib.id, e.detail.checked)}
              ></rbx-toggle>
              ${lib.enabled !== lib.open
                ? html`<span class="note">Reopens next time rbxslicer starts.</span>`
                : ''}
            </settings-row>
          `)}
        </settings-section>
      ` : ''}
    `;
  }

  #renderInformation() {
    return html`
      <h2>Information</h2>
      <p class="sub">A ground-up slicer and host for the Robox line of printers.</p>

      <settings-section title="About">
        <div class="about-description">
          rbxslicer is a ground-up reimplementation of a slicer and host for the Robox line of
          printers, inspired by AutoMaker. It is not a continuation of AutoMaker's own codebase.
          Robox is a trademark of CEL UK Ltd. This project is not affiliated with CEL.
        </div>
        <settings-row label="Version"><span class="mono">${APP_VERSION}</span></settings-row>
        <settings-row label="License"><span class="mono">GPL-3.0</span></settings-row>
        <settings-row label="Resources">
          <rbx-button variant="outlined" disabled>Documentation</rbx-button>
          <rbx-button variant="outlined" disabled>GitHub</rbx-button>
          <rbx-button variant="outlined" disabled>Report issue</rbx-button>
        </settings-row>
      </settings-section>

      <settings-section title="Libraries">
        ${RUNTIME_LIBRARIES.map((lib, i) => html`
          <settings-row ?first=${i === 0} label=${lib.name}>
            ${lib.website ? html`
              <a slot="label" href="#" class="link" @click=${(e) => this.#openLink(e, lib.website)}>${lib.name}</a>
            ` : ''}
            <a href="#" class="link" @click=${(e) => this.#openLink(e, lib.repo)}>${repoLabel(lib.repo)}</a>
          </settings-row>
        `)}
      </settings-section>
    `;
  }
}

customElements.define('settings-mode', SettingsMode);
