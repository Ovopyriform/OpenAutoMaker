/**
 * print-job.js — the rules for when a project can be sent to its printer, what a printer card
 * shows for a job, and which print controls Monitor offers (Rule TE-1). Pure functions of the
 * pushed state, so no fixtures are needed.
 *
 * Run: cd ui && npm test
 */

import { expect } from '@open-wc/testing';
import {
  exportBlockedReason, formatEta, formatSpan, formatStarted, isLivePrint, jobProgress, jobTimes, printControls, printPercent, sendBlockedReason,
} from '../src/components/print-job.js';

const PROJECT = { state: 'saved' };
const PRINTER = { name: 'RBX01', status: 'idle', connectionType: 'USB', jobLine: 0 };
const FRESH = { slicedAt: 't', stale: false };
const READY = { project: PROJECT, printer: PRINTER, sliceStatus: FRESH, printJob: null, sending: false };

describe('sendBlockedReason', () => {
  it('is empty when a fresh slice can go to an idle printer', () => {
    expect(sendBlockedReason(READY)).to.equal('');
  });

  it('asks for what is missing, in the order the user would fix it', () => {
    expect(sendBlockedReason({ ...READY, project: null })).to.contain('saved project');
    expect(sendBlockedReason({ ...READY, project: { state: 'unsaved' } })).to.contain('saved project');
    expect(sendBlockedReason({ ...READY, printer: null })).to.contain('printer');
    expect(sendBlockedReason({ ...READY, sliceStatus: null })).to.contain('Slice the project first');
    expect(sendBlockedReason({ ...READY, sliceStatus: { stale: true } })).to.contain('out of date');
  });

  it('refuses while the project is being sliced — its cached slice is about to be replaced', () => {
    expect(sendBlockedReason({ ...READY, slicing: true })).to.equal('This project is being sliced');
    expect(sendBlockedReason({ ...READY, slicing: false })).to.equal('');
  });

  it('never offers a virtual printer, whatever else is true', () => {
    const virtual = { ...PRINTER, name: 'Bench', connectionType: 'VIRTUAL' };

    expect(sendBlockedReason({ ...READY, printer: virtual }))
      .to.equal('Bench is a virtual printer. Export the G-code and send it to a physical printer instead.');
  });

  it('refuses while a send is out or a job is already on the printer', () => {
    expect(sendBlockedReason({ ...READY, sending: true })).to.equal('Sending…');
    expect(sendBlockedReason({ ...READY, printJob: { phase: 'PRINTING' } })).to.contain('already being sent a job');
  });

  it('names the printer\'s state when it is not idle', () => {
    for (const [status, text] of [['printing', 'printing'], ['paused', 'paused'], ['heating', 'heating'], ['offline', 'offline']])
      expect(sendBlockedReason({ ...READY, printer: { ...PRINTER, status } })).to.equal(`RBX01 is ${text}`);
  });
});

describe('exportBlockedReason', () => {
  const EXPORTABLE = { project: PROJECT, sliceStatus: FRESH, slicing: false, exporting: false };

  it('is empty for a saved project with an up-to-date slice — whatever printer it is for', () => {
    expect(exportBlockedReason(EXPORTABLE)).to.equal('');
  });

  it('asks for what is missing, in the order the user would fix it', () => {
    expect(exportBlockedReason({ ...EXPORTABLE, project: null })).to.contain('saved project');
    expect(exportBlockedReason({ ...EXPORTABLE, project: { state: 'unsaved' } })).to.contain('saved project');
    expect(exportBlockedReason({ ...EXPORTABLE, sliceStatus: null })).to.equal('Slice the project first');
    expect(exportBlockedReason({ ...EXPORTABLE, sliceStatus: { slicedAt: 't', stale: true } })).to.contain('out of date');
  });

  it('refuses while the project is being sliced — its cached slice is about to be replaced', () => {
    expect(exportBlockedReason({ ...EXPORTABLE, slicing: true })).to.equal('This project is being sliced');
  });

  it('refuses a second export while one is under way', () => {
    expect(exportBlockedReason({ ...EXPORTABLE, exporting: true })).to.equal('Exporting…');
  });
});

