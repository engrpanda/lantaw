'use strict';
// Keeps the portable Windows app up to date from the project's releases on GitHub.
// This is the only time Lantaw uses the internet; offline it simply does nothing.
const { spawn } = require('child_process');
const crypto = require('crypto');
const fs = require('fs');
const { Readable, Transform } = require('stream');
const { pipeline } = require('stream/promises');

const REPOSITORY = 'engrpanda/lantaw';
const LATEST = `https://api.github.com/repos/${REPOSITORY}/releases/latest`;
const DOWNLOADS = `https://github.com/${REPOSITORY}/releases/download/`;
const FILE = 'Lantaw-Desktop.exe';

/** Compares versions such as 2.10.0 and 2.9.1. */
function isNewer(version, than) {
  const numbers = (text) => String(text).split('.').map((part) => (/^\d+$/.test(part) ? Number(part) : NaN));
  const a = numbers(version);
  const b = numbers(than);
  if (a.some(Number.isNaN) || b.some(Number.isNaN)) return false;
  for (let i = 0; i < Math.max(a.length, b.length); i++) {
    const difference = (a[i] || 0) - (b[i] || 0);
    if (difference !== 0) return difference > 0;
  }
  return false;
}

/** The update in GitHub's description of the latest release, or null. */
function pick(release, current) {
  const version = String((release && release.tag_name) || '').replace(/^v/, '');
  if (!isNewer(version, current)) return null;
  const asset = (release.assets || []).find((item) => item.name === FILE);
  if (!asset) return null;
  const url = String(asset.browser_download_url);
  const sha256 = String(asset.digest || '').replace(/^sha256:/, '');
  // Only our own files, and only ones we can check after downloading.
  if (!url.startsWith(DOWNLOADS) || !/^[0-9a-f]{64}$/.test(sha256)) return null;
  return { version, url, sha256 };
}

async function check(current) {
  const response = await fetch(LATEST, {
    headers: { Accept: 'application/vnd.github+json', 'User-Agent': 'Lantaw' },
    signal: AbortSignal.timeout(15000),
  });
  if (!response.ok) throw new Error(`GitHub answered ${response.status}`);
  return pick(await response.json(), current);
}

/** Saves the update to `file`. Throws, leaving nothing behind, unless it is exactly what was published. */
async function download(update, file) {
  const hash = crypto.createHash('sha256');
  const measure = new Transform({
    transform(chunk, _encoding, done) {
      hash.update(chunk);
      done(null, chunk);
    },
  });
  try {
    const response = await fetch(update.url, { headers: { 'User-Agent': 'Lantaw' } });
    if (!response.ok) throw new Error(`Download answered ${response.status}`);
    await pipeline(Readable.fromWeb(response.body), measure, fs.createWriteStream(file));
    if (hash.digest('hex') !== update.sha256) throw new Error('The download is damaged');
  } catch (error) {
    fs.rmSync(file, { force: true });
    throw error;
  }
}

// A running program cannot replace its own file, so a helper waits until Lantaw
// has closed. The file names arrive as variables, never as part of the command.
const SWAP = `
for ($i = 0; $i -lt 120; $i++) {
  try {
    Move-Item -LiteralPath $env:LANTAW_NEW -Destination $env:LANTAW_OLD -Force -ErrorAction Stop
    break
  } catch { Start-Sleep -Milliseconds 500 }
}
if ($env:LANTAW_RESTART -eq '1') { Start-Process -FilePath $env:LANTAW_OLD }
`;

/**
 * Replaces `oldFile` with `newFile` as soon as it is free.
 * PowerShell does nothing when Node starts it detached, so Windows' `start`
 * launches it; that way it also outlives Lantaw.
 */
function swap(oldFile, newFile, restart) {
  const script = Buffer.from(SWAP, 'utf16le').toString('base64');
  const args = ['/d', '/c', 'start', '""', '/min', 'powershell.exe',
    '-NoProfile', '-NonInteractive', '-WindowStyle', 'Hidden', '-EncodedCommand', script];
  spawn('cmd.exe', args, {
    env: { ...process.env, LANTAW_OLD: oldFile, LANTAW_NEW: newFile, LANTAW_RESTART: restart ? '1' : '0' },
    stdio: 'ignore',
    windowsHide: true,
    windowsVerbatimArguments: true,
  }).unref();
}

module.exports = { isNewer, pick, check, download, swap };
