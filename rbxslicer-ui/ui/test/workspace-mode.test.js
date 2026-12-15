/**
 * workspace-mode behavioral tests (Rule TE-1).
 *
 * Focused on the printers panel reading from the shared app state (Rule B-6 — no fetch of its
 * own) and the Add Printer modal's discovery lifecycle: opening it must start network discovery,
 * and every close route must stop it. The bridge is mocked via window.javaCall (Rule TE-2).
 *
 * Run: cd ui && npm test
 */

import { html, fixture, expect } from '@open-wc/testing';
import { AppStateController } from '../src/state/app-state.js';

/** Every command this suite's mock understands, in call order, reset in beforeEach. */
let calls = [];

/** The libraries `getModelLibraries` reports; tests reassign it. */
let modelLibraries = [];
let addFromFileResult;

/** What `sliceProject` answers with — a `{status, message}` object, or a function returning a
 *  promise of one when a test needs the slice to stay pending. */
let sliceResult = { status: 'SUCCEEDED', message: 'ok' };

/** What `arrangeProject` answers with: a `{placed, unplaced}` object, or a function returning a
 *  promise that resolves to one (to stay pending) or rejects (its message becomes the 409's). */
let arrangeResult = { placed: 1, unplaced: [] };

/** What `sendToPrinter` answers with: `null` succeeds at once; a function returns a promise that
 *  resolves to succeed or rejects (its message becomes the 409's) to refuse. */
let sendResult = null;

/** What `exportGcode` answers with: `null` succeeds at once; a function returns a promise that
 *  resolves to succeed or rejects (its message becomes the failure's — `cancelled` is the dismissed dialog). */
let exportResult = null;

const DISCOVERY_STATE = { scanning: true, roots: [], discoveredPrinters: [] };

/** @param {{code: number, message: string}} [failure] set to make every command fail instead */
function installMock(failure) {
  window.javaCall = ({ request, onSuccess, onFailure }) => {
    const { command, ...payload } = JSON.parse(request);
    calls.push({ command, payload });
    if (failure) { onFailure(failure.code, failure.message); return; }
    switch (command) {
      case 'startPrinterDiscovery':
        onSuccess(JSON.stringify(DISCOVERY_STATE));
        return;
      case 'stopPrinterDiscovery':
        onSuccess('{}');
        return;
      case 'getPrintHeads':
        onSuccess('[]');
        return;
      case 'pairRoot':
      case 'probeRoot':
      case 'addNetworkPrinter':
        onSuccess(JSON.stringify(DISCOVERY_STATE));
        return;
      case 'addVirtualPrinter':
        onSuccess(JSON.stringify({ printers: [] }));
        return;
      case 'setActivePrinter':
        onSuccess(JSON.stringify({ activePrinterId: payload.identity }));
        return;
      case 'removePrinter':
        onSuccess(JSON.stringify({ printers: [] }));
        return;
      case 'addProjectModelFromFile':
        onSuccess(JSON.stringify(addFromFileResult));
        return;
      case 'sliceProject':
        Promise.resolve(typeof sliceResult === 'function' ? sliceResult() : sliceResult)
          .then((r) => onSuccess(JSON.stringify(r)));
        return;
      case 'cancelSlice':
        onSuccess('{}');
        return;
      case 'arrangeProject':
        Promise.resolve(typeof arrangeResult === 'function' ? arrangeResult() : arrangeResult)
          .then((r) => onSuccess(JSON.stringify(r)), (e) => onFailure(409, e.message));
        return;
      case 'sendToPrinter':
        Promise.resolve(typeof sendResult === 'function' ? sendResult() : null)
          .then(() => onSuccess('{}'), (e) => onFailure(409, e.message));
        return;
      case 'exportGcode':
        Promise.resolve(typeof exportResult === 'function' ? exportResult() : null)
          .then(() => onSuccess('{}'), (e) => onFailure(e.message === 'cancelled' ? 0 : 409, e.message));
        return;
      case 'pausePrint':
      case 'resumePrint':
      case 'cancelPrint':
        onSuccess('{}');
        return;
      case 'getModelLibraries':
        onSuccess(JSON.stringify({ libraries: modelLibraries, models: [] }));
        return;
      case 'addProjectModelToLibrary':
        onSuccess(JSON.stringify({ libraries: modelLibraries, models: [] }));
        return;
      case 'closeProject':
      case 'createProject':
      case 'openProject':
      case 'setActiveProject':
        onSuccess('{}');
        return;
      case 'startPrinterDetail':
        onSuccess(JSON.stringify({
          identity: '0001',
          nozzle0: { current: 0, target: 0, mode: 'OFF' },
          nozzle1: { current: 0, target: 0, mode: 'OFF' },
          bed: { current: 0, target: 0, mode: 'OFF' },
          ambient: { current: 0, target: 0, fanOn: false },
          head: { present: false, typeCode: '', name: null, compatible: false },
          reel0: { present: false, name: '', materialName: null, colourHex: '' },
          reel1: { present: false, name: '', materialName: null, colourHex: '' },
          doorOpen: false,
        }));
        return;
      case 'stopPrinterDetail':
      case 'startCameraFeed':
      case 'stopCameraFeed':
        onSuccess('{}');
        return;
      case 'getSlicePreview':
        onSuccess(JSON.stringify({
          slicedAt: 'one', extrusionsUrl: 'app://slice-preview/extrusions', travelsUrl: 'app://slice-preview/travels',
          predictedDuration: 600, toolChanges: 0, speed: { min: 20, max: 60 },
          layers: [{ z: 0.3, height: 0.3, extrusionEnd: 1, travelEnd: 1, seconds: 30 }],
          typeVolumes: [10, 0, 0, 0, 0, 0], nozzles: [{ index: 0, volume: 10 }, { index: 1, volume: 0 }], reels: [],
        }));
        return;
      case 'getPrintJobPreview':
        onSuccess(JSON.stringify({
          slicedAt: 'one', extrusionsUrl: 'app://print-job-preview/0001/extrusions?rev=1234567890123456',
          travelsUrl: 'app://print-job-preview/0001/travels?rev=1234567890123456',
          timelineUrl: 'app://print-job-preview/0001/timeline?rev=1234567890123456',
          predictedDuration: 600, duration: 600, toolChanges: 0, speed: { min: 20, max: 60 },
          layers: [{ z: 0.3, height: 0.3, extrusionEnd: 1, travelEnd: 1, timeStart: 0, timeEnd: 600, seconds: 600 }],
          waits: [], typeVolumes: [10, 0, 0, 0, 0, 0], nozzles: [{ index: 0, volume: 10 }, { index: 1, volume: 0 }], reels: [],
        }));
        return;
      default:
        onFailure(500, `unmocked command: ${command}`);
    }
  };
}
installMock();

import '../src/components/workspace-mode.js';

/** Resets the shared AppStateController state (module-scoped — see app-state.js) to a known
 *  baseline before every test, since it otherwise persists across tests in this file. */
function resetAppState() {
  const probe = { addController() {}, requestUpdate() {} };
  new AppStateController(probe).update({
    status: 'idle', version: 0, printers: [], activePrinterId: null, projects: [],
    discovery: { scanning: false, roots: [], discoveredPrinters: [] }, sliceStatus: null, printJobs: {},
  });
}

/** The footer's "Add printer" button — matched by its label text, not position, since "Add
 *  project" next to it (see workspace-mode.js) is only conditionally disabled now. */
function addPrinterButton(el) {
  return [...el.shadowRoot.querySelectorAll('.sidebar-footer rbx-button')]
    .find((b) => b.textContent.trim() === 'Add printer');
}

/** The footer's "Add project" button — see {@link addPrinterButton}. */
function addProjectButton(el) {
  return [...el.shadowRoot.querySelectorAll('.sidebar-footer rbx-button')]
    .find((b) => b.textContent.trim() === 'Add project');
}

/** Clicks the header's collapse toggle — never pokes `_collapsed` directly, so this exercises the
 *  same path a real user does. */
function collapse(el) {
  el.shadowRoot.querySelector('icon-button[icon="chevronLeft"]').click();
}

