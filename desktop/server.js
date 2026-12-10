'use strict';
// The receiving side of the connection, the same as the TV app's
// (core/.../SignalingServer.kt). Lets exactly one authorised phone in at a time;
// nothing from an unauthorised socket reaches the caller.
const { EventEmitter } = require('events');
const { WebSocketServer } = require('ws');
const { randomHex } = require('./pairing');

const VERSION = 1;
const METHODS = ['pin', 'qr', 'remembered'];
const MAX_FRAME_BYTES = 128 * 1024;

function parse(data) {
  try {
    const message = JSON.parse(data.toString());
    return message && typeof message.type === 'string' ? message : null;
  } catch {
    return null;
  }
}

/**
 * Events: 'connected' (deviceName), 'message' (offer, ice or board), 'gone' (onPurpose).
 */
class SignalingServer extends EventEmitter {
  constructor({ id, name, pairing, port = 8765, host, helloTimeoutMs = 10000 }) {
    super();
    Object.assign(this, { id, name, pairing, port, host, helloTimeoutMs });
    this.active = null;
  }

  /** Resolves with the port once listening; rejects if it cannot be opened. */
  start() {
    return new Promise((resolve, reject) => {
      const server = new WebSocketServer({ port: this.port, host: this.host, maxPayload: MAX_FRAME_BYTES });
      server.once('error', reject);
      server.once('listening', () => {
        server.on('error', () => {});
        this.port = server.address().port;
        resolve(this.port);
      });
      server.on('connection', (socket) => this.accept(socket));
      this.server = server;
      // Notice phones that vanished without saying goodbye.
      this.heartbeat = setInterval(() => {
        for (const socket of server.clients) {
          if (!socket.alive) socket.terminate();
          else {
            socket.alive = false;
            socket.ping();
          }
        }
      }, 5000);
    });
  }

  stop() {
    this.disconnectSender();
    clearInterval(this.heartbeat);
    if (this.server) {
      for (const socket of this.server.clients) socket.terminate();
      this.server.close();
    }
  }

  send(message) {
    if (this.active && this.active.readyState === 1) this.active.send(JSON.stringify(message));
  }

  /** The person at the computer pressed Disconnect. */
  disconnectSender() {
    const socket = this.active;
    if (!socket) return;
    this.send({ type: 'bye' });
    this.release(socket, true);
    socket.close();
  }

  accept(socket) {
    socket.alive = true;
    socket.nonce = randomHex(16);
    socket.deviceId = null;
    socket.on('pong', () => { socket.alive = true; });
    socket.on('error', () => {});
    socket.on('close', () => this.release(socket, false));
    socket.on('message', (data) => this.handle(socket, parse(data)));
    socket.send(JSON.stringify({ type: 'challenge', tvId: this.id, tvName: this.name, nonce: socket.nonce, version: VERSION }));
    const timeout = setTimeout(() => { if (!socket.deviceId) socket.close(); }, this.helloTimeoutMs);
    socket.on('close', () => clearTimeout(timeout));
  }

  handle(socket, message) {
    if (!socket.deviceId) {
      const valid = message && message.type === 'hello' && METHODS.includes(message.method) &&
        typeof message.deviceId === 'string' && typeof message.proof === 'string';
      if (valid) this.authenticate(socket, message);
      else socket.close();
      return;
    }
    if (this.active !== socket || !message) return;
    if (message.type === 'bye') {
      this.release(socket, true);
      socket.close();
    } else if (message.type === 'offer' || message.type === 'ice' || message.type === 'board') {
      this.emit('message', message);
    }
  }

  authenticate(socket, hello) {
    const deviceId = hello.deviceId.slice(0, 64);
    // Check "busy" first so a refused phone does not use up the code.
    const result = this.active && this.active.deviceId !== deviceId
      ? { ok: false, reason: 'busy' }
      : this.pairing.authenticate({ ...hello, deviceId }, socket.nonce);
    if (!result.ok) {
      socket.send(JSON.stringify({ type: 'rejected', reason: result.reason }));
      socket.close();
      return;
    }
    socket.deviceId = deviceId;
    const replaced = this.active;
    this.active = socket;
    // The same phone reconnected before its old socket timed out.
    if (replaced) replaced.close();
    socket.send(JSON.stringify({ type: 'welcome', secret: result.secret || '' }));
    this.emit('connected', String(hello.deviceName || 'Phone').slice(0, 40));
  }

  release(socket, onPurpose) {
    if (this.active !== socket) return;
    this.active = null;
    this.emit('gone', onPurpose);
  }
}

module.exports = { SignalingServer };
