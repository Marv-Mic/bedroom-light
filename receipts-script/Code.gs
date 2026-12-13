/**
 * Receipts app helper. It lives in your own Google account and does two jobs:
 *  1. Receives receipt photos from the Receipts app and saves them in Drive under "Receipts/Inbox".
 *  2. Once a night, reads the "Receipts log" doc your accountant writes to, and then
 *     deletes logged receipts or moves the ones to keep into "Receipts/Kept".
 * Business receipts are always kept (5-year filing), whatever the log says.
 */

var ROOT = 'Receipts';

function folder_(parent, name) {
  var it = parent.getFoldersByName(name);
  return it.hasNext() ? it.next() : parent.createFolder(name);
}
function root_() { return folder_(DriveApp.getRootFolder(), ROOT); }
function inbox_(tag) { return folder_(folder_(root_(), 'Inbox'), tag); }
function kept_(tag) { return folder_(folder_(root_(), 'Kept'), tag); }

function logDoc_() {
  var r = root_();
  var it = r.getFilesByName('Receipts log');
  if (it.hasNext()) return DocumentApp.openById(it.next().getId());
  var doc = DocumentApp.create('Receipts log');
  DriveApp.getFileById(doc.getId()).moveTo(r);
  doc.getBody().setText(LOG_HELP);
  return doc;
}

var LOG_HELP =
  'Accountant: after logging a receipt, add one line below with the file name, a bar, and KEEP or DELETE.\n' +
  'Example:  Personal 2026-12-13 14.22 Groceries [b20261213-142233-1234 1 of 1].jpg | DELETE\n' +
  'Each night these lines are carried out and cleared. Business receipts are always kept.\n' +
  '----------';

function ensureSetup_() {
  ['Business', 'Personal'].forEach(function (t) { inbox_(t); kept_(t); });
  logDoc_();
  var has = ScriptApp.getProjectTriggers().some(function (t) { return t.getHandlerFunction() === 'nightly'; });
  if (!has) ScriptApp.newTrigger('nightly').timeBased().everyDays(1).atHour(3).create();
}

/** Open the web app link on your computer: it finishes setup and shows the code to scan with the app. */
function doGet() {
  ensureSetup_();
  var url = ScriptApp.getService().getUrl();
  var html =
    '<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">' +
    '<script src="https://cdn.jsdelivr.net/npm/qrcode-generator@1.4.4/qrcode.js"></script>' +
    '<style>body{font-family:system-ui,sans-serif;text-align:center;padding:30px;color:#221a18}' +
    'code{word-break:break-all;font-size:12px;background:#eee;padding:6px;display:block;margin:16px auto;max-width:520px}</style>' +
    '</head><body><h2>Receipts is set up in your Drive</h2>' +
    '<p>On your phone: open Receipts, tap <b>Connect Google Drive</b>, and scan this code.</p>' +
    '<div id="qr"></div><code>' + url + '</code>' +
    '<script>var q=qrcode(0,"M");q.addData(' + JSON.stringify(url) + ');q.make();' +
    'document.getElementById("qr").innerHTML=q.createSvgTag(7,14);</script>' +
    '</body></html>';
  return HtmlService.createHtmlOutput(html).setTitle('Receipts setup');
}

/** The app sends one photo per request: {tag, category, note, warranty, oneReceipt, batch, taken, index, total, name, data}. */
function doPost(e) {
  try {
    var p = JSON.parse(e.postData.contents);
    if (p.ping) { ensureSetup_(); return json_({ ok: true }); }
    var tag = p.tag === 'Personal' ? 'Personal' : 'Business';
    var dest = inbox_(tag);
    var name = String(p.name).replace(/[\\\/]/g, '-');
    // Already uploaded (the phone lost the reply last time)? Then it's done.
    var existing = dest.getFilesByName(name);
    if (existing.hasNext()) return json_({ ok: true, id: existing.next().getId(), dup: true });
    var mime = /\.pdf$/i.test(name) ? 'application/pdf' : 'image/jpeg';
    var blob = Utilities.newBlob(Utilities.base64Decode(p.data), mime, name);
    var file = dest.createFile(blob);
    file.setDescription([
      'Type: ' + tag,
      'Category: ' + (p.category || '(not set)'),
      'Note: ' + (p.note || '(none)'),
      'Warranty: ' + (p.warranty ? 'YES, keep this receipt' : 'not flagged'),
      'Photo ' + p.index + ' of ' + p.total + (p.oneReceipt ? ', all one long receipt' : ', each photo is a separate receipt'),
      'Taken: ' + p.taken,
      'Batch: ' + p.batch
    ].join('\n'));
    return json_({ ok: true, id: file.getId() });
  } catch (err) {
    return json_({ ok: false, error: String(err) });
  }
}

function json_(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

/** Runs every night: carries out the accountant's KEEP / DELETE lines, then clears them. */
function nightly() {
  var doc = logDoc_();
  var lines = doc.getBody().getText().split('\n');
  var done = 0, left = [];
  lines.forEach(function (line) {
    var m = line.match(/^\s*(.+?)\s*\|\s*(KEEP|DELETE)\b/i);
    if (!m) return;
    var name = m[1], action = m[2].toUpperCase();
    var handled = false;
    ['Business', 'Personal'].forEach(function (tag) {
      var files = inbox_(tag).getFilesByName(name);
      while (files.hasNext()) {
        var f = files.next();
        if (tag === 'Business' || action === 'KEEP') f.moveTo(kept_(tag));
        else f.setTrashed(true);
        handled = true;
      }
    });
    if (handled) done++; else left.push(line);
  });
  var body = LOG_HELP + (left.length ? '\nNot found yet (will retry):\n' + left.join('\n') : '');
  if (done > 0 || left.length) doc.getBody().setText(body);
}