describe('jobProgress', () => {
  it('has nothing to show for a printer this app started no job on', () => {
    expect(jobProgress({ ...PRINTER, status: 'printing', jobLine: 40 }, null)).to.equal(null);
  });

  it('reports the transfer as a percentage while the gcode is on its way', () => {
    expect(jobProgress(PRINTER, { phase: 'TRANSFERRING', progress: 0.256, totalLines: 100 }))
      .to.deep.equal({ percent: 26, text: 'Sending to printer · 26%' });
    expect(jobProgress(PRINTER, { phase: 'STARTING', progress: 1, totalLines: 100 }))
      .to.deep.equal({ percent: 100, text: 'Starting…' });
  });

  it('keeps a transfer fraction inside 0–100', () => {
    expect(jobProgress(PRINTER, { phase: 'TRANSFERRING', progress: 7, totalLines: 1 }).percent).to.equal(100);
    expect(jobProgress(PRINTER, { phase: 'TRANSFERRING', progress: -1, totalLines: 1 }).percent).to.equal(0);
    expect(jobProgress(PRINTER, { phase: 'TRANSFERRING', progress: NaN, totalLines: 1 }).percent).to.equal(0);
  });

  it('divides the printer\'s own line number by the job\'s total once it prints', () => {
    const job = { phase: 'PRINTING', progress: 1, totalLines: 400 };

    expect(jobProgress({ ...PRINTER, status: 'printing', jobLine: 100 }, job))
      .to.deep.equal({ percent: 25, text: '25% · line 100 of 400' });
    expect(jobProgress({ ...PRINTER, status: 'paused', jobLine: 400 }, job).percent).to.equal(100);
  });

  it('never shows more than 100% if the printer runs past the counted lines', () => {
    expect(jobProgress({ ...PRINTER, status: 'printing', jobLine: 500 }, { phase: 'PRINTING', totalLines: 400 }).percent)
      .to.equal(100);
  });

  it('shows nothing for a job with no known total, or before the printer reports a line', () => {
    expect(jobProgress({ ...PRINTER, status: 'printing', jobLine: 9 }, { phase: 'PRINTING', totalLines: 0 })).to.equal(null);
    expect(jobProgress({ ...PRINTER, status: 'printing', jobLine: 0 }, { phase: 'PRINTING', totalLines: 400 })).to.equal(null);
    expect(jobProgress({ ...PRINTER, status: 'idle', jobLine: 9 }, { phase: 'PRINTING', totalLines: 400 })).to.equal(null);
  });
});

describe('printControls', () => {
  it('offers Pause while printing, Resume while paused, and nothing otherwise', () => {
    expect(printControls({ status: 'printing' }))
      .to.deep.equal({ action: 'pause', actionDisabled: false, cancelDisabled: true });
    expect(printControls({ status: 'paused', detailToken: 'printerStatus.paused' }))
      .to.deep.equal({ action: 'resume', actionDisabled: false, cancelDisabled: false });
    for (const status of ['idle', 'busy', 'heating', 'offline', 'error', 'connecting'])
      expect(printControls({ status }), status).to.equal(null);
    expect(printControls(null)).to.equal(null);
  });

  it('will not ask to resume a print that is already resuming', () => {
    expect(printControls({ status: 'paused', detailToken: 'printerStatus.resuming' }).actionDisabled).to.be.true;
  });

  it('only allows cancelling once the print is fully paused', () => {
    for (const detailToken of ['printerStatus.pausing', 'printerStatus.resuming', 'printerStatus.selfie'])
      expect(printControls({ status: 'paused', detailToken }).cancelDisabled, detailToken).to.be.true;
    expect(printControls({ status: 'printing' }).cancelDisabled).to.be.true;
    expect(printControls({ status: 'paused', detailToken: 'printerStatus.paused' }).cancelDisabled).to.be.false;
  });
});

/** A job the printer is running, 150 s into a 600 s estimate. */
const RUNNING = {
  phase: 'PRINTING', progress: 1, totalLines: 200, duration: 600, time: 150, layer: 2, layerCount: 10,
  startedAt: 1_000_000,
};

describe('isLivePrint', () => {
  it('is true only once the printer is running a job this app started', () => {
    expect(isLivePrint(RUNNING)).to.equal(true);
    expect(isLivePrint({ ...RUNNING, phase: 'TRANSFERRING' })).to.equal(false);
    expect(isLivePrint({ ...RUNNING, phase: 'STARTING' })).to.equal(false);
    expect(isLivePrint(null)).to.equal(false);
    expect(isLivePrint(undefined)).to.equal(false);
  });
});

describe('printPercent', () => {
  it('is how far through the estimated time the printer has got', () => {
    expect(printPercent(RUNNING)).to.equal(25);
    expect(printPercent({ ...RUNNING, time: 0 })).to.equal(0);
    expect(printPercent({ ...RUNNING, time: 600 })).to.equal(100);
  });

  it('weighs time, not lines: a long slow stretch counts for more than many short moves', () => {
    // line 50 of 200 is 25% by lines; here the print is 80% done in time
    expect(printPercent({ ...RUNNING, time: 480, line: 50, totalLines: 200 })).to.equal(80);
  });

  it('never leaves 0–100, and is 0 without a position or an estimate', () => {
    expect(printPercent({ ...RUNNING, time: 900 })).to.equal(100);
    expect(printPercent({ ...RUNNING, time: -5 })).to.equal(0);
    expect(printPercent({ ...RUNNING, duration: 0 })).to.equal(0);
    expect(printPercent({ phase: 'PRINTING' })).to.equal(0);
    expect(printPercent(null)).to.equal(0);
  });
});

