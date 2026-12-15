/**
 * What the Workspace shows and allows around sending a sliced project to a printer, as pure
 * functions of the pushed state — no DOM, no bridge — so the rules are tested without a browser.
 * `workspace-mode.js` renders from these and makes the bridge calls.
 *
 * Inputs are the shapes in bridge-contract.js: `PrinterSummary`, `ProjectSummary`, `SliceStatus`
 * and the push's `printJobs` entry (`PrintJob`).
 */

import { STATUS_LABEL } from './printer-card.js';

/**
 * Why a project can't be sent to its printer right now, or `''` when it can — the "Send to
 * <printer>" button's disabled title. Java checks again (a stale slice, a door left open), so this
 * only spares the user a round trip for what the pushed state already shows.
 *
 * @param {Object} s
 * @param {?{state: string}} s.project the active project
 * @param {?{name: string, status: string, connectionType: string}} s.printer the printer it belongs to
 * @param {?{stale: boolean}} s.sliceStatus `null` when the project has no cached slice
 * @param {?{phase: string}} s.printJob this printer's entry in the push's `printJobs`, if any
 * @param {boolean} s.sending whether a send is already out
 * @param {boolean} [s.slicing] whether the project is being sliced right now
 * @returns {string}
 */
export function sendBlockedReason({ project, printer, sliceStatus, printJob, sending, slicing }) {
  if (project?.state !== 'saved') return 'Select or create a saved project first';
  if (slicing) return 'This project is being sliced';
  if (!printer) return 'Select a printer first';
  // The design's copy: a virtual printer slices but has no hardware to print on.
  if (printer.connectionType === 'VIRTUAL')
    return `${printer.name} is a virtual printer. Export the G-code and send it to a physical printer instead.`;
  if (!sliceStatus) return 'Slice the project first';
  if (sliceStatus.stale) return 'The slice is out of date — slice the project again first';
  if (sending) return 'Sending…';
  if (printJob) return `${printer.name} is already being sent a job`;
  if (printer.status !== 'idle') return `${printer.name} is ${(STATUS_LABEL[printer.status] || printer.status).toLowerCase()}`;
  return '';
}

/**
 * Why a project's slice can't be exported to a file right now, or `''` when it can — the "Export
 * G-code" button's disabled title and the Project menu item's availability. Java checks again (the
 * project may change while the dialog is open).
 *
 * @param {Object} s
 * @param {?{state: string}} s.project the active project
 * @param {?{stale: boolean}} s.sliceStatus `null` when the project has no cached slice
 * @param {boolean} [s.slicing] whether the project is being sliced right now
 * @param {boolean} [s.exporting] whether an export is already under way
 * @returns {string}
 */
export function exportBlockedReason({ project, sliceStatus, slicing, exporting }) {
  if (project?.state !== 'saved') return 'Select or create a saved project first';
  if (slicing) return 'This project is being sliced';
  if (!sliceStatus) return 'Slice the project first';
  if (sliceStatus.stale) return 'The slice is out of date — slice the project again first';
  if (exporting) return 'Exporting…';
  return '';
}

/**
 * Whether `printJob` is a print this app started that the printer is now running — the Monitor then
 * shows the live gcode view instead of the idle machine. Before that (`TRANSFERRING`/`STARTING`) the
 * gcode is still on its way and there is nothing to follow; a print this app did not start has no
 * entry at all.
 *
 * @param {?{phase: string}} printJob a printer's entry in the push's `printJobs`
 */
export function isLivePrint(printJob) {
  return printJob?.phase === 'PRINTING';
}

/**
 * How far through the print the printer is, 0–100, on the slice's own time estimate: the clock at
 * the printer's line number over the whole print. Time rather than lines because lines are not
 * evenly spent — a few hundred long travels and tens of thousands of short wall moves.
 *
 * @param {?{time?: number, duration?: number}} printJob a running job's entry
 * @returns {number}
 */
export function printPercent(printJob) {
  if (!printJob || !(printJob.duration > 0) || printJob.time == null) return 0;
  return Math.min(100, Math.round(clamp01(printJob.time / printJob.duration) * 100));
}

/**
 * A printer card's job progress: the bar's percentage and a line of text, or `null` when there is
 * nothing to show. While the gcode is on its way it is the transfer's fraction; once the printer is
 * running the job it is how far through the print's estimated time its line number has got (the same
 * figure as the Monitor's job card), or — for an entry without that position — its line number
 * against the job's line count. A print this app did not start has no entry, hence no total — the
 * card then falls back to the bare line number.
 *
 * @param {{status: string, jobLine: number}} printer
 * @param {?{phase: string, progress: number, totalLines: number, duration?: number, time?: number,
 *   layer?: number, layerCount?: number}} printJob
 * @returns {?{percent: number, text: string}}
 */
