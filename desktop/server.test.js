'use strict';
const test = require('node:test');
const assert = require('node:assert');
const { WebSocket } = require('ws');
const { Pairing, proof } = require('./pairing');
const { SignalingServer } = require('./server');

function memoryStore() {
  const map = new Map();
  return { get: (id) => map.get(id), put: (id, secret) => map.set(id, secret) };
}

async function start() {
  const pairing = new Pairing(memoryStore());
  const server = new SignalingServer({ id: 'pc1', name: 'My PC', pairing, port: 0, host: '127.0.0.1' });
  const port = await server.start();
  return { pairing, server, port };
}

/** A pretend phone: collects what the server says. */
function phone(port) {
  const socket = new WebSocket(`ws://127.0.0.1:${port}`);
  const queue = [];
  let wake = () => {};
  socket.on('message', (data) => { queue.push(JSON.parse(data)); wake(); });
  return {
    socket,
    async next() {
      while (!queue.length) await new Promise((resolve) => { wake = resolve; });
      return queue.shift();
    },
    send(message) { socket.send(JSON.stringify(message)); },
  };
}

const hello = (method, value, deviceId = 'phone1') =>
  ({ type: 'hello', deviceId, deviceName: 'Pixel', method, proof: value });

// The value the Android app computes for this input (Secrets.proof in Protocol.kt).
test('proof matches HMAC-SHA256 as hex', () => {
  assert.strictEqual(proof('key', 'The quick brown fox jumps over the lazy dog'),
    'f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8');
});

test('pairs with the code, passes messages on, and remembers the phone', async () => {
  const { pairing, server, port } = await start();
  try {
    const first = phone(port);
    assert.strictEqual((await first.next()).tvName, 'My PC');
    const connected = new Promise((resolve) => server.once('connected', resolve));
    first.send(hello('pin', pairing.pin));
    const welcome = await first.next();
    assert.strictEqual(welcome.type, 'welcome');
    assert.strictEqual(await connected, 'Pixel');

    const offered = new Promise((resolve) => server.once('message', resolve));
    first.send({ type: 'offer', sdp: 'x' });
    assert.strictEqual((await offered).sdp, 'x');

    const gone = new Promise((resolve) => server.once('gone', resolve));
    first.send({ type: 'bye' });
    assert.strictEqual(await gone, true);

    const again = phone(port);
    const challenge = await again.next();
    again.send(hello('remembered', proof(welcome.secret, challenge.nonce)));
    assert.strictEqual((await again.next()).type, 'welcome');
  } finally {
    server.stop();
  }
});

test('a code works once, and wrong codes lock pairing', async () => {
  const { pairing, server, port } = await start();
  try {
    const used = pairing.pin;
    const first = phone(port);
    await first.next();
    first.send(hello('pin', used));
    await first.next();
    first.send({ type: 'bye' });
    await new Promise((resolve) => server.once('gone', resolve));
    assert.notStrictEqual(pairing.pin, used);

    const reasons = [];
    for (let i = 0; i < 5; i++) {
      const p = phone(port);
      await p.next();
      p.send(hello('pin', 'nope'));
      reasons.push((await p.next()).reason);
    }
    assert.deepStrictEqual(reasons, ['wrong_code', 'wrong_code', 'wrong_code', 'wrong_code', 'locked']);
  } finally {
    server.stop();
  }
});

test('a second phone is told the computer is busy, without using up the code', async () => {
  const { pairing, server, port } = await start();
  try {
    const first = phone(port);
    await first.next();
    first.send(hello('pin', pairing.pin));
    await first.next();

    const code = pairing.pin;
    const second = phone(port);
    await second.next();
    second.send(hello('pin', code, 'phone2'));
    assert.strictEqual((await second.next()).reason, 'busy');
    assert.strictEqual(pairing.pin, code);
  } finally {
    server.stop();
  }
});

test('classroom messages reach the screen', async () => {
  const { pairing, server, port } = await start();
  try {
    const p = phone(port);
    await p.next();
    p.send(hello('pin', pairing.pin));
    await p.next();
    const received = new Promise((resolve) => server.once('message', resolve));
    p.send({ type: 'board', op: 'blank', on: true });
    assert.strictEqual((await received).op, 'blank');
  } finally {
    server.stop();
  }
});

test("board.js is the same as the browser receiver's", () => {
  const fs = require('node:fs');
  const path = require('node:path');
  const read = (file) => fs.readFileSync(path.join(__dirname, file), 'utf8').replace(/\r\n/g, '\n');
  assert.strictEqual(read('board.js'), read('../sender/src/main/assets/web/board.js'));
});

test('nothing gets through before pairing', async () => {
  const { server, port } = await start();
  try {
    let leaked = false;
    server.on('message', () => { leaked = true; });
    const p = phone(port);
    await p.next();
    p.send({ type: 'offer', sdp: 'x' });
    await new Promise((resolve) => p.socket.on('close', resolve));
    assert.strictEqual(leaked, false);
  } finally {
    server.stop();
  }
});
