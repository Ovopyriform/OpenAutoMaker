/**
 * The app stays greyed out for as long as a native file dialog is open.
 *
 * Why it matters: an in-app chooser ("Add project") closes the moment the user hits Continue, and
 * the OS dialog it leads to opens on top of an app that has stopped looking modal. The grey must
 * hold from the click until Java reports the OS dialog dismissed.
 */

import { html, fixture, expect } from '@open-wc/testing';
import '../src/components/app-root.js';
import { bridge } from '../src/bridge/java-bridge.js';
import {
  beginNativeDialog,
  endNativeDialog,
  isNativeDialogOpen,
  nativeDialogDismissed,
  onNativeDialogChange,
} from '../src/state/native-dialog.js';

describe('native dialog state', () => {
  afterEach(() => nativeDialogDismissed());

  it('is open from begin until Java reports the dialog dismissed', () => {
    beginNativeDialog();
    expect(isNativeDialogOpen()).to.be.true;
    nativeDialogDismissed();
    expect(isNativeDialogOpen()).to.be.false;
  });

  it('is closed when the command that began it settles', () => {
    endNativeDialog(beginNativeDialog());
    expect(isNativeDialogOpen()).to.be.false;
  });

  it('is not closed by an earlier command settling after a newer dialog began', () => {
    const slow = beginNativeDialog();
    nativeDialogDismissed();
    beginNativeDialog();
    endNativeDialog(slow);
    expect(isNativeDialogOpen()).to.be.true;
  });

  it('tells listeners only when the state changes', () => {
    let calls = 0;
    const stop = onNativeDialogChange(() => { calls += 1; });
    beginNativeDialog();
    beginNativeDialog();
    nativeDialogDismissed();
    nativeDialogDismissed();
    stop();
    expect(calls).to.equal(2);
  });
});

describe('app greyed while a native file dialog is open', () => {
  let originalJavaCall;
  let pending; // the in-flight command's onSuccess/onFailure

  beforeEach(() => {
    originalJavaCall = window.javaCall;
    pending = null;
    window.javaCall = ({ request, onSuccess, onFailure }) => {
      const { command } = JSON.parse(request);
      if (command === 'handshake') onSuccess(JSON.stringify({ ok: true, javaVersion: 1 }));
      else if (command === 'getAppState') onSuccess('{}');
      else if (command === 'getPrintHeads') onSuccess('[]');
      else pending = { command, onSuccess, onFailure };
    };
  });

  afterEach(() => {
    window.javaCall = originalJavaCall;
    nativeDialogDismissed();
  });

  const scrim = (el) => el.shadowRoot.querySelector('.native-dialog-scrim');

  it('stays greyed after the command is issued, until Java says the dialog closed — even if the command is still running', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    expect(scrim(el)).to.be.null;

    const call = bridge.createProject();
    await el.updateComplete;
    expect(pending.command).to.equal('createProject');
    expect(scrim(el), 'greyed while the dialog is up').to.exist;

    window.__appBridge.onNativeDialogClosed();
    await el.updateComplete;
    expect(scrim(el), 'dialog dismissed, command (e.g. an import) still running').to.be.null;

    pending.onSuccess('{}');
    await call;
  });

  it('un-greys when the command is refused before any dialog is shown', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    const call = bridge.exportGcode('p1');
    await el.updateComplete;
    expect(scrim(el)).to.exist;

    pending.onFailure(409, 'slice is out of date');
    await call.catch(() => {});
    await el.updateComplete;
    expect(scrim(el)).to.be.null;
  });

  it('does not grey for an open by path, which shows no dialog', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    const call = bridge.openProject('/tmp/a.rbxproj');
    await el.updateComplete;
    expect(scrim(el)).to.be.null;
    pending.onSuccess('{}');
    await call;
  });

  it('greys for the dialog flavours of open', async () => {
    const el = await fixture(html`<app-root></app-root>`);
    for (const start of [() => bridge.openProject(), () => bridge.openLibrary(), () => bridge.createLibrary(),
      () => bridge.addModel('lib'), () => bridge.addProjectModelFromFile()]) {
      const call = start();
      await el.updateComplete;
      expect(scrim(el), pending.command).to.exist;
      pending.onSuccess('{}');
      await call;
      await el.updateComplete;
      expect(scrim(el), `${pending.command} settled`).to.be.null;
    }
  });
});
