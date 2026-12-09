'use strict';
// Satu proses Claude Code (claude -p) dengan input/output stream-json yang hidup lama.
// Kelulusan alat dijawab oleh hos melalui --permission-prompt-tool stdio (protokol kawalan SDK).

const { spawn } = require('child_process');
const { EventEmitter } = require('events');
const fs = require('fs');
const path = require('path');
const os = require('os');

function isFile(p) {
  try { return fs.statSync(p).isFile(); } catch { return false; }
}

// Cari binari claude. Keutamaan: konfigurasi -> ~/.local/bin -> PATH (exe, kemudian shim .cmd npm).
function resolveClaude(configured) {
  if (configured && configured !== 'claude') return { cmd: configured, pre: [] };
  const win = process.platform === 'win32';
  const home = os.homedir();
  const cands = win
    ? [path.join(home, '.local', 'bin', 'claude.exe')]
    : [path.join(home, '.local', 'bin', 'claude'), path.join(home, '.claude', 'local', 'claude')];
  for (const c of cands) if (isFile(c)) return { cmd: c, pre: [] };
  const dirs = (process.env.PATH || '').split(path.delimiter).filter(Boolean);
  const names = win ? ['claude.exe', 'claude.cmd'] : ['claude'];
  for (const name of names) {
    for (const d of dirs) {
      const p = path.join(d, name);
      if (!isFile(p)) continue;
      if (name.endsWith('.cmd')) {
        const exe = path.join(d, 'node_modules', '@anthropic-ai', 'claude-code', 'bin', 'claude.exe');
        if (isFile(exe)) return { cmd: exe, pre: [] };
        const cli = path.join(d, 'node_modules', '@anthropic-ai', 'claude-code', 'cli.js');
        if (isFile(cli)) return { cmd: process.execPath, pre: [cli] };
        continue;
      }
      return { cmd: p, pre: [] };
    }
  }
  return null;
}

class ClaudeSession extends EventEmitter {
  /**
   * @param {object} o
   * @param {string} o.name      label (nama projek / "otak")
   * @param {string} o.cwd
   * @param {string[]} o.args    argumen tambahan (selepas argumen stream-json asas)
   * @param {{cmd:string,pre:string[]}} o.claude
   * @param {object} [o.env]
   */
  constructor(o) {
    super();
    this.name = o.name;
    this.cwd = o.cwd;
    this.extraArgs = o.args || [];
    this.claude = o.claude;
    this.env = o.env || {};
    this.sessionId = null;
    this.busy = false;
    this.alive = false;
    this.started = 0;
    this.gotInit = false;
    this._buf = '';
    this._reqN = 0;
    this._turnStart = 0;
  }

  start() {
    const args = [
      ...this.claude.pre,
      '-p',
      '--input-format', 'stream-json',
      '--output-format', 'stream-json',
      '--verbose',
      '--permission-prompt-tool', 'stdio',
      ...this.extraArgs,
    ];
    this.started = Date.now();
    this.gotInit = false;
    this.proc = spawn(this.claude.cmd, args, {
      cwd: this.cwd,
      env: { ...process.env, ...this.env },
      stdio: ['pipe', 'pipe', 'pipe'],
      windowsHide: true,
    });
    this.alive = true;
    this.proc.stdout.setEncoding('utf8');
    this.proc.stdout.on('data', (d) => this._onData(d));
    this.proc.stderr.setEncoding('utf8');
    this.proc.stderr.on('data', (d) => {
      for (const line of String(d).split(/\r?\n/)) if (line.trim()) this.emit('stderr', line.trim());
    });
    this.proc.on('error', (e) => { this.alive = false; this.busy = false; this.emit('exit', -1, String(e.message || e)); });
    this.proc.on('exit', (code) => { this.alive = false; this.busy = false; this.emit('exit', code, null); });
    this.proc.stdin.on('error', () => {});
    return this;
  }

  _write(obj) {
    if (!this.alive || !this.proc || !this.proc.stdin.writable) return false;
    this.proc.stdin.write(JSON.stringify(obj) + '\n');
    return true;
  }

  send(text) {
    const ok = this._write({
      type: 'user',
      message: { role: 'user', content: [{ type: 'text', text }] },
      parent_tool_use_id: null,
      session_id: this.sessionId || '',
    });
    if (ok) { this.busy = true; this._turnStart = Date.now(); }
    return ok;
  }

  interrupt() {
    return this._write({ type: 'control_request', request_id: 'jh_' + (++this._reqN), request: { subtype: 'interrupt' } });
  }

  answerPermission(requestId, toolUseId, result) {
    return this._write({
      type: 'control_response',
      response: { subtype: 'success', request_id: requestId, response: { ...result, toolUseID: toolUseId } },
    });
  }

  stop() {
    if (!this.alive) return;
    try { this.proc.stdin.end(); } catch {}
    const p = this.proc;
    setTimeout(() => { try { if (this.alive && p === this.proc) p.kill(); } catch {} }, 4000);
  }

  _onData(d) {
    this._buf += d;
    let i;
    while ((i = this._buf.indexOf('\n')) >= 0) {
      const line = this._buf.slice(0, i).trim();
      this._buf = this._buf.slice(i + 1);
      if (!line) continue;
      let ev;
      try { ev = JSON.parse(line); } catch { this.emit('stderr', line.slice(0, 300)); continue; }
      this._onEvent(ev);
    }
  }

  _onEvent(ev) {
    switch (ev.type) {
      case 'system':
        if (ev.subtype === 'init') {
          this.gotInit = true;
          if (ev.session_id) this.sessionId = ev.session_id;
          this.emit('init', ev);
        }
        break;
      case 'assistant': {
        const content = (ev.message && ev.message.content) || [];
        const sub = ev.parent_tool_use_id || null;
        for (const b of content) {
          if (b.type === 'text' && b.text && b.text.trim()) this.emit('text', b.text, sub);
          else if (b.type === 'tool_use') this.emit('tool_use', b, sub);
        }
        break;
      }
      case 'result':
        this.busy = false;
        if (ev.session_id) this.sessionId = ev.session_id;
        this.emit('result', ev, Date.now() - this._turnStart);
        break;
      case 'control_request': {
        const r = ev.request || {};
        if (r.subtype === 'can_use_tool') {
          this.emit('permission', { requestId: ev.request_id, toolUseId: r.tool_use_id, tool: r.tool_name, input: r.input || {}, raw: r });
        } else {
          this._write({ type: 'control_response', response: { subtype: 'error', request_id: ev.request_id, error: 'Tidak disokong oleh Jarvis Hub: ' + r.subtype } });
        }
        break;
      }
      case 'control_cancel_request':
        this.emit('permission_cancel', ev.request_id);
        break;
      default:
        break;
    }
  }
}

module.exports = { ClaudeSession, resolveClaude };
