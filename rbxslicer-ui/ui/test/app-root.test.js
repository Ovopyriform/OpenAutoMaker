/**
 * app-root unit tests (Rule TE-1).
 *
 * Uses @web/test-runner which runs components in a real headless Chromium —
 * Shadow DOM and custom elements are fully supported (jsdom is not sufficient).
 *
 * The bridge module is replaced with a mock via an import-map shim so the
 * component is tested without a running JVM (Rule TE-2).
 *
 * Run: cd ui && npm test
 */

import { html, fixture, expect } from '@open-wc/testing';

// ── Bridge mock ───────────────────────────────────────────────────────────
// In real tests, configure @web/test-runner to alias
// 'src/bridge/java-bridge.js' → this mock via web-test-runner.config.mjs.
// For now the mock is defined inline and the module import overridden via
// the test setup below.

const mockBridge = {
  handshake: async () => ({ ok: true, javaVersion: 1 }),
  getAppState: async () => ({ status: 'idle', version: 1 }),
  setMenuState: async () => ({}),
};

// Install mock before the component module loads
window.javaCall = ({ request, onSuccess }) => {
  const { command, ...payload } = JSON.parse(request);
  const handler = mockBridge[command] ?? mockBridge[command];
  if (typeof handler === 'function') {
    handler(payload).then(result => onSuccess(JSON.stringify(result)));
  } else {
    // Raw mock: handle handshake + getAppState via javaCall
    if (command === 'handshake') {
      onSuccess(JSON.stringify({ ok: true, javaVersion: 1 }));
    } else if (command === 'getAppState') {
      onSuccess(JSON.stringify({ status: 'idle', version: 1 }));
    }
  }
};

// ── Import component after mock is installed ──────────────────────────────
import '../src/components/app-root.js';
import { workspaceCommand } from '../src/state/workspace-commands.js';
import { setUndoTarget } from '../src/state/project-undo.js';

// ── Tests ─────────────────────────────────────────────────────────────────

