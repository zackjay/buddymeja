'use strict';
// Klien relay Jarvis (long-poll). Peranan: "hub".

const { EventEmitter } = require('events');

class RelayClient extends EventEmitter {
  constructor({ url, token, role = 'hub', log = () => {} }) {
    super();
    this.url = url;
    this.token = token;
    this.role = role;
    this.log = log;
    this.cursor = 0;
    this.running = false;
    this.phoneOnline = false;
    this._out = [];
    this._flushTimer = null;
  }

  headers(extra) {
    return { 'Content-Type': 'application/json', 'X-Jarvis-Token': this.token, 'X-Jarvis-Role': this.role, ...extra };
  }

  async call(action, { method = 'GET', body, query = '', timeoutMs = 15000, headers } = {}) {
    const ctl = new AbortController();
    const t = setTimeout(() => ctl.abort(), timeoutMs);
    try {
      const res = await fetch(`${this.url}?a=${action}${query}`, {
        method,
        headers: this.headers(headers),
        body: body === undefined ? undefined : JSON.stringify(body),
        signal: ctl.signal,
      });
      const text = await res.text();
      let data;
      try { data = JSON.parse(text); } catch { data = { error: 'bad_json', raw: text.slice(0, 200) }; }
      if (!res.ok) { const e = new Error(data.error || `HTTP ${res.status}`); e.status = res.status; e.data = data; throw e; }
      return data;
    } finally {
      clearTimeout(t);
    }
  }

  start() {
    if (this.running) return;
    this.running = true;
    this._loop();
  }

  stop() { this.running = false; }

  async _loop() {
    let backoff = 1000;
    while (this.running) {
      try {
        const r = await this.call('recv', { query: `&after=${this.cursor}&wait=25`, timeoutMs: 45000 });
        backoff = 1000;
        if (r.phone_online !== this.phoneOnline) {
          this.phoneOnline = !!r.phone_online;
          this.emit('presence', this.phoneOnline);
        }
        for (const m of r.msgs || []) {
          if (m.id > this.cursor) this.cursor = m.id;
          try { this.emit('message', m); } catch (e) { this.log('ralat pengendali mesej: ' + e.message); }
        }
      } catch (e) {
        this.log(`relay recv gagal: ${e.message}`);
        if (e.status === 401) this.emit('unauthorized');
        await new Promise((r) => setTimeout(r, backoff));
        backoff = Math.min(backoff * 2, 30000);
      }
    }
  }

  // Hantar mesej ke telefon; digabung dalam tempoh 120 ms.
  send(msg) {
    this._out.push({ ...msg, ts: Date.now() });
    if (!this._flushTimer) this._flushTimer = setTimeout(() => this._flush(), 120);
  }

  async _flush() {
    this._flushTimer = null;
    const batch = this._out.splice(0, 40);
    if (!batch.length) return;
    for (let attempt = 0; attempt < 4; attempt++) {
      try {
        await this.call('send', { method: 'POST', body: { msgs: batch } });
        break;
      } catch (e) {
        this.log(`relay send gagal (${attempt + 1}): ${e.message}`);
        await new Promise((r) => setTimeout(r, 1000 * (attempt + 1)));
      }
    }
    if (this._out.length && !this._flushTimer) this._flushTimer = setTimeout(() => this._flush(), 50);
  }
}

module.exports = { RelayClient };
