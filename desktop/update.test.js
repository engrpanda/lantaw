'use strict';
const test = require('node:test');
const assert = require('node:assert');
const crypto = require('crypto');
const fs = require('fs');
const http = require('http');
const os = require('os');
const path = require('path');
const { isNewer, pick, download, swap } = require('./update');

const hash = 'a'.repeat(64);
const release = (changes = {}, tag = 'v2.2.0') => ({
  tag_name: tag,
  assets: [{
    name: 'Lantaw-Desktop.exe',
    digest: `sha256:${hash}`,
    browser_download_url: 'https://github.com/engrpanda/lantaw/releases/download/v2.2.0/Lantaw-Desktop.exe',
    ...changes,
  }],
});

test('versions compare as numbers', () => {
  assert.ok(isNewer('2.10.0', '2.9.9'));
  assert.ok(!isNewer('2.1.0', '2.1.0'));
  assert.ok(!isNewer('2.0.0', '2.1.0'));
  assert.ok(!isNewer('nightly', '2.1.0'));
});

test('only trusts a newer file from our own releases', () => {
  assert.strictEqual(pick(release(), '2.1.0').version, '2.2.0');
  assert.strictEqual(pick(release(), '2.2.0'), null);
  assert.strictEqual(pick(release({ browser_download_url: 'https://example.com/x.exe' }), '2.1.0'), null);
  assert.strictEqual(pick(release({ digest: null }), '2.1.0'), null);
  assert.strictEqual(pick({}, '2.1.0'), null);
});

test('keeps a download only if it matches its checksum', async () => {
  const body = crypto.randomBytes(200000);
  const server = http.createServer((_request, response) => response.end(body));
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'lantaw-'));
  const file = path.join(folder, 'new.exe');
  const url = `http://127.0.0.1:${server.address().port}/`;
  try {
    await download({ url, sha256: crypto.createHash('sha256').update(body).digest('hex') }, file);
    assert.ok(fs.readFileSync(file).equals(body));
    fs.rmSync(file);
    await assert.rejects(download({ url, sha256: hash }, file), /damaged/);
    assert.ok(!fs.existsSync(file));
  } finally {
    server.close();
    fs.rmSync(folder, { recursive: true, force: true });
  }
});

test('replaces the old program', { skip: process.platform !== 'win32' }, async () => {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), "lantaw it's [here] "));
  const oldFile = path.join(folder, 'Lantaw Desktop.exe');
  const newFile = `${oldFile}.new`;
  fs.writeFileSync(oldFile, 'old');
  fs.writeFileSync(newFile, 'new');
  try {
    swap(oldFile, newFile, false);
    for (let i = 0; i < 100 && fs.existsSync(newFile); i++) await new Promise((r) => setTimeout(r, 200));
    assert.strictEqual(fs.readFileSync(oldFile, 'utf8'), 'new');
    assert.ok(!fs.existsSync(newFile));
  } finally {
    fs.rmSync(folder, { recursive: true, force: true });
  }
});
