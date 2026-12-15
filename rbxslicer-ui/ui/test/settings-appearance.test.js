/**
 * Settings > Appearance tests (Rule TE-1): the theme loads from, and writes through, the bridge, and
 * the app's colours follow what Java stored — nothing flips locally, and a refusal leaves both the
 * control and the app where they were. The bridge is mocked via window.javaCall (Rule TE-2).
 *
 * Run: cd ui && npm test
 */

import { html, fixture, expect, aTimeout } from '@open-wc/testing';
import '../src/components/settings-mode.js';
import { applyTheme } from '../src/state/theme.js';

let calls;
let appearance;
let refusal;

beforeEach(() => {
  calls = [];
  refusal = null;
  appearance = { theme: 'system', darkTrayIcon: null };
  applyTheme('light');
  window.javaCall = ({ request, onSuccess, onFailure }) => {
    const msg = JSON.parse(request);
    calls.push(msg);
    if (msg.command === 'getLibraryPreferences') onSuccess('[]');
    else if (msg.command === 'getAppearancePreferences') onSuccess(JSON.stringify(appearance));
    else if (msg.command === 'setAppearancePreference') {
      if (refusal) { onFailure(400, refusal); return; }
      if ('theme' in msg) appearance.theme = msg.theme;
      if ('darkTrayIcon' in msg) appearance.darkTrayIcon = msg.darkTrayIcon;
      onSuccess(JSON.stringify(appearance));
    } else onSuccess('{}');
  };
});
afterEach(() => {
  delete window.javaCall;
  applyTheme('light');
});

const writes = () => calls.filter((c) => c.command === 'setAppearancePreference');

async function openAppearance() {
  const el = await fixture(html`<settings-mode initialPage="appearance"></settings-mode>`);
  await aTimeout(20);
  await el.updateComplete;
  return el;
}

const control = (el) => el.shadowRoot.querySelector('rbx-segmented-control');
const trayToggle = (el) => el.shadowRoot.querySelector('rbx-toggle[label="Use dark tray icon"]');

describe('Settings > Appearance', () => {
  it('is a page in the sidebar', async () => {
    const el = await openAppearance();
    const labels = [...el.shadowRoot.querySelectorAll('.sidebar .item')].map((i) => i.textContent.trim());
    expect(labels).to.include('Appearance');
    expect(el.shadowRoot.querySelector('h2').textContent).to.equal('Appearance');
  });

  it('shows the stored theme', async () => {
    appearance.theme = 'dark';
    const el = await openAppearance();
    expect(control(el).value).to.equal('dark');
  });

  it('falls back to Match system for a value it does not know', async () => {
    appearance.theme = 'sepia';
    const el = await openAppearance();
    expect(control(el).value).to.equal('system');
  });

  it('writes the chosen theme and applies it to the app', async () => {
    const el = await openAppearance();
    control(el).dispatchEvent(new CustomEvent('sc-change', { detail: { value: 'dark' } }));
    await aTimeout(20);
    expect(writes()).to.deep.equal([{ command: 'setAppearancePreference', theme: 'dark' }]);
    expect(document.body.classList.contains('dark')).to.be.true;
    expect(control(el).value).to.equal('dark');
  });

  it('Match system follows the OS (auto); Light uses neither class', async () => {
    const el = await openAppearance();
    control(el).dispatchEvent(new CustomEvent('sc-change', { detail: { value: 'system' } }));
    await aTimeout(20);
    expect(document.body.classList.contains('auto')).to.be.true;
    control(el).dispatchEvent(new CustomEvent('sc-change', { detail: { value: 'light' } }));
    await aTimeout(20);
    expect(document.body.classList.contains('auto')).to.be.false;
    expect(document.body.classList.contains('dark')).to.be.false;
  });

  it('a refusal leaves the control and the app where they were, and says why', async () => {
    refusal = "'theme' must be one of system, light, dark";
    const el = await openAppearance();
    control(el).dispatchEvent(new CustomEvent('sc-change', { detail: { value: 'dark' } }));
    await aTimeout(20);
    await el.updateComplete;
    expect(control(el).value).to.equal('system');
    expect(document.body.classList.contains('dark')).to.be.false;
    expect(el.shadowRoot.querySelector('.state.error').textContent).to.contain('must be one of');
  });

  describe('Use dark tray icon', () => {
    it('is not offered where Java reports no choice (macOS)', async () => {
      appearance.darkTrayIcon = null;
      const el = await openAppearance();
      expect(trayToggle(el)).to.equal(null);
    });

    it('shows the stored choice on Windows/Linux, off by default', async () => {
      appearance.darkTrayIcon = false;
      let el = await openAppearance();
      expect(trayToggle(el).checked).to.be.false;
      appearance.darkTrayIcon = true;
      el = await openAppearance();
      expect(trayToggle(el).checked).to.be.true;
    });

    it('writes only the tray choice, and shows what Java stored', async () => {
      appearance.darkTrayIcon = false;
      const el = await openAppearance();
      trayToggle(el).dispatchEvent(new CustomEvent('toggle-change', { detail: { checked: true } }));
      await aTimeout(20);
      await el.updateComplete;
      expect(writes()).to.deep.equal([{ command: 'setAppearancePreference', darkTrayIcon: true }]);
      expect(trayToggle(el).checked).to.be.true;
      expect(control(el).value).to.equal('system');
    });

    it('a refusal leaves the toggle where it was, and says why', async () => {
      appearance.darkTrayIcon = false;
      refusal = "'darkTrayIcon' must be a boolean";
      const el = await openAppearance();
      trayToggle(el).dispatchEvent(new CustomEvent('toggle-change', { detail: { checked: true } }));
      await aTimeout(20);
      await el.updateComplete;
      expect(trayToggle(el).checked).to.be.false;
      expect(el.shadowRoot.querySelector('.state.error').textContent).to.contain('must be a boolean');
    });
  });
});