describe('workspace-mode', () => {

  beforeEach(() => {
    addFromFileResult = { index: 0, fileName: 'part.stl' };
    calls = [];
    resetAppState();
    installMock();
  });

  it('renders no printers when the shared state is empty', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    expect(el.shadowRoot.querySelectorAll('printer-card').length).to.equal(0);
    expect(el.shadowRoot.textContent).to.include('No printers yet');
  });

  it('renders printer-card rows from a state pushed after mount (no fetch of its own)', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);

    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800' },
      ],
    });
    await el.updateComplete;

    const cards = el.shadowRoot.querySelectorAll('printer-card');
    expect(cards.length).to.equal(1);
    expect(cards[0].name).to.equal('RBX01');

    // No bridge call was made for this — it arrived entirely via the shared state push.
    expect(calls.map((c) => c.command)).to.not.include('getPrinters');
  });

  it('keeps a surviving printer-card\'s own DOM node when an earlier entry is removed', async () => {
    // Positional (unkeyed) rendering would reuse DOM nodes by array index, so removing the first
    // entry would hand the second printer's data to the first card's old node instead of keeping
    // its own — see workspace-mode.js's use of lit's keyed repeat().
    const el = await fixture(html`<workspace-mode></workspace-mode>`);

    el.appState.update({
      printers: [
        { identity: '0001', name: 'Printer One', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800' },
        { identity: '0002', name: 'Printer Two', connectionType: 'NETWORK', status: 'idle',
          meta: 'Network · 192.168.1.5', serverAddress: '192.168.1.5', colourHex: '0000FF' },
      ],
    });
    await el.updateComplete;

    const survivor = el.shadowRoot.querySelectorAll('printer-card')[1];
    expect(survivor.name).to.equal('Printer Two');

    el.appState.update({
      printers: [
        { identity: '0002', name: 'Printer Two', connectionType: 'NETWORK', status: 'idle',
          meta: 'Network · 192.168.1.5', serverAddress: '192.168.1.5', colourHex: '0000FF' },
      ],
    });
    await el.updateComplete;

    const cards = el.shadowRoot.querySelectorAll('printer-card');
    expect(cards.length).to.equal(1);
    expect(cards[0]).to.equal(survivor); // same DOM node, not the removed card's node relabeled
    expect(cards[0].name).to.equal('Printer Two');
  });

  it('passes status/detail/job-line through to the printer-card unchanged', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);

    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'printing',
          detailToken: null, jobLine: 2471, meta: 'USB · /dev/ttyACM0', serverAddress: null,
          colourHex: 'FF8800', removable: false,
        },
      ],
    });
    await el.updateComplete;

    const card = el.shadowRoot.querySelector('printer-card');
    expect(card.status).to.equal('printing');
    expect(card.jobLine).to.equal(2471);
    expect(card.shadowRoot.textContent).to.not.include('Atomic Grey');
    expect(card.shadowRoot.textContent).to.include('line 2471');
  });

  it('the printer-card header dot carries the printer\'s colour, not its status', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);

    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'printing',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: 'FF8800', removable: true },
        { identity: '0003', name: 'RBX03', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: null, removable: true },
      ],
    });
    await el.updateComplete;

    const cards = el.shadowRoot.querySelectorAll('printer-card');
    const swatch = (card) => card.shadowRoot.querySelector('.header .swatch');
    // Same colour, different statuses — the dot tracks colour, not status.
    expect(swatch(cards[0]).style.background).to.equal(swatch(cards[1]).style.background);
    // No colourHex falls back to the same grey token the reel-chip swatch already uses.
    expect(swatch(cards[2]).style.background).to.equal('var(--text-4)');
  });

  it('opening Add Printer starts discovery', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);

    addPrinterButton(el).click();
    await el.updateComplete;

    // getPrintHeads feeds the virtual sub-view's head dropdown
    expect(calls.map((c) => c.command)).to.deep.equal(['getPrintHeads', 'startPrinterDiscovery']);
    expect(el.shadowRoot.querySelector('add-printer-modal').open).to.equal(true);
  });

  it('closing the modal stops discovery', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    addPrinterButton(el).click();
    await el.updateComplete;
    calls = []; // only interested in what happens on close from here

    const modal = el.shadowRoot.querySelector('add-printer-modal');
    modal.dispatchEvent(new CustomEvent('close', { bubbles: true, composed: true }));
    await el.updateComplete;

    expect(calls.map((c) => c.command)).to.deep.equal(['stopPrinterDiscovery']);
    expect(modal.open).to.equal(false);
  });

  it('start then stop then start again works — the whole point of the restart fix', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    const openButton = () => addPrinterButton(el);
    const modal = () => el.shadowRoot.querySelector('add-printer-modal');

    openButton().click();
    await el.updateComplete;
    modal().dispatchEvent(new CustomEvent('close', { bubbles: true, composed: true }));
    await el.updateComplete;

    openButton().click();
    await el.updateComplete;

    expect(calls.map((c) => c.command)).to.deep.equal([
      'getPrintHeads', 'startPrinterDiscovery', 'stopPrinterDiscovery',
      'getPrintHeads', 'startPrinterDiscovery',
    ]);
  });

  it('pairing a Root from the modal calls bridge.pairRoot with the address and PIN', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    addPrinterButton(el).click();
    await el.updateComplete;
    calls = [];

    const modal = el.shadowRoot.querySelector('add-printer-modal');
    modal.dispatchEvent(new CustomEvent('pair-root', {
      detail: { serverAddress: '192.168.1.42', pin: '1234' },
      bubbles: true, composed: true,
    }));
    await el.updateComplete;

    expect(calls).to.deep.equal([
      { command: 'pairRoot', payload: { serverAddress: '192.168.1.42', pin: '1234' } },
    ]);
  });

  it('adding a virtual printer from the modal calls bridge.addVirtualPrinter, then closes the modal', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    addPrinterButton(el).click();
    await el.updateComplete;
    calls = [];

    const modal = el.shadowRoot.querySelector('add-printer-modal');
    modal.dispatchEvent(new CustomEvent('add-virtual-printer', {
      detail: { model: 'RBX10', displayName: 'Test RoboxPRO', head: 'RBX01-DM' },
      bubbles: true, composed: true,
    }));
    await new Promise((resolve) => setTimeout(resolve));
    await el.updateComplete;

    expect(calls).to.deep.equal([
      { command: 'addVirtualPrinter', payload: { model: 'RBX10', displayName: 'Test RoboxPRO', head: 'RBX01-DM' } },
      { command: 'stopPrinterDiscovery', payload: {} },
    ]);
    expect(modal.open).to.equal(false);
  });

  it('clicking a card activates it and calls bridge.setActivePrinter', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
    });
    await el.updateComplete;

    const cards = el.shadowRoot.querySelectorAll('printer-card');
    cards[1].dispatchEvent(new CustomEvent('card-click', { bubbles: true, composed: true }));
    await new Promise((r) => setTimeout(r, 0)); // #setActivePrinter's bridge call is async

    expect(calls).to.deep.equal([{ command: 'setActivePrinter', payload: { identity: '0002' } }]);

    // The push that would really flip `active` isn't simulated by this mock — assert the call
    // shape, not a state change this test doesn't drive.
  });

  it('renders no active card, no project-list, and no Monitor when activePrinterId is null — a ' +
     'real, reachable state, not a startup transient', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
      ],
      activePrinterId: null,
    });
    await el.updateComplete;

    const cards = el.shadowRoot.querySelectorAll('printer-card');
    expect(cards[0].active).to.equal(false);
    expect(cards[0].querySelector('project-list')).to.equal(null);
    expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.equal(null);
    expect(el.shadowRoot.querySelector('prepare-view')).to.not.equal(null);
  });

  it('printer-card renders active for the id named by activePrinterId', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
      activePrinterId: '0002',
    });
    await el.updateComplete;

    const cards = el.shadowRoot.querySelectorAll('printer-card');
    expect(cards[0].active).to.equal(false);
    expect(cards[1].active).to.equal(true);
  });

  it('eject is disabled for a non-removable (USB) printer and enabled otherwise', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
    });
    await el.updateComplete;

    const ejectButtons = [...el.shadowRoot.querySelectorAll('printer-card icon-button[icon="eject"]')];
    expect(ejectButtons[0].disabled).to.equal(true);
    expect(ejectButtons[1].disabled).to.equal(false);
  });

  it('clicking eject calls bridge.removePrinter without also selecting the card', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
    });
    await el.updateComplete;

    el.shadowRoot.querySelector('printer-card icon-button[icon="eject"]').click();
    await new Promise((r) => setTimeout(r, 0));

    expect(calls).to.deep.equal([{ command: 'removePrinter', payload: { identity: '0002' } }]);
  });

  it('a failed eject is surfaced in the panel rather than only logged', async () => {
    installMock({ code: 500, message: 'Entry was removed' });
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
    });
    await el.updateComplete;

    el.shadowRoot.querySelector('printer-card icon-button[icon="eject"]').click();
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;

    expect(el.shadowRoot.textContent).to.include('Entry was removed');
  });

  it('ejecting the last printer removes its card once the push lands', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
      activePrinterId: '0002',
    });
    await el.updateComplete;

    el.shadowRoot.querySelector('printer-card icon-button[icon="eject"]').click();
    await new Promise((r) => setTimeout(r, 0));

    // Real Java pushes one unified patch after an eject reconciles the active selection — see
    // PrinterDiscoveryCoordinator#pushPrinters's reconcileActivePrinter(false) call.
    el.appState.update({ printers: [], activePrinterId: null });
    await el.updateComplete;

    expect(el.shadowRoot.querySelector('printer-card')).to.equal(null);
    expect(el.shadowRoot.querySelector('.empty-printers').textContent).to.include('No printers yet.');
  });

  it('only the active card renders a project-list, populated from the shared state', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
      activePrinterId: '0002',
      projects: [{ path: '/tmp/a.rbxproj', projectName: 'spaceship_base.rbxproj', lastModified: null, state: 'saved' }],
    });
    await el.updateComplete;

    const cards = el.shadowRoot.querySelectorAll('printer-card');
    expect(cards[0].querySelector('project-list')).to.equal(null);
    const list = cards[1].querySelector('project-list');
    expect(list).to.not.equal(null);
    expect(list.projects).to.deep.equal(
      [{ path: '/tmp/a.rbxproj', projectName: 'spaceship_base.rbxproj', lastModified: null, state: 'saved' }]);
  });

  it('a project-close event calls bridge.closeProject with that path', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
      activePrinterId: '0002',
      projects: [{ path: '/tmp/a.rbxproj', projectName: 'spaceship_base.rbxproj', lastModified: null, state: 'saved' }],
    });
    await el.updateComplete;

    const list = el.shadowRoot.querySelector('project-list');
    list.dispatchEvent(new CustomEvent('project-close', {
      detail: { path: '/tmp/a.rbxproj' }, bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));

    expect(calls).to.deep.equal([{ command: 'closeProject', payload: { path: '/tmp/a.rbxproj' } }]);
  });

  it('"Add project" is disabled with no active printer and enabled once one is active', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    expect(addProjectButton(el).disabled).to.be.true;

    el.appState.update({
      printers: [
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
      activePrinterId: '0002',
    });
    await el.updateComplete;

    expect(addProjectButton(el).disabled).to.be.false;
  });

  it('choosing "Create new project" from the Add project modal calls bridge.createProject', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
      activePrinterId: '0002',
    });
    await el.updateComplete;

    addProjectButton(el).click();
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('add-project-modal').open).to.equal(true);

    el.shadowRoot.querySelector('add-project-modal').dispatchEvent(new CustomEvent('project-source-chosen', {
      detail: { mode: 'create' }, bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));

    expect(calls.map((c) => c.command)).to.include('createProject');
    expect(el.shadowRoot.querySelector('add-project-modal').open).to.equal(false);
  });

  describe('Add model', () => {
    const PRINTER = {
      identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
      meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true,
    };
    const PROJECT = { path: '/tmp/a.rbxproj', projectName: 'a', lastModified: null, state: 'saved', active: true };

    function addModelButton(el) {
      return [...el.shadowRoot.querySelectorAll('.actions rbx-button')]
        .find((b) => b.textContent.trim() === 'Add model');
    }

    async function withProject() {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({ printers: [PRINTER], activePrinterId: '0002', projects: [PROJECT] });
      await el.updateComplete;
      return el;
    }

    function choose(el, mode) {
      el.shadowRoot.querySelector('add-model-modal').dispatchEvent(new CustomEvent('model-source-chosen', {
        detail: { mode }, bubbles: true, composed: true,
      }));
    }

    beforeEach(() => { modelLibraries = []; });

    it('is disabled until the active printer has a saved active project', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({ printers: [PRINTER], activePrinterId: '0002', projects: [] });
      await el.updateComplete;
      expect(addModelButton(el).disabled).to.be.true;

      el.appState.update({ projects: [{ ...PROJECT, path: null, state: 'unsaved' }] });
      await el.updateComplete;
      expect(addModelButton(el).disabled).to.be.true;

      el.appState.update({ projects: [PROJECT] });
      await el.updateComplete;
      expect(addModelButton(el).disabled).to.be.false;
    });

    it('opens the source chooser', async () => {
      const el = await withProject();
      addModelButton(el).click();
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('add-model-modal').open).to.equal(true);
    });

    it('"From library" asks the shell to navigate to Library mode and calls no bridge command', async () => {
      const el = await withProject();
      let navigated = null;
      el.addEventListener('navigate', (e) => { navigated = e.detail; });
      addModelButton(el).click();
      await el.updateComplete;

      choose(el, 'library');
      await el.updateComplete;

      expect(navigated).to.deep.equal({ mode: 'library' });
      expect(calls.map((c) => c.command)).to.not.include('addProjectModelFromFile');
      expect(el.shadowRoot.querySelector('add-model-modal').open).to.equal(false);
    });

    it('"From file" adds to the project and, with no writable library, asks nothing more', async () => {
      modelLibraries = [{ id: 'bundled', name: 'Samples', writable: false }];
      const el = await withProject();
      addModelButton(el).click();
      await el.updateComplete;

      choose(el, 'file');
      await new Promise((r) => setTimeout(r, 0));
      await el.updateComplete;

      expect(calls.map((c) => c.command)).to.include('addProjectModelFromFile');
      expect(el.shadowRoot.querySelector('add-model-library-modal').open).to.equal(false);
    });

    it('"From file" asks nothing if the user had moved to another project by the time it was added', async () => {
      modelLibraries = [{ id: 'mine', name: 'My Models', writable: true }];
      addFromFileResult = { fileName: 'part.step' };
      const el = await withProject();
      addModelButton(el).click();
      await el.updateComplete;

      choose(el, 'file');
      await new Promise((r) => setTimeout(r, 0));
      await el.updateComplete;

      expect(calls.map((c) => c.command)).to.include('addProjectModelFromFile');
      expect(el.shadowRoot.querySelector('add-model-library-modal').open).to.equal(false);
    });

    it('"From file" then offers only writable libraries, and confirming imports the model there', async () => {
      modelLibraries = [
        { id: 'bundled', name: 'Samples', writable: false },
        { id: 'mine', name: 'My Models', writable: true },
      ];
      const el = await withProject();
      addModelButton(el).click();
      await el.updateComplete;

      choose(el, 'file');
      await new Promise((r) => setTimeout(r, 0));
      await el.updateComplete;

      const prompt = el.shadowRoot.querySelector('add-model-library-modal');
      expect(prompt.open).to.equal(true);
      expect(prompt.libraries.map((l) => l.id)).to.deep.equal(['mine']);
      expect(prompt.heading).to.contain('part.stl');

      prompt.dispatchEvent(new CustomEvent('library-chosen', {
        detail: { libraryId: 'mine' }, bubbles: true, composed: true,
      }));
      await new Promise((r) => setTimeout(r, 0));

      const imported = calls.find((c) => c.command === 'addProjectModelToLibrary');
      expect(imported.payload).to.deep.equal({ index: 0, libraryId: 'mine' });
    });

    it('a cancelled file chooser is a silent no-op', async () => {
      installMock({ code: 0, message: 'cancelled' });
      const el = await withProject();
      addModelButton(el).click();
      await el.updateComplete;

      choose(el, 'file');
      await new Promise((r) => setTimeout(r, 0));
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('.action-error')).to.not.exist;
    });

    it('shows a rejected add inline', async () => {
      installMock({ code: 400, message: 'Cannot read part.stl' });
      const el = await withProject();
      addModelButton(el).click();
      await el.updateComplete;

      choose(el, 'file');
      await new Promise((r) => setTimeout(r, 0));
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('.action-error').textContent).to.contain('Cannot read part.stl');
    });
  });

  it('a cancelled Add project dialog is a silent no-op', async () => {
    installMock({ code: 0, message: 'cancelled' });
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
      activePrinterId: '0002',
    });
    await el.updateComplete;

    addProjectButton(el).click();
    await el.updateComplete;
    el.shadowRoot.querySelector('add-project-modal').dispatchEvent(new CustomEvent('project-source-chosen', {
      detail: { mode: 'create' }, bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;

    expect(el._panelError).to.equal('');
    expect(el.shadowRoot.querySelector('.panel-error')).to.not.exist;
  });

  it('a failed Add project (not cancelled) surfaces its message in the panel', async () => {
    installMock({ code: 404, message: 'No printer selected' });
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
      activePrinterId: '0002',
    });
    await el.updateComplete;

    addProjectButton(el).click();
    await el.updateComplete;
    el.shadowRoot.querySelector('add-project-modal').dispatchEvent(new CustomEvent('project-source-chosen', {
      detail: { mode: 'open' }, bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;

    expect(el.shadowRoot.textContent).to.include('No printer selected');
  });

  it('asks which printer to use, then reopens the same file on the chosen one', async () => {
    const choice = { path: '/p/vase.rbxproj', projectName: 'Vase', modelId: 'RBX10', modelName: 'RoboxPRO',
      currentPrinter: null, matchingPrinters: [], canCreateVirtual: true };
    const previous = window.javaCall;
    window.javaCall = (req) => {
      const { command, target } = JSON.parse(req.request);
      if (command !== 'openProject') { previous(req); return; }
      calls.push({ command, payload: JSON.parse(req.request) });
      req.onSuccess(JSON.stringify(target ? {} : { printerChoice: choice }));
    };
    calls.length = 0;
    const el = await fixture(html`<workspace-mode></workspace-mode>`);

    el.shadowRoot.querySelector('add-project-modal').dispatchEvent(new CustomEvent('project-source-chosen', {
      detail: { mode: 'open' }, bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;
    const modal = el.shadowRoot.querySelector('printer-choice-modal');
    expect(modal.choice).to.deep.equal(choice);

    modal.dispatchEvent(new CustomEvent('printer-choice-chosen', {
      detail: { path: choice.path, target: { kind: 'virtual' } }, bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;

    const opens = calls.filter((c) => c.command === 'openProject');
    expect(opens[1].payload.path).to.equal(choice.path);
    expect(opens[1].payload.target).to.deep.equal({ kind: 'virtual' });
    expect(modal.choice).to.equal(null);
    window.javaCall = previous;
  });

  describe('no-projects overlay', () => {
    const PRINTER = { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
      meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true };

    it('is requested only for an active printer with no open projects', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      expect(el.shadowRoot.querySelector('prepare-view').noProjects).to.equal(false); // no printer

      el.appState.update({ printers: [PRINTER], activePrinterId: '0002', projects: [] });
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('prepare-view').noProjects).to.equal(true);

      el.appState.update({
        projects: [{ path: '/p/a.rbxproj', projectName: 'a', state: 'saved', active: true }],
      });
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('prepare-view').noProjects).to.equal(false);
    });

    it('disables the Prepare and Preview tabs, and shows Prepare, while there is no project', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({ printers: [PRINTER], activePrinterId: '0002', projects: [{ path: '/p/a.rbxproj', projectName: 'a', state: 'saved', active: true }] });
      await el.updateComplete;
      const tabs = () => el.shadowRoot.querySelector('.tabs-bar rbx-tabs');
      expect(tabs().items.map((t) => !!t.disabled)).to.deep.equal([false, false]);

      tabs().dispatchEvent(new CustomEvent('tab-change', {
        detail: { id: 'preview' }, bubbles: true, composed: true,
      }));
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('preview-view')).to.not.equal(null);

      el.appState.update({ projects: [] }); // last project closed while on Preview
      await el.updateComplete;
      expect(tabs().items.map((t) => !!t.disabled)).to.deep.equal([true, true]);
      expect(tabs().value).to.equal('prepare');
      expect(el.shadowRoot.querySelector('preview-view')).to.equal(null);
    });

    it('"Create new project" runs the same bridge call as the Add project chooser', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({ printers: [PRINTER], activePrinterId: '0002', projects: [] });
      await el.updateComplete;

      const prepare = el.shadowRoot.querySelector('prepare-view');
      await prepare.updateComplete;
      prepare.shadowRoot.querySelector('rbx-button[variant="primary"]').click();
      await new Promise((r) => setTimeout(r, 0));

      expect(calls.map((c) => c.command)).to.include('createProject');
    });

    it('"Open existing project" runs the same bridge call as the Add project chooser', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({ printers: [PRINTER], activePrinterId: '0002', projects: [] });
      await el.updateComplete;

      const prepare = el.shadowRoot.querySelector('prepare-view');
      await prepare.updateComplete;
      prepare.shadowRoot.querySelector('rbx-button[variant="outlined"]').click();
      await new Promise((r) => setTimeout(r, 0));

      expect(calls.map((c) => c.command)).to.include('openProject');
    });

    it('a failed create from the overlay surfaces its message in the panel', async () => {
      installMock({ code: 404, message: 'No printer selected' });
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({ printers: [PRINTER], activePrinterId: '0002', projects: [] });
      await el.updateComplete;

      const prepare = el.shadowRoot.querySelector('prepare-view');
      await prepare.updateComplete;
      prepare.shadowRoot.querySelector('rbx-button[variant="primary"]').click();
      await new Promise((r) => setTimeout(r, 0));
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('.panel-error').textContent).to.contain('No printer selected');
    });
  });

  it('clicking Monitor activates the printer and opens monitor-idle-mode', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
      ],
    });
    await el.updateComplete;

    expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.equal(null);

    el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
    await new Promise((r) => setTimeout(r, 0)); // #setActivePrinter's bridge call is async
    expect(calls.map((c) => c.command)).to.include('setActivePrinter');

    // The mock doesn't simulate the push that would really flip activePrinterId — same convention
    // as the 'clicking a card activates it' test above; simulate it explicitly.
    el.appState.update({ activePrinterId: '0001' });
    await el.updateComplete;

    const monitor = el.shadowRoot.querySelector('monitor-idle-mode');
    expect(monitor).to.not.equal(null);
    expect(monitor.printer.identity).to.equal('0001');
    expect(el.shadowRoot.querySelector('prepare-view')).to.equal(null);
  });

  it('disables Monitor for a virtual printer — there is nothing to monitor', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: 'VP1', name: 'Bench', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '6B7280', removable: true },
      ],
    });
    await el.updateComplete;

    const monitor = el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]');
    expect(monitor.disabled).to.equal(true);
    expect(monitor.label).to.equal('Bench is virtual — nothing to monitor');
  });

  it('remembers each printer\'s view: switching back restores Monitor, a fresh printer starts on its project view', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
        { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
          meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
      ],
    });
    await el.updateComplete;

    el.shadowRoot.querySelectorAll('printer-card icon-button[icon="activity"]')[0].click();
    await new Promise((r) => setTimeout(r, 0));
    el.appState.update({ activePrinterId: '0001' }); // simulate the push a real setActivePrinter causes
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('monitor-idle-mode').printer.identity).to.equal('0001');

    el.appState.update({ activePrinterId: '0002' }); // select a different card
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.equal(null);

    el.appState.update({ activePrinterId: '0001' }); // back to the printer that was on Monitor
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('monitor-idle-mode').printer.identity).to.equal('0001');
  });

  it('renders Prepare/Preview tabs, defaulting to Prepare, and switches on tab-change', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    await el.updateComplete;

    const tabs = el.shadowRoot.querySelector('.tabs-bar rbx-tabs');
    expect(tabs.items.map((t) => t.id)).to.deep.equal(['prepare', 'preview']);
    expect(tabs.value).to.equal('prepare');
    expect(el.shadowRoot.querySelector('prepare-view')).to.not.equal(null);

    tabs.dispatchEvent(new CustomEvent('tab-change', {
      detail: { id: 'preview' }, bubbles: true, composed: true,
    }));
    await el.updateComplete;

    expect(el.shadowRoot.querySelector('prepare-view')).to.equal(null);
    expect(el.shadowRoot.querySelector('preview-view')).to.not.equal(null);
  });

  it('collapses the tab bar to a single Status tab while Monitor is open on a printer without a ' +
     'camera, and names the active printer in the info bar', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
      ],
    });
    await el.updateComplete;

    el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
    await new Promise((r) => setTimeout(r, 0));
    el.appState.update({ activePrinterId: '0001' });
    await el.updateComplete;

    const tabs = el.shadowRoot.querySelector('.tabs-bar rbx-tabs');
    expect(tabs.items).to.deep.equal([{ id: 'monitor', label: 'Status' }]);
    expect(el.shadowRoot.querySelector('.info').textContent).to.include('RBX01');
  });

  describe('Camera tab', () => {
    const CAMERA_PRINTER = { identity: '0001', name: 'RBX01', connectionType: 'NETWORK', status: 'idle',
      meta: 'Network · 192.168.1.5', serverAddress: '192.168.1.5', colourHex: 'FF8800', removable: true,
      hasCamera: true };
    const NO_CAMERA_PRINTER = { ...CAMERA_PRINTER, hasCamera: false };

    /** Opens Monitor for the single printer in `printer`. */
    async function openMonitor(printer) {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({ printers: [printer] });
      await el.updateComplete;
      el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
      await new Promise((r) => setTimeout(r, 0));
      el.appState.update({ activePrinterId: '0001' });
      await el.updateComplete;
      return el;
    }

    const selectTab = async (el, id) => {
      el.shadowRoot.querySelector('.tabs-bar rbx-tabs').dispatchEvent(new CustomEvent('tab-change', {
        detail: { id }, bubbles: true, composed: true,
      }));
      await el.updateComplete;
    };

    it('is hidden when the printer has no camera', async () => {
      const el = await openMonitor(NO_CAMERA_PRINTER);

      expect(el.shadowRoot.querySelector('.tabs-bar rbx-tabs').items).to.deep.equal(
        [{ id: 'monitor', label: 'Status' }]);
    });

    it('is offered beside Status when the printer has a camera, and shows nothing of it until chosen', async () => {
      const el = await openMonitor(CAMERA_PRINTER);

      expect(el.shadowRoot.querySelector('.tabs-bar rbx-tabs').items).to.deep.equal(
        [{ id: 'monitor', label: 'Status' }, { id: 'camera', label: 'Camera' }]);
      expect(el.shadowRoot.querySelector('printer-camera-view')).to.equal(null);
      expect(calls.some((c) => c.command === 'startCameraFeed')).to.equal(false);
    });

    it('choosing it shows the camera in the Monitor and starts the feed; choosing Status stops it', async () => {
      const el = await openMonitor(CAMERA_PRINTER);

      await selectTab(el, 'camera');
      await new Promise((r) => setTimeout(r, 0));

      expect(el.shadowRoot.querySelector('.tabs-bar rbx-tabs').value).to.equal('camera');
      const monitor = el.shadowRoot.querySelector('monitor-idle-mode');
      expect(monitor.shadowRoot.querySelector('printer-camera-view')).to.not.equal(null);
      expect(calls.filter((c) => c.command === 'startCameraFeed')).to.have.length(1);
      // The side panel (and so the detail push behind it) stays: only the centre changes.
      expect(monitor.shadowRoot.querySelector('.side-panel')).to.not.equal(null);

      await selectTab(el, 'monitor');
      await new Promise((r) => setTimeout(r, 0));

      expect(el.shadowRoot.querySelector('monitor-idle-mode').shadowRoot.querySelector('printer-camera-view'))
        .to.equal(null);
      expect(calls.filter((c) => c.command === 'stopCameraFeed')).to.have.length(1);
    });

    it('does not disturb Prepare/Preview: a Monitor tab change never writes the project view', async () => {
      const el = await openMonitor(CAMERA_PRINTER);
      await selectTab(el, 'camera');

      // Close Monitor again; the project views are exactly where they were.
      el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('.tabs-bar rbx-tabs').value).to.equal('prepare');
    });

    it('closing Monitor stops the feed', async () => {
      const el = await openMonitor(CAMERA_PRINTER);
      await selectTab(el, 'camera');
      await new Promise((r) => setTimeout(r, 0));
      calls = [];

      el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
      await new Promise((r) => setTimeout(r, 0));
      await el.updateComplete;

      expect(calls.filter((c) => c.command === 'stopCameraFeed')).to.have.length(1);
    });

    it('a camera that goes away falls back to Status and stops the feed, and comes back with the camera', async () => {
      const el = await openMonitor(CAMERA_PRINTER);
      await selectTab(el, 'camera');
      await new Promise((r) => setTimeout(r, 0));
      calls = [];

      el.appState.update({ printers: [NO_CAMERA_PRINTER] });
      await el.updateComplete;
      await new Promise((r) => setTimeout(r, 0));

      expect(el.shadowRoot.querySelector('.tabs-bar rbx-tabs').value).to.equal('monitor');
      expect(el.shadowRoot.querySelector('monitor-idle-mode').shadowRoot.querySelector('printer-camera-view'))
        .to.equal(null);
      expect(calls.filter((c) => c.command === 'stopCameraFeed')).to.have.length(1);

      el.appState.update({ printers: [CAMERA_PRINTER] });
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('.tabs-bar rbx-tabs').value).to.equal('camera');
    });
  });

  it('the info bar names the active project, or "—" when none is active', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('.info').textContent.trim()).to.equal('—');

    el.appState.update({
      projects: [
        { path: '/tmp/a.rbxproj', projectName: 'cable_clip', lastModified: null, state: 'saved', active: false },
        { path: '/tmp/b.rbxproj', projectName: 'spaceship_base.rbxproj', lastModified: null, state: 'saved', active: true },
      ],
    });
    await el.updateComplete;

    expect(el.shadowRoot.querySelector('.info').textContent).to.include('spaceship_base.rbxproj');
    expect(el.shadowRoot.querySelector('.info').textContent).to.not.include('cable_clip');
  });

  it('selecting a project restores that project\'s remembered tab and closes Monitor', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
      ],
      activePrinterId: '0001',
      projects: [
        { path: '/tmp/a.rbxproj', projectName: 'a', lastModified: null, state: 'saved', active: true },
        { path: '/tmp/b.rbxproj', projectName: 'b', lastModified: null, state: 'saved', active: false },
      ],
    });
    await el.updateComplete;

    // Switch project a to Preview, then select project b (defaults to Prepare — never visited).
    el.shadowRoot.querySelector('.tabs-bar rbx-tabs').dispatchEvent(new CustomEvent('tab-change', {
      detail: { id: 'preview' }, bubbles: true, composed: true,
    }));
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('prepare-view')).to.equal(null);

    el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.not.equal(null);

    calls = [];
    const list = el.shadowRoot.querySelector('project-list');
    list.dispatchEvent(new CustomEvent('project-select', {
      detail: { path: '/tmp/b.rbxproj' }, bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;

    // Closing Monitor (a side effect of selecting a project) also stops its detail push, so
    // check for setActiveProject rather than asserting the whole call list.
    expect(calls).to.deep.include({ command: 'setActiveProject', payload: { path: '/tmp/b.rbxproj' } });
    expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.equal(null);
    expect(el.shadowRoot.querySelector('prepare-view')).to.not.equal(null);

    // Re-selecting project a restores its remembered Preview tab.
    list.dispatchEvent(new CustomEvent('project-select', {
      detail: { path: '/tmp/a.rbxproj' }, bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('prepare-view')).to.equal(null);
  });

  it('clicking Monitor again for the already-open, already-active printer returns to Prepare', async () => {
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el.appState.update({
      printers: [
        { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
          meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
      ],
    });
    await el.updateComplete;

    el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
    await new Promise((r) => setTimeout(r, 0));
    el.appState.update({ activePrinterId: '0001' });
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.not.equal(null);

    el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
    await el.updateComplete;

    expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.equal(null);
    expect(el.shadowRoot.querySelector('prepare-view')).to.not.equal(null);
  });

  it('a failed write surfaces its error in the modal without closing it', async () => {
    installMock({ code: 404, message: 'Unknown Root: 10.0.0.9' });
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el._addPrinterOpen = true;
    await el.updateComplete;

    const modal = el.shadowRoot.querySelector('add-printer-modal');
    modal.dispatchEvent(new CustomEvent('pair-root', {
      detail: { serverAddress: '10.0.0.9', pin: '0000' },
      bubbles: true, composed: true,
    }));
    // #addPrinterAction is async — dispatchEvent() returning doesn't mean its catch block has run yet.
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;

    expect(modal.open).to.equal(true);
    expect(modal.errorMessage).to.equal('Unknown Root: 10.0.0.9');
  });

  it('a failed probe-root surfaces its error in the modal without closing it', async () => {
    installMock({ code: 404, message: 'No Root at that address' });
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el._addPrinterOpen = true;
    await el.updateComplete;

    const modal = el.shadowRoot.querySelector('add-printer-modal');
    modal.dispatchEvent(new CustomEvent('probe-root', {
      detail: { address: '10.0.0.9' },
      bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;

    expect(modal.open).to.equal(true);
    expect(modal.errorMessage).to.equal('No Root at that address');
  });

  it('a failed add-network-printer surfaces its error in the modal without closing it', async () => {
    installMock({ code: 404, message: 'Unknown printer' });
    const el = await fixture(html`<workspace-mode></workspace-mode>`);
    el._addPrinterOpen = true;
    await el.updateComplete;

    const modal = el.shadowRoot.querySelector('add-printer-modal');
    modal.dispatchEvent(new CustomEvent('add-network-printer', {
      detail: { printerId: 'printer-1', serverAddress: '10.0.0.9' },
      bubbles: true, composed: true,
    }));
    await new Promise((r) => setTimeout(r, 0));
    await el.updateComplete;

    expect(modal.open).to.equal(true);
    expect(modal.errorMessage).to.equal('Unknown printer');
  });

  describe('Arrange', () => {
    const PRINTER = {
      identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
      meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true,
      reels: [{ reel: 0, present: true }, { reel: 1, present: false }],
    };
    const PROJECT = { id: 'p1', path: '/tmp/a.rbxproj', projectName: 'a', lastModified: null, state: 'saved', active: true };
    const MODELS = [{ index: 0, name: 'part' }, { index: 1, name: 'other' }];

    const arrangeButton = (el) => [...el.shadowRoot.querySelectorAll('.actions rbx-button')]
      .find((b) => b.textContent.trim() === 'Arrange');
    const settle = () => new Promise((r) => setTimeout(r, 0));

    async function ready(patch = {}) {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({
        printers: [PRINTER], activePrinterId: '0002', projects: [PROJECT], projectModels: MODELS, slices: {}, ...patch,
      });
      await el.updateComplete;
      return el;
    }

    beforeEach(() => { arrangeResult = { placed: 2, unplaced: [] }; });

    it('is enabled for a saved project with models, and says why it is not otherwise', async () => {
      let el = await ready();
      expect(arrangeButton(el).disabled).to.be.false;
      expect(arrangeButton(el).title).to.contain('Pack the models');

      el = await ready({ projectModels: [] });
      expect(arrangeButton(el).disabled).to.be.true;
      expect(arrangeButton(el).title).to.contain('Add a model');

      el = await ready({ projects: [{ ...PROJECT, path: null, state: 'unsaved' }] });
      expect(arrangeButton(el).disabled).to.be.true;
      expect(arrangeButton(el).title).to.contain('saved project');

      el = await ready({ slices: { p1: { phase: 'SLICE', progress: 0.5 } } });
      expect(arrangeButton(el).disabled).to.be.true;
      expect(arrangeButton(el).title).to.contain('being sliced');
    });

    it('calls arrangeProject once, however fast it is clicked, and shows nothing when everything fits', async () => {
      let release;
      arrangeResult = () => new Promise((r) => { release = () => r({ placed: 2, unplaced: [] }); });
      const el = await ready();
      calls.length = 0;

      arrangeButton(el).click();
      await el.updateComplete;
      expect(arrangeButton(el).disabled, 'busy while the host works').to.be.true;
      arrangeButton(el).click();
      release();
      await settle();
      await el.updateComplete;

      expect(calls.filter((c) => c.command === 'arrangeProject')).to.have.length(1);
      expect(el.shadowRoot.querySelector('.action-error')).to.equal(null);
      expect(arrangeButton(el).disabled).to.be.false;
    });

    it('names what did not fit, and the rest are still arranged', async () => {
      arrangeResult = { placed: 1, unplaced: ['huge', 'wide'] };
      const el = await ready();

      arrangeButton(el).click();
      await settle();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('.action-error').textContent)
        .to.contain("2 models didn't fit on the build plate: huge, wide");
    });

    it('says "1 model" for a single misfit', async () => {
      arrangeResult = { placed: 1, unplaced: ['huge'] };
      const el = await ready();

      arrangeButton(el).click();
      await settle();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('.action-error').textContent).to.contain("1 model didn't fit");
    });

    it('shows a refusal in the error slot, and clears it on the next try', async () => {
      arrangeResult = () => Promise.reject(new Error('No build volume is known for this printer'));
      const el = await ready();

      arrangeButton(el).click();
      await settle();
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('.action-error').textContent).to.contain('No build volume');

      arrangeResult = { placed: 2, unplaced: [] };
      arrangeButton(el).click();
      await settle();
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('.action-error')).to.equal(null);
    });
  });

  describe('Slice', () => {
    const PRINTER = {
      identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
      meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true,
      reels: [{ reel: 0, present: true }, { reel: 1, present: false }],
    };
    const PROJECT = { id: 'p1', path: '/tmp/a.rbxproj', projectName: 'a', lastModified: null, state: 'saved', active: true };
    const MODEL = { index: 0, name: 'part' };
    const PROFILES = { headType: 'RBXDV-S1', selectedId: 'normal', options: [{ id: 'normal', name: 'Normal' }], unavailable: null };

    function sliceButton(el) {
      return [...el.shadowRoot.querySelectorAll('.actions rbx-button')]
        .find((b) => b.textContent.trim() === 'Slice');
    }

    async function ready(patch = {}) {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({
        printers: [PRINTER], activePrinterId: '0002', projects: [PROJECT],
        projectModels: [MODEL], printProfiles: PROFILES, ...patch,
      });
      await el.updateComplete;
      return el;
    }

    const settle = () => new Promise((r) => setTimeout(r, 0));

    beforeEach(() => { sliceResult = { status: 'SUCCEEDED', message: 'ok' }; });

    it('is disabled, with the reason as its title, until the project is saved, has a model and a usable profile', async () => {
      let el = await ready({ projectModels: [] });
      expect(sliceButton(el).disabled).to.be.true;
      expect(sliceButton(el).title).to.contain('Add a model');

      el = await ready({ printProfiles: { ...PROFILES, unavailable: 'noHead' } });
      expect(sliceButton(el).disabled).to.be.true;

      el = await ready({ projects: [{ ...PROJECT, path: null, state: 'unsaved' }] });
      expect(sliceButton(el).disabled).to.be.true;

      el = await ready({ printers: [{ ...PRINTER, reels: [{ reel: 0, present: false }, { reel: 1, present: false }] }] });
      expect(sliceButton(el).disabled).to.be.true;
      expect(sliceButton(el).title).to.contain('Load a material');

      el = await ready();
      expect(sliceButton(el).disabled).to.be.false;
    });

    it('opens the progress modal and calls sliceProject', async () => {
      let release;
      sliceResult = () => new Promise((r) => { release = () => r({ status: 'SUCCEEDED', message: 'ok' }); });
      const el = await ready();

      sliceButton(el).click();
      await el.updateComplete;

      expect(calls.map((c) => c.command)).to.include('sliceProject');
      expect(el.shadowRoot.querySelector('slice-progress-modal').open).to.equal(true);
      release();
      await settle();
    });

    it('on success closes the modal and switches to the Preview tab', async () => {
      const el = await ready();
      sliceButton(el).click();
      await settle();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('slice-progress-modal').open).to.equal(false);
      expect(el.shadowRoot.querySelector('rbx-tabs').value).to.equal('preview');
    });

    it('hands the Preview tab the active project\'s slice status', async () => {
      const el = await ready({ sliceStatus: { slicedAt: 'one', stale: true } });
      el.shadowRoot.querySelector('rbx-tabs').dispatchEvent(new CustomEvent('tab-change', {
        detail: { id: 'preview' }, bubbles: true, composed: true,
      }));
      await el.updateComplete;

      const preview = el.shadowRoot.querySelector('preview-view');
      expect(preview.sliceStatus).to.deep.equal({ slicedAt: 'one', stale: true });
      expect(preview.sliceBlockedReason).to.equal('');
      await settle();
      expect(calls.map((c) => c.command)).to.include('getSlicePreview');
    });

    it('slices from the Preview tab\'s own Slice button, and tells it why it can\'t when it can\'t', async () => {
      const el = await ready({ projectModels: [] });
      el.shadowRoot.querySelector('rbx-tabs').dispatchEvent(new CustomEvent('tab-change', {
        detail: { id: 'preview' }, bubbles: true, composed: true,
      }));
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('preview-view').sliceBlockedReason).to.contain('Add a model');

      el.appState.update({ projectModels: [MODEL] });
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('preview-view').sliceBlockedReason).to.equal('');

      el.shadowRoot.querySelector('preview-view').dispatchEvent(new CustomEvent('slice-request', { bubbles: true, composed: true }));
      await settle();
      expect(calls.map((c) => c.command)).to.include('sliceProject');
    });

    it('an up-to-date slice (NOT_STALE) also goes to Preview', async () => {
      sliceResult = { status: 'NOT_STALE', message: 'cached slice is already up to date' };
      const el = await ready();
      sliceButton(el).click();
      await settle();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('rbx-tabs').value).to.equal('preview');
    });

    it('a cancelled slice closes the modal and stays on Prepare', async () => {
      sliceResult = { status: 'CANCELLED', message: 'cancelled during SLICE' };
      const el = await ready();
      sliceButton(el).click();
      await settle();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('slice-progress-modal').open).to.equal(false);
      expect(el.shadowRoot.querySelector('rbx-tabs').value).to.equal('prepare');
    });

    it('a failed slice keeps the modal open with the message and stays on Prepare', async () => {
      sliceResult = { status: 'FAILED', message: 'CuraEngine is not available' };
      const el = await ready();
      sliceButton(el).click();
      await settle();
      await el.updateComplete;

      const modal = el.shadowRoot.querySelector('slice-progress-modal');
      expect(modal.open).to.equal(true);
      expect(modal.error).to.equal('CuraEngine is not available');
      expect(el.shadowRoot.querySelector('rbx-tabs').value).to.equal('prepare');

      modal.dispatchEvent(new CustomEvent('close', { bubbles: true, composed: true }));
      await el.updateComplete;
      expect(modal.open).to.equal(false);
    });

    it('names the project in sliceProject and cancelSlice', async () => {
      let release;
      sliceResult = () => new Promise((r) => { release = () => r({ status: 'CANCELLED', message: 'c' }); });
      const el = await ready();
      sliceButton(el).click();
      await el.updateComplete;
      el.shadowRoot.querySelector('slice-progress-modal')
        .dispatchEvent(new CustomEvent('cancel', { bubbles: true, composed: true }));
      await settle();

      expect(calls.find((c) => c.command === 'sliceProject').payload).to.deep.equal({ projectId: 'p1' });
      expect(calls.find((c) => c.command === 'cancelSlice').payload).to.deep.equal({ projectId: 'p1' });
      release();
      await settle();
    });

    it('shows the pushed progress of the active project only, and follows the user between projects', async () => {
      let release;
      sliceResult = () => new Promise((r) => { release = () => r({ status: 'SUCCEEDED', message: 'ok' }); });
      const el = await ready();
      const other = { ...PROJECT, id: 'p2', path: '/tmp/b.rbxproj', projectName: 'b', active: false };
      el.appState.update({ projects: [PROJECT, other] });
      sliceButton(el).click();
      await el.updateComplete;
      el.appState.update({ slices: { p1: { phase: 'SLICE', progress: 0.3 }, p2: { phase: 'SLICE', progress: 0.9 } } });
      await el.updateComplete;

      const modal = () => el.shadowRoot.querySelector('slice-progress-modal');
      expect(modal().open).to.equal(true);
      expect(modal().progress).to.deep.equal({ phase: 'SLICE', progress: 0.3 });

      // Another project is active: it is not the one slicing here, so it is editable with no dialog.
      el.appState.update({ projects: [{ ...PROJECT, active: false }, { ...other, active: true }], slices: { p1: { phase: 'SLICE', progress: 0.5 } } });
      await el.updateComplete;
      expect(modal().open).to.equal(false);
      expect(el.shadowRoot.querySelector('prepare-view').slicing).to.equal(false);

      // Back on the slicing project: the dialog is there again, with its current progress, still running.
      el.appState.update({ projects: [PROJECT, other] });
      await el.updateComplete;
      expect(modal().open).to.equal(true);
      expect(modal().progress).to.deep.equal({ phase: 'SLICE', progress: 0.5 });
      expect(calls.map((c) => c.command)).to.not.include('cancelSlice');

      release();
      await settle();
    });

    it('puts the dialog over the content area only, never over the printers panel', async () => {
      const el = await ready({ slices: { p1: { phase: 'SLICE', progress: 0.5 } } });

      const modal = el.shadowRoot.querySelector('slice-progress-modal');
      expect(modal.open).to.equal(true);
      expect(modal.parentElement.classList.contains('content')).to.equal(true);
      expect(el.shadowRoot.querySelector('.content').contains(el.shadowRoot.querySelector('prepare-view'))).to.equal(true);
    });

    it('shows the dialog over Preview too, with Preview and Send disabled while the project is sliced', async () => {
      const el = await ready({
        slices: { p1: { phase: 'SLICE', progress: 0.5 } },
        sliceStatus: { slicedAt: 'one', stale: false },
        printers: [{ ...PRINTER, connectionType: 'USB' }],
      });
      el.shadowRoot.querySelector('rbx-tabs').dispatchEvent(new CustomEvent('tab-change', {
        detail: { id: 'preview' }, bubbles: true, composed: true,
      }));
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('preview-view').slicing).to.equal(true);
      expect(el.shadowRoot.querySelector('slice-progress-modal').open).to.equal(true);
      const send = [...el.shadowRoot.querySelectorAll('.actions rbx-button')]
        .find((b) => b.textContent.includes('Send to'));
      expect(send.disabled).to.be.true;
      expect(send.title).to.contain('being sliced');
    });

    it('does not show the dialog over Monitor', async () => {
      // Monitor's header action is disabled for a virtual printer, so slice on a USB one.
      const el = await ready({
        printers: [{ ...PRINTER, connectionType: 'USB', meta: 'USB · /dev/ttyACM0' }],
        slices: { p1: { phase: 'SLICE', progress: 0.5 } },
      });
      expect(el.shadowRoot.querySelector('slice-progress-modal').open).to.equal(true);

      el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.not.equal(null);
      expect(el.shadowRoot.querySelector('slice-progress-modal')).to.equal(null);
    });

    it('dims Prepare and disables Slice and Add model for a project that is being sliced', async () => {
      const el = await ready({ slices: { p1: { phase: 'SLICE', progress: 0.5 } } });

      expect(el.shadowRoot.querySelector('prepare-view').slicing).to.equal(true);
      expect(sliceButton(el).disabled).to.be.true;
      expect(sliceButton(el).title).to.contain('already being sliced');
      const add = [...el.shadowRoot.querySelectorAll('.actions rbx-button')]
        .find((b) => b.textContent.includes('Add model'));
      expect(add.disabled).to.be.true;
    });

    it('does not dim Prepare for a project that is not the one slicing', async () => {
      const el = await ready({ slices: { p2: { phase: 'SLICE', progress: 0.5 } } });

      expect(el.shadowRoot.querySelector('prepare-view').slicing).to.equal(false);
      expect(sliceButton(el).disabled).to.be.false;
    });

    it('a slice that ends after the user switched projects does not yank them to Preview', async () => {
      let release;
      sliceResult = () => new Promise((r) => { release = () => r({ status: 'SUCCEEDED', message: 'ok' }); });
      const el = await ready();
      sliceButton(el).click();
      await el.updateComplete;

      el.appState.update({ projects: [{ ...PROJECT, active: false }, { ...PROJECT, id: 'p2', path: '/tmp/b.rbxproj', active: true }] });
      release();
      await settle();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('rbx-tabs').value).to.equal('prepare');
    });

    it('the modal\'s Cancel calls cancelSlice', async () => {
      let release;
      sliceResult = () => new Promise((r) => { release = () => r({ status: 'CANCELLED', message: 'c' }); });
      const el = await ready();
      sliceButton(el).click();
      await el.updateComplete;

      el.shadowRoot.querySelector('slice-progress-modal')
        .dispatchEvent(new CustomEvent('cancel', { bubbles: true, composed: true }));
      await settle();

      expect(calls.map((c) => c.command)).to.include('cancelSlice');
      release();
      await settle();
    });
  });

  describe('collapsed rail', () => {

    it('renders one status button per printer, named with printer and status', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({
        printers: [
          { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'printing',
            meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
        ],
      });
      await el.updateComplete;
      collapse(el);
      await el.updateComplete;

      const items = el.shadowRoot.querySelectorAll('.rail-item');
      expect(items.length).to.equal(1);
      expect(items[0].getAttribute('aria-label')).to.equal('RBX01 · Printing');
      expect(items[0].getAttribute('title')).to.equal('RBX01 · Printing');
    });

    it('carries a printer\'s colourHex as the rail icon\'s colour, and leaves it unset without one', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({
        printers: [
          { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
            meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
          { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
            meta: 'Virtual', serverAddress: null, colourHex: null, removable: true },
        ],
      });
      await el.updateComplete;
      collapse(el);
      await el.updateComplete;

      const icons = el.shadowRoot.querySelectorAll('.rail-item rbx-icon');
      expect(icons[0].style.color).to.equal('rgb(255, 136, 0)');
      expect(icons[1].style.color).to.equal('');
    });

    it('clicking a non-active printer activates it without opening the status page', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({
        printers: [
          { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
            meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
          { identity: '0002', name: 'RBX02', connectionType: 'VIRTUAL', status: 'idle',
            meta: 'Virtual', serverAddress: null, colourHex: '888780', removable: true },
        ],
        activePrinterId: '0001',
      });
      await el.updateComplete;
      collapse(el);
      await el.updateComplete;

      el.shadowRoot.querySelectorAll('.rail-item')[1].click();
      await new Promise((r) => setTimeout(r, 0));
      await el.updateComplete;

      expect(calls).to.deep.equal([{ command: 'setActivePrinter', payload: { identity: '0002' } }]);
      expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.equal(null);
    });

    it('clicking the active printer toggles the status page, and clicking it again returns to the project view', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({
        printers: [
          { identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle',
            meta: 'USB · /dev/ttyACM0', serverAddress: null, colourHex: 'FF8800', removable: false },
        ],
        activePrinterId: '0001',
      });
      await el.updateComplete;
      collapse(el);
      await el.updateComplete;

      const item = () => el.shadowRoot.querySelector('.rail-item');
      item().click();
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.not.equal(null);
      expect(el.shadowRoot.querySelector('prepare-view')).to.equal(null);

      item().click();
      await el.updateComplete;
      expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.equal(null);
      expect(el.shadowRoot.querySelector('prepare-view')).to.not.equal(null);
    });

    it('exposes the two footer actions by accessible name, and keeps Add project disabled with no active printer', async () => {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      collapse(el);
      await el.updateComplete;

      const addProject = el.shadowRoot.querySelector('.rail-footer icon-button[icon="folder"]');
      const addPrinter = el.shadowRoot.querySelector('.rail-footer icon-button[icon="printer"]');
      expect(addProject.label).to.equal('Select a printer first — projects belong to a printer');
      expect(addProject.disabled).to.equal(true);
      expect(addPrinter.label).to.equal('Add printer');
      expect(addPrinter.disabled).to.equal(false);
    });

  });


  describe('Sending to a printer', () => {
    const USB = {
      identity: '0001', name: 'RBX01', connectionType: 'USB', status: 'idle', detailToken: null,
      jobLine: 0, meta: 'USB', serverAddress: null, colourHex: 'FF8800', removable: false,
    };
    const PROJECT = { id: 'p1', path: '/tmp/a.rbxproj', projectName: 'a', lastModified: null, state: 'saved', active: true };
    const FRESH = { slicedAt: 't1', stale: false };

    const settle = () => new Promise((r) => setTimeout(r, 0));

    function sendButton(el) {
      return [...el.shadowRoot.querySelectorAll('.actions rbx-button')]
        .find((b) => b.textContent.trim().startsWith('Send to'));
    }

    function controlButton(el, label) {
      return [...el.shadowRoot.querySelectorAll('.actions rbx-button')]
        .find((b) => b.textContent.trim() === label);
    }

    /** A workspace on its Preview tab, with `patch` applied over a sliced project on an idle USB printer. */
    async function onPreview(patch = {}) {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({
        printers: [USB], activePrinterId: '0001', projects: [PROJECT], sliceStatus: FRESH,
        projectModels: [{ index: 0, name: 'part' }], slices: {}, ...patch,
      });
      await el.updateComplete;
      el.shadowRoot.querySelector('.tabs-bar rbx-tabs').dispatchEvent(new CustomEvent('tab-change', {
        detail: { id: 'preview' }, bubbles: true, composed: true,
      }));
      await el.updateComplete;
      return el;
    }

    /** A workspace showing Monitor for the printer `patch` describes. */
    async function onMonitor(printer) {
      const el = await fixture(html`<workspace-mode></workspace-mode>`);
      el.appState.update({ printers: [printer], activePrinterId: printer.identity });
      await el.updateComplete;
      el.shadowRoot.querySelector('printer-card icon-button[icon="activity"]').click();
      await settle();
      await el.updateComplete;
      return el;
    }

    beforeEach(() => { sendResult = null; });

    it('is enabled for a fresh slice on an idle printer, and sends the active project', async () => {
      const el = await onPreview();

      expect(sendButton(el).disabled).to.be.false;
      sendButton(el).click();
      await settle();

      const send = calls.find((c) => c.command === 'sendToPrinter');
      expect(send.payload).to.deep.equal({ projectId: 'p1' });
    });

    it('explains, as its title, why it cannot send', async () => {
      let el = await onPreview({ sliceStatus: null });
      expect(sendButton(el).disabled).to.be.true;
      expect(sendButton(el).title).to.contain('Slice the project first');

      el = await onPreview({ sliceStatus: { slicedAt: 't1', stale: true } });
      expect(sendButton(el).title).to.contain('out of date');

      el = await onPreview({ printers: [{ ...USB, status: 'printing' }] });
      expect(sendButton(el).title).to.equal('RBX01 is printing');

      el = await onPreview({ printJobs: { '9999': { jobId: '1234567890123456', phase: 'TRANSFERRING', progress: 0.1, totalLines: 5 } } });
      expect(sendButton(el).disabled).to.be.false; // another printer's job doesn't block this one

      el = await onPreview({ printJobs: { '0001': { jobId: '1234567890123456', phase: 'TRANSFERRING', progress: 0.1, totalLines: 5 } } });
      expect(sendButton(el).disabled).to.be.true;
      expect(sendButton(el).title).to.contain('already being sent a job');
    });

    it('is disabled for a virtual printer, with the design\'s explanation', async () => {
      const el = await onPreview({ printers: [{ ...USB, identity: 'VP1', name: 'Bench', connectionType: 'VIRTUAL' }],
        activePrinterId: 'VP1' });

      expect(sendButton(el).disabled).to.be.true;
      expect(sendButton(el).title).to.equal(
        'Bench is a virtual printer. Export the G-code and send it to a physical printer instead.');
    });

    describe('Export G-code', () => {
      const exportButton = (el) => [...el.shadowRoot.querySelectorAll('.actions rbx-button')]
        .find((b) => b.textContent.trim() === 'Export G-code');

      beforeEach(() => { exportResult = null; });

      it('replaces the old disabled Save G-code button', async () => {
        const el = await onPreview();

        expect(exportButton(el)).to.exist;
        expect([...el.shadowRoot.querySelectorAll('.actions rbx-button')]
          .some((b) => b.textContent.includes('Save G-code'))).to.be.false;
      });

      it('is enabled for a fresh slice and exports the active project', async () => {
        const el = await onPreview();

        expect(exportButton(el).disabled).to.be.false;
        exportButton(el).click();
        await settle();

        const exported = calls.find((c) => c.command === 'exportGcode');
        expect(exported.payload).to.deep.equal({ projectId: 'p1' });
      });

      it('is available for a virtual printer — the one place its slice can be taken from', async () => {
        const el = await onPreview({ printers: [{ ...USB, identity: 'VP1', name: 'Bench', connectionType: 'VIRTUAL' }],
          activePrinterId: 'VP1' });

        expect(exportButton(el).disabled).to.be.false;
      });

      it('explains, as its title, why it cannot export', async () => {
        let el = await onPreview({ sliceStatus: null });
        expect(exportButton(el).disabled).to.be.true;
        expect(exportButton(el).title).to.equal('Slice the project first');

        el = await onPreview({ sliceStatus: { slicedAt: 't1', stale: true } });
        expect(exportButton(el).disabled).to.be.true;
        expect(exportButton(el).title).to.contain('out of date');

        el = await onPreview({ slices: { p1: { phase: 'SLICING', progress: 0.5 } } });
        expect(exportButton(el).disabled).to.be.true;
        expect(exportButton(el).title).to.equal('This project is being sliced');
      });

      it('says nothing when the user dismisses the save dialog', async () => {
        exportResult = () => Promise.reject(new Error('cancelled'));
        const el = await onPreview();

        exportButton(el).click();
        await settle();
        await el.updateComplete;

        expect(el.shadowRoot.querySelector('.action-error')).to.not.exist;
        expect(exportButton(el).disabled).to.be.false;
      });

      it('shows a refusal under the tab bar and lets the user try again', async () => {
        exportResult = () => Promise.reject(new Error('The slice is out of date — slice the project again before exporting it'));
        const el = await onPreview();

        exportButton(el).click();
        await settle();
        await el.updateComplete;

        expect(el.shadowRoot.querySelector('.action-error').textContent).to.contain('before exporting it');
        expect(exportButton(el).disabled).to.be.false;
      });

      it('holds the button while a save dialog is open, so a second click cannot start another', async () => {
        let release;
        exportResult = () => new Promise((r) => { release = r; });
        const el = await onPreview();

        exportButton(el).click();
        await el.updateComplete;
        expect(exportButton(el).disabled).to.be.true;
        exportButton(el).click();
        await settle();
        expect(calls.filter((c) => c.command === 'exportGcode')).to.have.length(1);

        release();
        await settle();
        await el.updateComplete;
        expect(exportButton(el).disabled).to.be.false;
      });
    });

    it('shows a refusal under the tab bar and lets the user try again', async () => {
      sendResult = () => Promise.reject(new Error('The slice is out of date'));
      const el = await onPreview();

      sendButton(el).click();
      await settle();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('.action-error').textContent).to.contain('The slice is out of date');
      expect(sendButton(el).disabled).to.be.false;
    });

    it('holds the button while a send is out, so a second click cannot start another', async () => {
      let release;
      sendResult = () => new Promise((r) => { release = r; });
      const el = await onPreview();

      sendButton(el).click();
      await el.updateComplete;
      expect(sendButton(el).disabled).to.be.true;
      expect(sendButton(el).title).to.equal('Sending…');
      sendButton(el).click();
      await settle();
      expect(calls.filter((c) => c.command === 'sendToPrinter')).to.have.length(1);

      release();
      await settle();
      await el.updateComplete;
      // the print is under way, so the main area has moved on to Monitor, which follows it
      expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.exist;
      expect(sendButton(el)).to.not.exist;
    });

    it('stays on Preview when the send is refused', async () => {
      sendResult = () => Promise.reject(new Error('The printer has no SD card'));
      const el = await onPreview();

      sendButton(el).click();
      await settle();
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('monitor-idle-mode')).to.not.exist;
      expect(el.shadowRoot.querySelector('preview-view')).to.exist;
    });

    it('shows the transfer, then the print, as a bar on the printer\'s card', async () => {
      const el = await onPreview({ printJobs: { '0001': { jobId: '1234567890123456', phase: 'TRANSFERRING', progress: 0.5, totalLines: 200 } } });
      let card = el.shadowRoot.querySelector('printer-card');
      expect(card.progress).to.equal(50);
      expect(card.progressText).to.contain('Sending to printer');

      el.appState.update({
        printers: [{ ...USB, status: 'printing', jobLine: 50 }],
        printJobs: { '0001': { jobId: '1234567890123456', phase: 'PRINTING', progress: 1, totalLines: 200 } },
      });
      await el.updateComplete;
      card = el.shadowRoot.querySelector('printer-card');
      expect(card.progress).to.equal(25);
      expect(card.progressText).to.equal('25% · line 50 of 200');
    });

    /** A job this app started, as the push reports it once the printer is running it. */
    const RUNNING_JOB = {
      jobId: '1234567890123456', phase: 'PRINTING', progress: 1, totalLines: 200, projectName: 'spaceship_base',
      duration: 600, layerCount: 10, startedAt: 0, line: 5, time: 150, layer: 2, z: 0.9, speed: 30,
      gcode: [{ line: 5, text: 'G1 X1 Y1' }],
    };

    it('follows a print this app started on Monitor: a G-code tab, the print named, and when it started', async () => {
      const el = await onMonitor({ ...USB, status: 'printing', jobLine: 5 });
      el.appState.update({ printJobs: { '0001': { ...RUNNING_JOB, startedAt: Date.now() - 18 * 60_000 } } });
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('.tabs-bar rbx-tabs').items).to.deep.equal([{ id: 'monitor', label: 'G-code' }]);
      const info = el.shadowRoot.querySelector('.info').textContent;
      expect(info).to.contain('spaceship_base');
      expect(info).to.contain('Started 18 minutes ago');
      expect(el.shadowRoot.querySelector('monitor-idle-mode').printJob.line).to.equal(5);
    });

    it('keeps the Status tab while the job is still on its way to the printer', async () => {
      const el = await onMonitor({ ...USB, status: 'idle' });
      el.appState.update({ printJobs: { '0001': { ...RUNNING_JOB, phase: 'TRANSFERRING', progress: 0.4 } } });
      await el.updateComplete;

      expect(el.shadowRoot.querySelector('.tabs-bar rbx-tabs').items).to.deep.equal([{ id: 'monitor', label: 'Status' }]);
      expect(el.shadowRoot.querySelector('.info').textContent).to.contain('RBX01');
    });

    it('shows the card the print\'s own percentage once it is running', async () => {
      const el = await onPreview({
        printers: [{ ...USB, status: 'printing', jobLine: 50 }],
        printJobs: { '0001': { ...RUNNING_JOB, time: 150, duration: 600, layer: 2, layerCount: 10 } },
      });

      const card = el.shadowRoot.querySelector('printer-card');
      expect(card.progress).to.equal(25);
      expect(card.progressText).to.equal('25% · layer 3 of 10');
    });

    it('gives a card no bar for a print this app did not start', async () => {
      const el = await onPreview({ printers: [{ ...USB, status: 'printing', jobLine: 50 }] });

      expect(el.shadowRoot.querySelector('printer-card').progress).to.equal(null);
    });

    it('offers Pause and Cancel print on Monitor while the printer prints', async () => {
      const el = await onMonitor({ ...USB, status: 'printing', jobLine: 5 });

      expect(controlButton(el, 'Pause')).to.exist;
      expect(controlButton(el, 'Resume')).to.not.exist;
      expect(controlButton(el, 'Cancel print').getAttribute('variant')).to.equal('danger');

      controlButton(el, 'Pause').click();
      await settle();
      controlButton(el, 'Cancel print').click();
      await settle();
      expect(calls.map((c) => c.command)).to.include.members(['pausePrint', 'cancelPrint']);
    });

    it('offers Resume instead of Pause once paused', async () => {
      const el = await onMonitor({ ...USB, status: 'paused', detailToken: 'printerStatus.paused' });

      expect(controlButton(el, 'Resume')).to.exist;
      expect(controlButton(el, 'Pause')).to.not.exist;
      controlButton(el, 'Resume').click();
      await settle();
      expect(calls.map((c) => c.command)).to.include('resumePrint');
    });

    it('offers no print controls on Monitor for an idle printer', async () => {
      const el = await onMonitor(USB);

      expect(controlButton(el, 'Pause')).to.not.exist;
      expect(controlButton(el, 'Cancel print')).to.not.exist;
    });
  });
});