export function jobProgress(printer, printJob) {
  if (!printJob) return null;

  if (printJob.phase === 'TRANSFERRING') {
    const percent = Math.round(clamp01(printJob.progress) * 100);
    return { percent, text: `Sending to printer · ${percent}%` };
  }
  if (printJob.phase === 'STARTING') return { percent: 100, text: 'Starting…' };

  const running = printer.status === 'printing' || printer.status === 'paused';
  if (running && printJob.duration > 0 && printJob.time != null) {
    const percent = printPercent(printJob);
    return { percent, text: `${percent}% · layer ${printJob.layer + 1} of ${printJob.layerCount}` };
  }
  if (printJob.totalLines > 0 && printer.jobLine > 0 && running) {
    const percent = Math.min(100, Math.round((printer.jobLine / printJob.totalLines) * 100));
    return { percent, text: `${percent}% · line ${printer.jobLine} of ${printJob.totalLines}` };
  }
  return null;
}

/**
 * The Monitor tab bar's print controls for `printer`: `null` unless it is printing or paused
 * (Monitor.jsx shows Pause and Cancel print only while a print runs); otherwise which of Pause /
 * Resume to offer. A resume already on its way can't be asked for again, and a print can only be
 * cancelled once it is fully paused — not while still printing, pausing, resuming or in a selfie pause.
 *
 * @param {?{status: string, detailToken: ?string}} printer
 * @returns {?{action: 'pause'|'resume', actionDisabled: boolean, cancelDisabled: boolean}}
 */
export function printControls(printer) {
  if (printer?.status === 'printing') return { action: 'pause', actionDisabled: false, cancelDisabled: true };
  if (printer?.status === 'paused')
    return {
      action: 'resume',
      actionDisabled: printer.detailToken === 'printerStatus.resuming',
      cancelDisabled: printer.detailToken !== 'printerStatus.paused',
    };
  return null;
}

/**
 * Where a running print is in time, as the Monitor's job card words it.
 *
 * `elapsed` is wall-clock time since the printer was told to start (a pause counts, as it would on
 * a watch); `remaining` is what is left of the estimate and `eta` (epoch ms) is `now` plus that. A
 * paused print's ETA therefore drifts later with every tick, which is the honest reading.
 *
 * @param {{startedAt: number, duration: number, time: number}} printJob a running job's entry
 * @param {number} now epoch ms
 * @returns {{elapsed: number, remaining: number, eta: number}} seconds, seconds, epoch ms
 */
export function jobTimes(printJob, now) {
  const elapsed = Math.max(0, (now - printJob.startedAt) / 1000);
  const remaining = Math.max(0, printJob.duration - printJob.time);
  return { elapsed, remaining, eta: now + remaining * 1000 };
}

/** `<1 min`, `18 min`, `1h 51m` — the design's wording for time spent and time left. */
export function formatSpan(seconds) {
  const minutes = Math.round(Math.max(0, seconds) / 60);
  if (minutes < 1) return '<1 min';
  if (minutes < 60) return `${minutes} min`;
  return `${Math.floor(minutes / 60)}h ${minutes % 60}m`;
}

/** `Started just now`, `Started 18 minutes ago`, `Started 2 hours ago` — the Monitor's info bar. */
export function formatStarted(startedAt, now) {
  const minutes = Math.floor(Math.max(0, now - startedAt) / 60_000);
  if (minutes < 1) return 'Started just now';
  if (minutes < 60) return `Started ${minutes} ${minutes === 1 ? 'minute' : 'minutes'} ago`;
  const hours = Math.floor(minutes / 60);
  return `Started ${hours} ${hours === 1 ? 'hour' : 'hours'} ago`;
}

/** `2:38 PM today`, `…tomorrow`, or a short date for anything further out; the clock follows the locale. */
export function formatEta(eta, now) {
  const at = new Date(eta);
  const time = at.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  const midnight = (d) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
  const days = Math.round((midnight(at) - midnight(new Date(now))) / 86_400_000);
  if (days === 0) return `${time} today`;
  if (days === 1) return `${time} tomorrow`;
  return `${at.toLocaleDateString([], { weekday: 'short', day: 'numeric', month: 'short' })} ${time}`;
}

function clamp01(n) {
  return Math.max(0, Math.min(1, Number.isFinite(n) ? n : 0));
}
