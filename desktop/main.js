'use strict';
const { app, BrowserWindow, ipcMain, powerSaveBlocker } = require('electron');
const fs = require('fs');
const os = require('os');
const path = require('path');
const QRCode = require('qrcode');
const { Bonjour } = require('bonjour-service');
const { Pairing, randomHex } = require('./pairing');
const { SignalingServer } = require('./server');
const updates = require('./update');

// LANTAW_TEST=1: no visible window, reachable only from this computer, not announced.
const testing = process.env.LANTAW_TEST === '1';
const PORT = 8765;

// Chrome normally hides local addresses behind random names that phones cannot look up.
app.commandLine.appendSwitch('disable-features', 'WebRtcHideLocalIpsWithMdns');

let window = null;
let server = null;
let pairing = null;
let bonjour = null;
let identity = null;
let device = null; // name of the connected phone
let status = 'waiting';
let giveUp = null;
let awake = null;
let shown = '';
let update = null; // a newer version, downloaded and waiting
let installing = false;

function loadIdentity() {
  const file = path.join(app.getPath('userData'), 'lantaw.json');
  let data = {};
  try {
    data = JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch {
    // First run.
  }
  data.id = data.id || randomHex(8);
  data.secrets = data.secrets || {};
  const save = () => fs.writeFileSync(file, JSON.stringify(data), { mode: 0o600 });
  save();
  return {
    id: data.id,
    name: os.hostname().replace(/\.local$/, '').slice(0, 40) || 'Computer',
    get: (deviceId) => (Object.hasOwn(data.secrets, deviceId) ? data.secrets[deviceId] : undefined),
    put: (deviceId, secret) => { data.secrets[deviceId] = secret; save(); },
  };
}

/** This computer's address on the local network, skipping virtual adapters. */
function localAddress() {
  const found = [];
  for (const [name, list] of Object.entries(os.networkInterfaces())) {
    for (const item of list || []) {
      if (item.family !== 'IPv4' || item.internal) continue;
      if (!/^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(item.address)) continue;
      const virtual = /virtual|vethernet|vmware|vbox|wsl|docker|^br-|^tun|^tap/i.test(name);
      const physical = /wi-?fi|wlan|^en|^eth|ethernet/i.test(name);
      found.push({ address: item.address, score: (physical ? 2 : 1) - (virtual ? 2 : 0) });
    }
  }
  found.sort((a, b) => b.score - a.score);
  return found.length ? found[0].address : null;
}

async function showState() {
  if (!window || !server) return;
  const ip = testing ? '127.0.0.1' : localAddress();
  const address = ip && (server.port === PORT ? ip : `${ip}:${server.port}`);
  const state = { status: !ip ? 'no-network' : status, name: identity.name, device, pin: pairing.pin, address, qr: null };
  if (ip) {
    const e = encodeURIComponent;
    state.qr = await QRCode.toDataURL(
      `lantaw://pair?h=${e(ip)}&p=${server.port}&t=${pairing.qrToken}&id=${identity.id}&n=${e(identity.name)}`,
      { width: 440, margin: 2 },
    );
  }
  const text = JSON.stringify(state);
  if (text !== shown && window && !window.isDestroyed()) {
    shown = text;
    window.webContents.send('state', state);
  }
}

function setAwake(on) {
  if (on && awake === null) awake = powerSaveBlocker.start('prevent-display-sleep');
  if (!on && awake !== null) {
    powerSaveBlocker.stop(awake);
    awake = null;
  }
}

function send(channel, value) {
  if (window && !window.isDestroyed()) window.webContents.send(channel, value);
}

function endSession() {
  clearTimeout(giveUp);
  device = null;
  status = 'waiting';
  setAwake(false);
  send('end');
  showState();
}

async function startServer() {
  identity = loadIdentity();
  pairing = new Pairing(identity);
  pairing.onCodeChanged = () => showState();
  server = new SignalingServer({
    id: identity.id, name: identity.name, pairing, port: PORT, host: testing ? '127.0.0.1' : undefined,
  });

  server.on('connected', (name) => {
    clearTimeout(giveUp);
    device = name;
    status = 'connected';
    setAwake(true);
    send('end');
    showState();
    if (window && !testing) {
      if (window.isMinimized()) window.restore();
      window.show();
    }
  });
  server.on('message', (message) => send('signal', message));
  server.on('gone', (onPurpose) => {
    if (onPurpose) {
      endSession();
      return;
    }
    // Give the phone time to reconnect before going back to the start screen.
    status = 'reconnecting';
    send('end');
    showState();
    giveUp = setTimeout(endSession, 20000);
  });

  await server.start();
  if (!testing) {
    // Lets phones find this computer without typing its address.
    bonjour = new Bonjour(undefined, () => {});
    bonjour.publish({ name: identity.name, type: 'lantaw', port: server.port, txt: { id: identity.id } });
  }
}

// Only the portable .exe can replace itself. LANTAW_UPDATE_AS tries it out from the source code.
const program = process.platform === 'win32' ? process.env.PORTABLE_EXECUTABLE_FILE : null;

/** Fetches a new version in the background, ready to install on restart or exit. */
async function lookForUpdate() {
  if (!program || update) return;
  try {
    const found = await updates.check(process.env.LANTAW_UPDATE_AS || app.getVersion());
    if (!found) return;
    const file = `${program}.new`;
    await updates.download(found, file);
    update = { version: found.version, file };
    send('update', update.version);
  } catch (error) {
    // No internet, or a folder we may not write to. Try again later.
    console.warn('Could not update:', error.message);
  }
}

function installUpdate(restart) {
  if (!update || installing) return;
  installing = true;
  updates.swap(program, update.file, restart);
}

function createWindow() {
  window = new BrowserWindow({
    width: 1100,
    height: 700,
    minWidth: 360,
    minHeight: 300,
    show: !testing,
    fullscreen: process.argv.includes('--fullscreen'),
    backgroundColor: '#0D2B45',
    title: 'Lantaw Desktop',
    icon: path.join(__dirname, 'icon.png'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      backgroundThrottling: false,
    },
  });
  window.removeMenu();
  window.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  window.webContents.on('did-finish-load', () => {
    shown = '';
    showState();
    if (update) send('update', update.version);
  });
  window.on('closed', () => { window = null; });
  window.loadFile('index.html');
}

ipcMain.on('signal', (_event, message) => {
  if (server && message && (message.type === 'answer' || message.type === 'ice')) server.send(message);
});
ipcMain.on('disconnect', () => server && server.disconnectSender());
ipcMain.on('update-now', () => {
  if (!update) return;
  installUpdate(true);
  app.quit();
});
ipcMain.on('fullscreen', (_event, on) => {
  if (window) window.setFullScreen(typeof on === 'boolean' ? on : !window.isFullScreen());
});
ipcMain.on('on-top', (_event, on) => window && window.setAlwaysOnTop(Boolean(on)));
ipcMain.handle('autostart', (_event, on) => {
  // Linux has no common way to do this.
  if (process.platform === 'linux' || testing) return null;
  const portable = process.env.PORTABLE_EXECUTABLE_FILE; // the real .exe, not its temporary copy
  const options = portable ? { path: portable, args: ['--fullscreen'] } : { args: ['--fullscreen'] };
  if (typeof on === 'boolean') app.setLoginItemSettings({ ...options, openAtLogin: on });
  return app.getLoginItemSettings(options).openAtLogin;
});

if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', () => window && window.focus());
  app.whenReady().then(async () => {
    try {
      await startServer();
    } catch (error) {
      console.error('Could not start', error);
      const { dialog } = require('electron');
      dialog.showErrorBox('Lantaw', 'Lantaw could not start. Another program may be using it already. Close it and try again.');
      app.quit();
      return;
    }
    createWindow();
    // Redraws the code when it expires, and the address if the Wi-Fi changes.
    setInterval(() => {
      pairing.refreshIfExpired();
      showState();
    }, 5000);
    lookForUpdate();
    setInterval(lookForUpdate, 6 * 60 * 60 * 1000);
  });
  app.on('window-all-closed', () => app.quit());
  app.on('will-quit', () => {
    installUpdate(false);
    if (bonjour) bonjour.destroy();
    if (server) server.stop();
  });
}
