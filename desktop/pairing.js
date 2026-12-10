'use strict';
// The same pairing rules as the TV app (core/.../PairingManager.kt):
// the code and QR token expire after 5 minutes and work only once, and five
// wrong tries lock pairing for 30 seconds.
const crypto = require('crypto');

const randomHex = (bytes) => crypto.randomBytes(bytes).toString('hex');
const randomPin = () => String(crypto.randomInt(10000)).padStart(4, '0');

/** Lets a remembered phone prove it knows the secret without sending it again. */
const proof = (secret, nonce) => crypto.createHmac('sha256', secret).update(nonce).digest('hex');

function same(a, b) {
  const x = Buffer.from(String(a));
  const y = Buffer.from(String(b));
  return x.length === y.length && crypto.timingSafeEqual(x, y);
}

class Pairing {
  /** store: { get(deviceId), put(deviceId, secret) } */
  constructor(store, { clock = Date.now, lifetimeMs = 5 * 60000, lockMs = 30000, maxFailures = 5 } = {}) {
    Object.assign(this, { store, clock, lifetimeMs, lockMs, maxFailures });
    this.failures = 0;
    this.lockedUntil = 0;
    this.onCodeChanged = () => {};
    this.newCode();
  }

  newCode() {
    this.pin = randomPin();
    this.qrToken = randomHex(16);
    this.issuedAt = this.clock();
    if (this.onCodeChanged) this.onCodeChanged();
  }

  refreshIfExpired() {
    if (this.clock() - this.issuedAt >= this.lifetimeMs) this.newCode();
  }

  /** Returns { ok: true, secret } or { ok: false, reason }. */
  authenticate(hello, nonce) {
    if (hello.method === 'remembered') {
      const secret = this.store.get(hello.deviceId);
      return secret && same(proof(secret, nonce), hello.proof)
        ? { ok: true, secret: null }
        : { ok: false, reason: 'not_remembered' };
    }
    if (this.clock() < this.lockedUntil) return { ok: false, reason: 'locked' };
    this.refreshIfExpired();

    const expected = hello.method === 'pin' ? this.pin : this.qrToken;
    if (!same(expected, hello.proof)) {
      if (++this.failures >= this.maxFailures) {
        this.failures = 0;
        this.lockedUntil = this.clock() + this.lockMs;
        this.newCode();
        return { ok: false, reason: 'locked' };
      }
      return { ok: false, reason: 'wrong_code' };
    }
    this.failures = 0;
    const secret = randomHex(32);
    this.store.put(hello.deviceId, secret);
    this.newCode();
    return { ok: true, secret };
  }
}

module.exports = { Pairing, proof, randomHex };