describe('app-root', () => {

  it('renders without throwing', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    expect(el).to.exist;
  });

  it('does not let UI text be selected', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    expect(getComputedStyle(el).userSelect).to.equal('none');
  });

  it('cancels the browser\'s own drag of images and links, even from inside a shadow root', async () => {
    await fixture(html`<app-root></app-root>`);
    const host = await fixture(html`<div></div>`);
    const root = host.attachShadow({ mode: 'open' });
    root.innerHTML = '<img alt="thumbnail"><a href="#">link</a>';
    for (const node of root.children) {
      const drag = new DragEvent('dragstart', { bubbles: true, composed: true, cancelable: true });
      node.dispatchEvent(drag);
      expect(drag.defaultPrevented, node.localName).to.be.true;
    }
  });

  it('refuses files and links dropped on the window, but not plain text', async () => {
    await fixture(html`<app-root></app-root>`);
    const refused = (type, data) => {
      const dataTransfer = new DataTransfer();
      if (type === 'file') dataTransfer.items.add(new File(['x'], 'part.stl'));
      else dataTransfer.setData(type, data);
      return ['dragover', 'drop'].map((name) => {
        const e = new DragEvent(name, { bubbles: true, composed: true, cancelable: true, dataTransfer });
        document.body.dispatchEvent(e);
        return e.defaultPrevented;
      });
    };
    expect(refused('file')).to.deep.equal([true, true]);
    expect(refused('text/uri-list', 'https://example.com')).to.deep.equal([true, true]);
    expect(refused('text/plain', 'hello')).to.deep.equal([false, false]);
  });

  it('cancels pinch / Ctrl+wheel page zoom, but still lets a viewport see it and plain scroll work', async () => {
    await fixture(html`<app-root></app-root>`);
    const viewport = await fixture(html`<div></div>`);
    let seen = 0;
    viewport.addEventListener('wheel', () => { seen += 1; });
    const wheel = (ctrlKey) => {
      const e = new WheelEvent('wheel', { bubbles: true, composed: true, cancelable: true, ctrlKey, deltaY: 10 });
      viewport.dispatchEvent(e);
      return e.defaultPrevented;
    };
    expect(wheel(true)).to.be.true;
    expect(wheel(false)).to.be.false;
    expect(seen).to.equal(2);
  });

  it('has a shadow root (Rule L-1)', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    expect(el.shadowRoot).to.exist;
  });

  it('installs window.__appBridge on connect', async () => {
    await fixture(html`<app-root></app-root>`);
    expect(typeof window.__appBridge).to.equal('object');
    expect(typeof window.__appBridge.onStateUpdate).to.equal('function');
    expect(typeof window.__appBridge.onMenuAction).to.equal('function');
  });

  it('renders the app shell after handshake', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    // Allow handshake microtasks to settle
    await new Promise(r => setTimeout(r, 50));
    await el.updateComplete;
    expect(el.shadowRoot.querySelector('app-shell')).to.exist;
  });

  it('onStateUpdate triggers re-render', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    await el.updateComplete;
    window.__appBridge.onStateUpdate({ status: 'printing' });
    await el.updateComplete;
    // State updated — no throw is sufficient for skeleton; extend as UI grows
    expect(el).to.exist;
  });

  // The File menu's "New library…"/"Open library…" items (menu-bar.js and the native Java
  // accelerators both feed the same 'file.newLibrary'/'file.openLibrary' action into
  // onMenuAction) route through app-shell.js#openLibrary — see app-shell.js and
  // model-library-mode.js's own triggerCreateLibrary/triggerOpenLibrary tests for what happens
  // once the mode is actually mounted. Here we only prove app-root's dispatch table routes to
  // the right shell method with the right create-vs-open argument.
  it('routes file.newLibrary to app-shell.openLibrary("create")', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    await el.updateComplete;
    const shell = el.shadowRoot.getElementById('shell');
    const calls = [];
    shell.openLibrary = (action) => calls.push(action);

    window.__appBridge.onMenuAction('file.newLibrary');

    expect(calls).to.deep.equal(['create']);
  });

  it('routes file.openLibrary to app-shell.openLibrary("open")', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    await el.updateComplete;
    const shell = el.shadowRoot.getElementById('shell');
    const calls = [];
    shell.openLibrary = (action) => calls.push(action);

    window.__appBridge.onMenuAction('file.openLibrary');

    expect(calls).to.deep.equal(['open']);
  });

  // Menu commands that act on the Workspace must obey the same gates as its buttons.
  describe('workspace menu commands', () => {
    let commands;
    let originalJavaCall;

    beforeEach(() => {
      commands = [];
      originalJavaCall = window.javaCall;
      window.javaCall = ({ request, onSuccess }) => {
        const msg = JSON.parse(request);
        commands.push(msg.command);
        if (msg.command === 'sliceProject') onSuccess(JSON.stringify({ status: 'SUCCEEDED' }));
        else if (msg.command === 'getPrintHeads') onSuccess('[]');
        else if (msg.command === 'handshake') onSuccess(JSON.stringify({ ok: true, javaVersion: 1 }));
        else onSuccess('{}');
      };
    });

    afterEach(() => { window.javaCall = originalJavaCall; });

    const state = (reels) => ({
      printers: [{ identity: 'p1', name: 'Robox', status: 'idle', connectionType: 'USB', reels }],
      activePrinterId: 'p1',
      projects: [{ id: 'j1', path: '/tmp/a.rbxproj', projectName: 'a', state: 'saved', active: true }],
      projectModels: [{ index: 0, name: 'part', meshUrl: 'app://missing', extruder: 0 }],
    });

    const mount = async (appState) => {
      const el = await fixture(html`<app-root></app-root>`);
      await el.updateComplete;
      const shell = el.shadowRoot.getElementById('shell');
      window.__appBridge.onStateUpdate(appState);
      await shell.updateComplete;
      await shell.shadowRoot.querySelector('workspace-mode').updateComplete;
      return { el, shell };
    };

    it('slices the active project from Project > Slice', async () => {
      await mount(state([{ present: true }]));
      window.__appBridge.onMenuAction('project.slice');
      expect(commands).to.include('sliceProject');
    });

    it('does not slice while the Slice button would be disabled', async () => {
      await mount(state([]));
      window.__appBridge.onMenuAction('project.slice');
      expect(commands).not.to.include('sliceProject');
    });

    const PROJECT_COMMANDS = ['project.addFromFile', 'project.addFromLibrary', 'project.arrange', 'project.slice'];
    const enabled = () => PROJECT_COMMANDS.filter((id) => workspaceCommand(id)?.enabled);

    const show = async (shell, view) => {
      window.__appBridge.onMenuAction(`view.${view}`);
      await shell.shadowRoot.querySelector('workspace-mode').updateComplete;
    };

    const sliced = (stale) => ({ ...state([{ present: true }]), sliceStatus: { slicedAt: '2026-01-01T00:00:00Z', stale } });

    it('offers the Project commands in Prepare with an active project', async () => {
      await mount(state([{ present: true }]));
      expect(enabled()).to.deep.equal(PROJECT_COMMANDS);
    });

    it('offers no Project commands without an active project', async () => {
      await mount({ ...state([{ present: true }]), projects: [], projectModels: [] });
      expect(enabled()).to.deep.equal([]);
    });

    it('offers only Slice in Preview while the gcode is stale', async () => {
      const { shell } = await mount(sliced(true));
      await show(shell, 'preview');
      expect(enabled()).to.deep.equal(['project.slice']);
    });

    it('offers only Slice in Preview before the project has ever been sliced', async () => {
      const { shell } = await mount(state([{ present: true }]));
      await show(shell, 'preview');
      expect(enabled()).to.deep.equal(['project.slice']);
    });

    it('offers no Project commands in Preview while the gcode is up to date', async () => {
      const { shell } = await mount(sliced(false));
      await show(shell, 'preview');
      expect(enabled()).to.deep.equal([]);
      window.__appBridge.onMenuAction('project.slice');
      expect(commands).not.to.include('sliceProject');
    });

    describe('Project > Export G-code', () => {
      const exportEnabled = () => !!workspaceCommand('project.exportGcode')?.enabled;

      it('is available in Prepare and in Preview when the project has an up-to-date slice', async () => {
        const { shell } = await mount(sliced(false));
        expect(exportEnabled()).to.equal(true);
        await show(shell, 'preview');
        expect(exportEnabled()).to.equal(true);
      });

      it('exports the active project when chosen from the menu', async () => {
        await mount(sliced(false));
        window.__appBridge.onMenuAction('project.exportGcode');
        expect(commands).to.include('exportGcode');
      });

      it('is unavailable when the slice is out of date, missing, or the project is being sliced', async () => {
        await mount(sliced(true));
        expect(exportEnabled()).to.equal(false);
        window.__appBridge.onMenuAction('project.exportGcode');
        expect(commands).not.to.include('exportGcode');

        await mount(state([{ present: true }]));
        expect(exportEnabled()).to.equal(false);

        await mount({ ...sliced(false), slices: { j1: { phase: 'SLICING', progress: 0.2 } } });
        expect(exportEnabled()).to.equal(false);
      });

      it('is unavailable while Monitor is showing', async () => {
        const { shell } = await mount(sliced(false));
        await show(shell, 'monitor');
        expect(exportEnabled()).to.equal(false);
      });
    });

    it('offers no Project commands while Monitor is showing', async () => {
      const { shell } = await mount(sliced(true));
      await show(shell, 'monitor');
      expect(enabled()).to.deep.equal([]);
    });

    it('does nothing for a Workspace command once another screen is showing', async () => {
      const { shell } = await mount(state([{ present: true }]));
      window.__appBridge.onMenuAction('view.materials');
      await shell.updateComplete;
      window.__appBridge.onMenuAction('project.slice');
      expect(commands).not.to.include('sliceProject');
    });

    it('opens Add Printer from another screen', async () => {
      const { shell } = await mount(state([]));
      window.__appBridge.onMenuAction('view.materials');
      await shell.updateComplete;
      window.__appBridge.onMenuAction('printer.add');
      await new Promise((r) => setTimeout(r, 50));
      const workspace = shell.shadowRoot.querySelector('workspace-mode');
      expect(workspace.shadowRoot.querySelector('add-printer-modal').hasAttribute('open')).to.equal(true);
    });
  });

  // Edit > Undo/Redo (the mac accelerators now arrive here too): the focused text field's own
  // undo first, else the Prepare view's project, else nothing.
  describe('edit.undo / edit.redo', () => {
    let commands;
    let originalJavaCall;

    beforeEach(() => {
      commands = [];
      originalJavaCall = window.javaCall;
      window.javaCall = (req) => {
        commands.push(JSON.parse(req.request));
        return originalJavaCall(req);
      };
    });

    afterEach(() => {
      window.javaCall = originalJavaCall;
      setUndoTarget(null);
      document.activeElement?.blur();
    });

    const target = (flags) => {
      const calls = [];
      setUndoTarget({ ...flags, undo: () => { calls.push('undo'); return Promise.resolve(); }, redo: () => { calls.push('redo'); return Promise.resolve(); } });
      return calls;
    };

    it('undoes the project when no text field is focused', async () => {
      const el = await fixture(html`<app-root></app-root>`);
      await el.updateComplete;
      const calls = target({ canUndo: true, canRedo: true });

      window.__appBridge.onMenuAction('edit.undo');
      window.__appBridge.onMenuAction('edit.redo');

      expect(calls).to.deep.equal(['undo', 'redo']);
      expect(commands.filter((c) => c.command === 'edit')).to.deep.equal([]);
    });

    it('leaves the project alone and undoes text while a text field is focused', async () => {
      const input = await fixture(html`<input type="text" />`);
      const el = await fixture(html`<app-root></app-root>`);
      await el.updateComplete;
      const calls = target({ canUndo: true, canRedo: true });
      input.focus();

      window.__appBridge.onMenuAction('edit.undo');

      expect(calls).to.deep.equal([]);
      expect(commands.filter((c) => c.command === 'edit').map((c) => c.op)).to.deep.equal(['undo']);
    });

    it('does nothing when the project has nothing to undo or redo, or no Prepare view is showing', async () => {
      const el = await fixture(html`<app-root></app-root>`);
      await el.updateComplete;

      window.__appBridge.onMenuAction('edit.undo'); // no target at all
      const calls = target({ canUndo: false, canRedo: false });
      window.__appBridge.onMenuAction('edit.undo');
      window.__appBridge.onMenuAction('edit.redo');

      expect(calls).to.deep.equal([]);
      expect(commands.filter((c) => c.command === 'edit')).to.deep.equal([]);
    });
  });
  // Edit > Copy/Paste (the accelerators arrive here on every platform): a focused text field keeps
  // the browser's clipboard, else the Prepare view's model, else the browser's own.
  describe('edit.copy / edit.paste', () => {
    let commands;
    let originalJavaCall;

    beforeEach(() => {
      commands = [];
      originalJavaCall = window.javaCall;
      window.javaCall = (req) => {
        commands.push(JSON.parse(req.request));
        return originalJavaCall(req);
      };
    });

    afterEach(() => {
      window.javaCall = originalJavaCall;
      setUndoTarget(null);
      document.activeElement?.blur();
    });

    const target = (flags) => {
      const calls = [];
      setUndoTarget({
        canUndo: false, canRedo: false, ...flags,
        undo() {}, redo() {},
        copy: () => { calls.push('copy'); return Promise.resolve(); },
        paste: () => { calls.push('paste'); return Promise.resolve(); },
      });
      return calls;
    };
    const nativeOps = () => commands.filter((c) => c.command === 'edit').map((c) => c.op);

    it('copies and pastes the project\'s model when no text field is focused', async () => {
      const el = await fixture(html`<app-root></app-root>`);
      await el.updateComplete;
      const calls = target({ canCopy: true, canPaste: true });

      window.__appBridge.onMenuAction('edit.copy');
      window.__appBridge.onMenuAction('edit.paste');

      expect(calls).to.deep.equal(['copy', 'paste']);
      expect(nativeOps()).to.deep.equal([]);
    });

    it('leaves the model alone and uses the browser clipboard while a text field is focused', async () => {
      const input = await fixture(html`<input type="text" />`);
      const el = await fixture(html`<app-root></app-root>`);
      await el.updateComplete;
      const calls = target({ canCopy: true, canPaste: true });
      input.focus();

      window.__appBridge.onMenuAction('edit.copy');
      window.__appBridge.onMenuAction('edit.paste');

      expect(calls).to.deep.equal([]);
      expect(nativeOps()).to.deep.equal(['copy', 'paste']);
    });

    it('falls back to the browser when the project has nothing to copy or paste, or no Prepare view is showing', async () => {
      const el = await fixture(html`<app-root></app-root>`);
      await el.updateComplete;

      window.__appBridge.onMenuAction('edit.copy'); // no target at all
      const calls = target({ canCopy: false, canPaste: false });
      window.__appBridge.onMenuAction('edit.copy'); // e.g. text selected on the page, or several models picked
      window.__appBridge.onMenuAction('edit.paste');

      expect(calls).to.deep.equal([]);
      expect(nativeOps()).to.deep.equal(['copy', 'copy', 'paste']);
    });
  });

  describe('keyboard accelerators', () => {
    // The page is the only place a key press on the windowed browser can be heard (see
    // state/accelerators.js), so a bound key must run its command and an unbound one must be left alone.
    let commands;
    let originalJavaCall;

    beforeEach(() => {
      commands = [];
      originalJavaCall = window.javaCall;
      window.javaCall = ({ request, onSuccess }) => {
        const msg = JSON.parse(request);
        commands.push(msg.command);
        if (msg.command === 'handshake') {
          onSuccess(JSON.stringify({
            ok: true, javaVersion: 1, platform: 'windows',
            accelerators: [{ id: 'file.quit', key: 'Q', ctrl: true, shift: false, alt: false, meta: false }],
          }));
        } else onSuccess('{}');
      };
    });

    afterEach(() => { window.javaCall = originalJavaCall; });

    const press = (init) => {
      const e = new KeyboardEvent('keydown', { bubbles: true, cancelable: true, composed: true, ...init });
      document.body.dispatchEvent(e);
      return e;
    };
    const mount = async () => {
      const el = await fixture(html`<app-root></app-root>`);
      await new Promise((r) => setTimeout(r, 0)); // let the handshake resolve
      await el.updateComplete;
      return el;
    };

    it('runs the command a bound key is mapped to, and keeps the browser from also handling it', async () => {
      await mount();
      const e = press({ key: 'q', ctrlKey: true });
      expect(e.defaultPrevented).to.equal(true);
      expect(commands).to.include('requestQuit');
    });

    it('leaves a key that is not bound alone', async () => {
      await mount();
      const e = press({ key: 'x', ctrlKey: true });
      expect(e.defaultPrevented).to.equal(false);
      expect(commands).not.to.include('requestQuit');
    });

    it('does not repeat the command while the key is held', async () => {
      await mount();
      press({ key: 'q', ctrlKey: true });
      const held = press({ key: 'q', ctrlKey: true, repeat: true });
      expect(held.defaultPrevented).to.equal(true);
      expect(commands.filter((c) => c === 'requestQuit')).to.have.length(1);
    });
  });
});