describe('jobProgress on a running job with a position', () => {
  const PRINTING = { ...PRINTER, status: 'printing', jobLine: 50 };

  it('reports the estimated-time percentage and the layer', () => {
    expect(jobProgress(PRINTING, RUNNING)).to.deep.equal({ percent: 25, text: '25% · layer 3 of 10' });
  });

  it('keeps reporting while paused', () => {
    expect(jobProgress({ ...PRINTING, status: 'paused' }, RUNNING)).to.deep.equal({ percent: 25, text: '25% · layer 3 of 10' });
  });

  it('shows 0% — not a stale line fraction — at the very start, before any line is taken', () => {
    expect(jobProgress({ ...PRINTING, jobLine: 0 }, { ...RUNNING, time: 0, layer: 0 }))
      .to.deep.equal({ percent: 0, text: '0% · layer 1 of 10' });
  });

  it('shows nothing while the printer is still heating or idle, as for the line count', () => {
    expect(jobProgress({ ...PRINTING, status: 'heating' }, RUNNING)).to.equal(null);
    expect(jobProgress({ ...PRINTING, status: 'idle' }, RUNNING)).to.equal(null);
  });
});

describe('jobTimes', () => {
  const now = RUNNING.startedAt + 18 * 60_000;

  it('says how long the print has run, how much of the estimate is left, and when it should end', () => {
    const times = jobTimes(RUNNING, now);
    expect(times.elapsed).to.equal(18 * 60);
    expect(times.remaining).to.equal(450);
    expect(times.eta).to.equal(now + 450_000);
  });

  it('counts a pause in the elapsed time but does not move the estimate\'s remainder', () => {
    const later = jobTimes(RUNNING, now + 10 * 60_000);
    expect(later.elapsed).to.equal(28 * 60);
    expect(later.remaining).to.equal(450);
    expect(later.eta).to.equal(now + 10 * 60_000 + 450_000);
  });

  it('has nothing left once the estimate is used up, and never negative elapsed', () => {
    expect(jobTimes({ ...RUNNING, time: 700 }, now).remaining).to.equal(0);
    expect(jobTimes(RUNNING, RUNNING.startedAt - 5000).elapsed).to.equal(0);
  });
});

describe('formatSpan', () => {
  it('reads in minutes under an hour, and hours and minutes after', () => {
    expect(formatSpan(10)).to.equal('<1 min');
    expect(formatSpan(0)).to.equal('<1 min');
    expect(formatSpan(60)).to.equal('1 min');
    expect(formatSpan(18 * 60)).to.equal('18 min');
    expect(formatSpan(59.4 * 60)).to.equal('59 min');
    expect(formatSpan(111 * 60)).to.equal('1h 51m');
    expect(formatSpan(120 * 60)).to.equal('2h 0m');
  });

  it('rounds 59m 40s up into the hour rather than reading 60 min', () => {
    expect(formatSpan(59 * 60 + 40)).to.equal('1h 0m');
  });
});

describe('formatEta', () => {
  const now = new Date(2026, 9, 20, 10, 0).getTime();
  const at = (days, hours, minutes) => new Date(2026, 9, 20 + days, hours, minutes).getTime();

  it('says today, tomorrow, or the date, by calendar day rather than by 24-hour span', () => {
    expect(formatEta(at(0, 14, 38), now)).to.match(/today$/);
    expect(formatEta(at(0, 23, 59), now)).to.match(/today$/);
    expect(formatEta(at(1, 0, 5), now)).to.match(/tomorrow$/);
    const later = formatEta(at(3, 9, 15), now);
    expect(later).to.not.match(/today|tomorrow/);
    expect(later).to.match(/\d/);
  });

  it('carries the time of day', () => {
    expect(formatEta(at(0, 14, 38), now)).to.match(/2:38|14:38/);
  });
});

describe('formatStarted', () => {
  const now = 10_000_000;

  it('words how long ago the print started', () => {
    expect(formatStarted(now - 20_000, now)).to.equal('Started just now');
    expect(formatStarted(now - 60_000, now)).to.equal('Started 1 minute ago');
    expect(formatStarted(now - 18 * 60_000, now)).to.equal('Started 18 minutes ago');
    expect(formatStarted(now - 60 * 60_000, now)).to.equal('Started 1 hour ago');
    expect(formatStarted(now - 135 * 60_000, now)).to.equal('Started 2 hours ago');
  });

  it('never reads a start in the future', () => {
    expect(formatStarted(now + 5000, now)).to.equal('Started just now');
  });
});
