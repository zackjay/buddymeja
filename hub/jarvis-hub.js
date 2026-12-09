#!/usr/bin/env node
'use strict';
/*
 * Jarvis Hub — "otak perantara" pada PC devpx.
 *
 *   Telefon (Jarvis app) ⇄ relay jarvis.msims.tech ⇄ Hub ini ⇄ Claude Code (satu sesi per projek)
 *
 * Arahan:
 *   node jarvis-hub.js setup --relay <url> --reg <kunci> [--root C:\ProjectX] [--brain-model sonnet]
 *   node jarvis-hub.js pair        -> kod 6 digit untuk dipadankan di telefon
 *   node jarvis-hub.js             -> jalankan hub
 */

const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const crypto = require('crypto');
const { ClaudeSession, resolveClaude } = require('./lib/claude-session');
const { RelayClient } = require('./lib/relay');
const { listProjects, matchProject } = require('./lib/projects');
const { describeTool, describeAsk, firstSentences, clip } = require('./lib/narrate');
const { openApp, describeApps, CATALOG } = require('./lib/apps');
const { findDesktopMcp, mcpVerdict, buildTask } = require('./lib/print3d');

const VERSION = '0.5.2';
const HOME = process.env.JARVIS_HOME || path.join(os.homedir(), '.jarvis-hub');
const CONFIG = path.join(HOME, 'config.json');
const STATE = path.join(HOME, 'state.json');
const LOG = path.join(HOME, 'hub.log');
fs.mkdirSync(HOME, { recursive: true });

// ---------------------------------------------------------------- log & fail
function log(msg) {
  const line = `[${new Date().toISOString()}] ${msg}`;
  console.log(line);
  try {
    if (fs.existsSync(LOG) && fs.statSync(LOG).size > 2 * 1024 * 1024) fs.renameSync(LOG, LOG + '.1');
    fs.appendFileSync(LOG, line + '\n');
  } catch {}
}

function readJson(p, dflt) {
  try { return JSON.parse(fs.readFileSync(p, 'utf8')); } catch { return dflt; }
}
function writeJson(p, v) {
  fs.writeFileSync(p + '.tmp', JSON.stringify(v, null, 2));
  fs.renameSync(p + '.tmp', p);
}

function argVal(name, dflt) {
  const i = process.argv.indexOf(name);
  return i > 0 && process.argv[i + 1] ? process.argv[i + 1] : dflt;
}

// ---------------------------------------------------------------- arahan CLI
async function cmdSetup() {
  const relayUrl = argVal('--relay');
  const reg = argVal('--reg');
  if (!relayUrl || !reg) {
    console.error('Guna: node jarvis-hub.js setup --relay <url> --reg <kunci> [--root C:\\ProjectX]');
    process.exit(2);
  }
  const old = readJson(CONFIG, {});
  const cfg = {
    relay: relayUrl,
    token: old.token || crypto.randomBytes(32).toString('hex'),
    projectsRoot: argVal('--root', old.projectsRoot || (process.platform === 'win32' ? 'C:\\ProjectX' : path.join(os.homedir(), 'ProjectX'))),
    brainModel: argVal('--brain-model', old.brainModel || 'sonnet'),
    projectModel: old.projectModel || '',
    permissionMode: old.permissionMode || 'acceptEdits',
    port: old.port || 47821,
    claude: argVal('--claude', old.claude || 'claude'),
    speakGapMs: old.speakGapMs || 12000,
  };
  const relay = new RelayClient({ url: cfg.relay, token: cfg.token });
  await relay.call('register', { method: 'POST', body: { token: cfg.token }, headers: { 'X-Jarvis-Reg': reg } });
  writeJson(CONFIG, cfg);
  console.log('Konfigurasi disimpan: ' + CONFIG);
  await cmdPair(cfg);
}

async function cmdPair(cfg) {
  cfg = cfg || readJson(CONFIG, null);
  if (!cfg) { console.error('Belum setup. Jalankan "setup" dahulu.'); process.exit(2); }
  const relay = new RelayClient({ url: cfg.relay, token: cfg.token });
  const ttl = Number(argVal('--ttl', '1800')) || 1800;
  const r = await relay.call('pair_code', { method: 'POST', body: { ttl } });
  const until = new Date(Date.now() + r.expires_in * 1000).toLocaleTimeString('ms-MY', { hour: '2-digit', minute: '2-digit' });
  const msg = `KOD PADANAN JARVIS: ${r.code}  (sah ${Math.round(r.expires_in / 60)} minit, hingga ${until})`;
  console.log('\n  ' + msg + '\n');
  try { fs.writeFileSync(path.join(HOME, 'kod-padanan.txt'), msg + '\n'); } catch {}
  return r.code;
}

// ---------------------------------------------------------------- hub
const BRAIN_PROMPT = () => `Anda ialah Jarvis, pembantu suara peribadi Zack (pengasas MSIMS, Malaysia).
Zack bercakap kepada anda melalui telefon; setiap jawapan anda akan DIBACAKAN dengan suara.
- Jawab dalam Bahasa Melayu santai dan mesra, ringkas: biasanya 1–3 ayat. Tiada markdown, tiada senarai, tiada emoji, tiada laluan fail panjang.
- Anda ialah perantara antara Zack dan Claude Code yang berjalan pada PC devpx. Projek berada dalam folder projek PC (lazimnya C:\\ProjectX).
- Arahan kerja untuk projek (cth "perbaiki grafik di menu utama"): guna hantar_arahan. Tulis semula arahan Zack supaya jelas dan lengkap untuk Claude Code, kekalkan maksud dan skop asalnya, jangan tambah kerja lain. Selepas menghantar, beritahu Zack secara ringkas apa yang anda suruh.
- "Buka projek X" -> buka_projek. "Tutup projek" -> tutup_projek. "Berhenti / stop" ketika Claude bekerja -> hentikan_tugas. Soalan "Claude tengah buat apa?" -> status_pc.
- Jika tiada projek aktif dan Zack beri arahan kerja, tanya projek mana (atau buka projek yang dia sebut).
- Soalan umum (ilmu, nasihat, kira-kira, berita): jawab terus; guna carian web jika perlu maklumat semasa.
- Mesej yang bermula dengan [LAPORAN SISTEM] datang daripada Hub, bukan Zack: ringkaskan hasil kerja Claude Code untuk Zack (apa yang siap, apa yang perlu dia semak, atau masalah). Jangan baca kod.
- Baris <status> di awal mesej Zack ialah keadaan semasa PC; gunakan sebagai konteks, jangan baca kepada Zack.
- "Buka Epic / Unreal / Blender / Bambu Studio" (atau aplikasi lain di PC) -> buka_aplikasi. Untuk "buka projek X dalam Unreal" atau "buka Unreal untuk SimHarvester", isi projek supaya fail .uproject projek itu dibuka. Jangan isi projek jika Zack tidak menyebut projek.
- "Semak / slice model untuk cetak", "model mana yang sedia dicetak", "berapa lama nak cetak X" -> semak_cetakan (lalai folder X3D_PRINT; isi fail jika Zack sebut model tertentu). Semakan ini tidak pernah mula cetak.
- Kelulusan ("lulus"/"tolak") dikendalikan terus oleh telefon; anda tidak perlu menguruskannya.
- Jangan reka status atau hasil. Jika tidak pasti, semak dengan status_pc.
Tarikh hari ini: ${new Date().toLocaleDateString('ms-MY', { weekday: 'long', year: 'numeric', month: 'long', day: 'numeric' })}.`;

const PROJECT_APPEND = `Nota Jarvis: Zack sedang memberi arahan dari jauh melalui suara (aplikasi Jarvis di telefon) dan tidak melihat skrin PC.
Bekerja secara autonomi; jika perlu membuat pilihan kecil, pilih yang munasabah dan nyatakannya. Jangan tunggu jawapan soalan dalam teks — Zack tidak dapat membalas di sini kecuali melalui arahan baharu.
Akhiri setiap tugasan dengan ringkasan pendek dalam Bahasa Melayu: apa yang diubah, fail utama yang terlibat, dan apa yang perlu Zack semak atau uji.`;

const READONLY = new Set(['Read', 'Glob', 'Grep', 'LS', 'NotebookRead', 'WebSearch', 'WebFetch', 'TodoWrite', 'Task', 'Agent',
  'ToolSearch', 'ExitPlanMode', 'EnterPlanMode', 'BashOutput', 'KillShell', 'Skill', 'SlashCommand', 'TaskOutput', 'TaskStop']);
const EDIT_TOOLS = new Set(['Edit', 'MultiEdit', 'Write', 'NotebookEdit']);
const DANGER = /(\brm\s+-\w*[rf]|\brmdir\b|\brd\s+\/s|\bdel\b|\berase\b|Remove-Item|\bformat\b|\bgit\s+(push|reset\s+--hard|clean|checkout\s+--|branch\s+-D|rebase|filter-branch)|\bshutdown\b|\breg\s+(add|delete)\b|Set-ExecutionPolicy|\bnpm\s+publish\b|(curl|wget|iwr|Invoke-WebRequest)[^|]*\|\s*(sh|bash|iex)|Invoke-Expression|\bmkfs|\bdiskpart\b|\btaskkill\b|Stop-Process)/i;
const SAFE_CMD = /^\s*(git\s+(status|diff|log|show|branch|rev-parse|ls-files)\b|ls\b|dir\b|pwd\b|echo\b|cat\b|type\b|where\b|which\b|node\s+(-v|--version)\b|npm\s+(-v|--version|ls)\b|python\s+--version\b|Get-ChildItem\b|Get-Content\b|Test-Path\b)[^;&|<>`$]*$/i;

function isInside(p, dir) {
  const a = path.resolve(dir, String(p));
  const b = path.resolve(dir);
  const ci = process.platform === 'win32';
  const A = ci ? a.toLowerCase() : a, B = ci ? b.toLowerCase() : b;
  return A === B || A.startsWith(B + path.sep);
}

function runHub() {
  const cfg = readJson(CONFIG, null);
  if (!cfg) { log('Belum setup. Jalankan: node jarvis-hub.js setup --relay <url> --reg <kunci>'); process.exit(2); }
  const claude = resolveClaude(cfg.claude);
  if (!claude) { log('Claude Code (claude) tidak dijumpai dalam PATH. Pasang Claude Code dahulu.'); process.exit(3); }
  log(`Jarvis Hub ${VERSION} mula. claude=${claude.cmd} root=${cfg.projectsRoot}`);

  const state = Object.assign({ brainSessionId: null, active: null, autoBash: false }, readJson(STATE, {}));
  const saveState = () => { try { writeJson(STATE, state); } catch (e) { log('simpan state gagal: ' + e.message); } };
  const hubKey = crypto.randomBytes(16).toString('hex');
  const relay = new RelayClient({ url: cfg.relay, token: cfg.token, log });
  const sessions = new Map(); // nama -> { s, name, dir, last, lastSpoken, pendingText, usedContinue }
  const pending = new Map();  // id -> kelulusan menunggu
  let shuttingDown = false;

  // ------------------------------------------------------------ hantar ke telefon
  function sendState() {
    relay.send({
      t: 'state',
      active: state.active,
      busy: !!(state.active && sessions.get(state.active) && sessions.get(state.active).s.busy),
      open: [...sessions.values()].map((x) => ({ name: x.name, busy: x.s.busy })),
      pending: [...pending.values()].map((p) => ({ qid: p.id, project: p.project, text: p.text })),
      autoBash: state.autoBash,
      hub: VERSION,
    });
  }

  function activity(proj, text, weight, kind) {
    const now = Date.now();
    proj.last = text;
    let speak = false;
    if (weight >= 2 && now - proj.lastSpoken > Math.min(cfg.speakGapMs, 6000)) speak = true;
    else if (weight >= 1 && now - proj.lastSpoken > cfg.speakGapMs) speak = true;
    if (speak) proj.lastSpoken = now;
    relay.send({ t: 'activity', project: proj.name, text, speak, kind: kind || 'tool' });
  }

  // ------------------------------------------------------------ otak (Claude Code sebagai Jarvis)
  let brain = null;
  let brainRestarts = 0;
  const brainDir = path.join(HOME, 'otak');
  fs.mkdirSync(brainDir, { recursive: true });
  const mcpPath = path.join(HOME, 'otak-mcp.json');

  function startBrain() {
    writeJson(mcpPath, {
      mcpServers: {
        jarvis: {
          type: 'stdio',
          command: process.execPath,
          args: [path.join(__dirname, 'jarvis-mcp.js')],
          env: { JARVIS_HUB_URL: `http://127.0.0.1:${cfg.port}`, JARVIS_HUB_KEY: hubKey },
        },
      },
    });
    const args = ['--model', cfg.brainModel || 'sonnet', '--system-prompt', BRAIN_PROMPT(), '--mcp-config', mcpPath, '--strict-mcp-config',
      '--tools', 'WebSearch,WebFetch', '--allowedTools', 'mcp__jarvis', 'WebSearch', 'WebFetch'];
    const resumed = !!state.brainSessionId;
    if (resumed) args.push('--resume', state.brainSessionId);
    const s = new ClaudeSession({ name: 'Jarvis', cwd: brainDir, args, claude, env: { MCP_TOOL_TIMEOUT: '120000' } });
    brain = s;
    s.on('init', () => { if (s.sessionId && s.sessionId !== state.brainSessionId) { state.brainSessionId = s.sessionId; saveState(); } });
    s.on('text', (text, sub) => { if (!sub) relay.send({ t: 'reply', text: text.trim() }); });
    s.on('tool_use', (b) => log(`otak -> ${b.name} ${clip(JSON.stringify(b.input), 160)}`));
    s.on('permission', (p) => {
      const ok = p.tool.startsWith('mcp__jarvis__') || p.tool === 'WebSearch' || p.tool === 'WebFetch';
      s.answerPermission(p.requestId, p.toolUseId, ok ? { behavior: 'allow', updatedInput: p.input } : { behavior: 'deny', message: 'Otak Jarvis tidak dibenarkan menggunakan alat ini.' });
    });
    s.on('result', (ev) => {
      if (ev.session_id && ev.session_id !== state.brainSessionId) { state.brainSessionId = ev.session_id; saveState(); }
      if (ev.is_error) {
        const why = String(ev.result || ev.subtype || '');
        log('otak ralat: ' + clip(why, 300));
        const auth = /log ?in|login|auth|credential|api key|unauthori[sz]ed|401/i.test(why);
        relay.send({ t: 'reply', text: auth
          ? 'Claude Code di PC devpx belum log masuk. Sila log masuk dahulu (arahan: claude auth login).'
          : 'Maaf, otak Jarvis tersangkut sebentar. Cuba sekali lagi.' });
        // mula semula proses supaya kelayakan/keadaan baharu digunakan pada mesej seterusnya
        if (brain === s) { brain = null; s.stop(); }
      }
      relay.send({ t: 'brain_idle' });
    });
    s.on('stderr', (l) => log('otak stderr: ' + clip(l, 300)));
    s.on('exit', (code, err) => {
      log(`otak tamat (kod ${code}${err ? ', ' + err : ''})`);
      if (brain !== s || shuttingDown) return; // dihentikan dengan sengaja: dimulakan semula bila perlu
      brain = null;
      if (!s.gotInit && resumed && Date.now() - s.started < 20000) { state.brainSessionId = null; saveState(); }
      brainRestarts++;
      const delay = Math.min(30000, 2000 * brainRestarts);
      setTimeout(() => { if (!brain && !shuttingDown) startBrain(); }, delay);
    });
    s.start();
    setTimeout(() => { if (s.alive) brainRestarts = 0; }, 60000);
    log(`otak dimulakan${resumed ? ' (sambung sesi ' + state.brainSessionId + ')' : ''}`);
  }

  function statusLine() {
    const a = state.active ? sessions.get(state.active) : null;
    const open = [...sessions.keys()].join(', ') || 'tiada';
    return `<status>projek_aktif=${state.active || 'tiada'}; sedang_bekerja=${a && a.s.busy ? 'ya' : 'tidak'}; dibuka=${open}; kelulusan_menunggu=${pending.size}</status>`;
  }

  function toBrain(text) {
    if (!brain || !brain.alive) startBrain();
    brain.send(text);
  }

  // ------------------------------------------------------------ sesi projek
  function findProject(query) {
    const list = listProjects(cfg.projectsRoot);
    if (!list.length) return { error: `Folder projek ${cfg.projectsRoot} kosong atau tidak dijumpai.` };
    const m = matchProject(list, query);
    if (m.best) return { project: m.best };
    if (m.candidates.length) return { error: `Saya tak pasti projek mana untuk "${query}". Calon: ${m.candidates.map((c) => c.name).join(', ')}.` };
    return { error: `Tiada projek bernama "${query}" dalam ${cfg.projectsRoot}.` };
  }

  function startProjectSession(p, { fresh = false, noContinue = false, mcpConfig = null, autoBash = false, print = false } = {}) {
    const args = ['--permission-mode', cfg.permissionMode || 'acceptEdits', '--append-system-prompt', PROJECT_APPEND];
    if (mcpConfig) args.push('--mcp-config', mcpConfig);
    if (cfg.projectModel) args.push('--model', cfg.projectModel);
    const usedContinue = !fresh && !noContinue;
    if (usedContinue) args.push('--continue');
    const s = new ClaudeSession({ name: p.name, cwd: p.dir, args, claude, env: {} });
    const proj = { s, name: p.name, dir: p.dir, last: 'baru dibuka', lastSpoken: 0, usedContinue, queue: [], autoBash, print, opts: { mcpConfig, autoBash, print } };
    sessions.set(p.name, proj);

    s.on('tool_use', (b, sub) => {
      const d = describeTool(b.name, b.input);
      activity(proj, (sub ? '(ejen) ' : '') + d.text, sub ? Math.min(d.weight, 1) : d.weight, 'tool');
    });
    s.on('text', (t, sub) => { if (!sub) activity(proj, firstSentences(t), 1, 'text'); });
    s.on('permission', (req) => onPermission(proj, req));
    s.on('permission_cancel', (rid) => {
      for (const [id, pd] of pending) if (pd.requestId === rid && pd.project === proj.name) { clearTimeout(pd.timer); pending.delete(id); relay.send({ t: 'ask_done', qid: id, allow: null }); }
    });
    s.on('result', (ev, ms) => {
      const ok = !ev.is_error;
      const stopped = !!proj.interrupted; proj.interrupted = false;
      const secs = Math.round((ev.duration_ms || ms || 0) / 1000);
      log(`${proj.name}: selesai ok=${ok} ${secs}s`);
      relay.send({ t: 'done', project: proj.name, ok, text: clip(ev.result || '', 800), secs });
      sendState();
      toBrain(`[LAPORAN SISTEM — bukan daripada Zack] Projek ${proj.name} ${stopped ? 'DIHENTIKAN atas arahan Zack' : ok ? 'selesai' : 'berhenti dengan ralat'} (${secs} saat).\nJawapan akhir Claude Code:\n"""\n${clip(ev.result || ev.subtype || '', 4000)}\n"""\nRingkaskan untuk Zack dalam 1–3 ayat lisan.`);
    });
    s.on('stderr', (l) => log(`${proj.name} stderr: ${clip(l, 300)}`));
    s.on('exit', (code, err) => {
      log(`${proj.name}: sesi tamat (kod ${code}${err ? ', ' + err : ''})`);
      if (sessions.get(proj.name) !== proj) return;
      sessions.delete(proj.name);
      for (const [id, pd] of pending) if (pd.project === proj.name) { clearTimeout(pd.timer); pending.delete(id); relay.send({ t: 'ask_done', qid: id, allow: null }); }
      // --continue gagal kerana tiada perbualan lama -> cuba semula sebagai sesi baharu
      if (proj.usedContinue && !s.gotInit && !proj.closing && Date.now() - s.started < 30000) {
        log(`${proj.name}: tiada perbualan untuk disambung; mula sesi baharu`);
        const np = startProjectSession({ name: proj.name, dir: proj.dir }, { ...proj.opts, noContinue: true });
        for (const q of proj.queue) np.s.send(q);
        return;
      }
      if (!proj.closing) {
        if (state.active === proj.name) { state.active = null; saveState(); }
        relay.send({ t: 'activity', project: proj.name, text: `Sesi ${proj.name} tamat tanpa diduga (kod ${code}).`, speak: true, kind: 'error' });
      }
      sendState();
    });
    s.start();
    return proj;
  }

  function sendToProject(proj, text) {
    proj.queue.push(text);
    if (proj.queue.length > 5) proj.queue.shift();
    proj.s.send(text);
    relay.send({ t: 'activity', project: proj.name, text: 'Mula bekerja: ' + clip(text, 90), speak: false, kind: 'start' });
    sendState();
  }

  // ------------------------------------------------------------ kelulusan
  function onPermission(proj, req) {
    const { tool, input } = req;
    let verdict = 'ask';
    if (READONLY.has(tool)) verdict = 'allow';
    else if (EDIT_TOOLS.has(tool)) {
      const fp = input.file_path || input.notebook_path;
      verdict = fp && isInside(fp, proj.dir) ? 'allow' : 'ask';
    } else if (tool === 'Bash' || tool === 'PowerShell') {
      const c = String(input.command || '');
      if (DANGER.test(c)) verdict = 'ask';
      else if (SAFE_CMD.test(c) || state.autoBash || proj.autoBash) verdict = 'allow';
    } else if (tool.startsWith('mcp__')) {
      if (proj.print) verdict = mcpVerdict(tool);
      else if (state.autoBash) verdict = 'allow';
    }

    if (verdict === 'allow') {
      proj.s.answerPermission(req.requestId, req.toolUseId, { behavior: 'allow', updatedInput: input });
      return;
    }
    const id = crypto.randomBytes(3).toString('hex');
    const text = describeAsk(proj.name, tool, input);
    const pd = { id, project: proj.name, requestId: req.requestId, toolUseId: req.toolUseId, tool, input, text, at: Date.now() };
    pd.timer = setTimeout(() => answer(id, false, 'tamat masa'), 10 * 60 * 1000);
    pending.set(id, pd);
    log(`${proj.name}: minta kelulusan ${tool}: ${clip(JSON.stringify(input), 200)}`);
    relay.send({ t: 'ask', qid: id, project: proj.name, tool, text, detail: clip(input.command || input.file_path || input.url || '', 300) });
    sendState();
  }

  function answer(id, allow, by) {
    let pd = id ? pending.get(id) : null;
    if (!pd && !id) pd = [...pending.values()].sort((a, b) => a.at - b.at)[0];
    if (!pd) return false;
    clearTimeout(pd.timer);
    pending.delete(pd.id);
    const proj = sessions.get(pd.project);
    if (proj) {
      proj.s.answerPermission(pd.requestId, pd.toolUseId, allow
        ? { behavior: 'allow', updatedInput: pd.input }
        : { behavior: 'deny', message: by === 'tamat masa'
          ? 'Zack tidak menjawab permintaan kelulusan ini. Jangan cuba lagi; teruskan tanpa tindakan ini atau berhenti dan laporkan.'
          : 'Zack menolak tindakan ini melalui Jarvis. Jangan cuba lagi; cari cara lain atau berhenti dan laporkan.' });
    }
    log(`${pd.project}: ${pd.tool} ${allow ? 'DILULUSKAN' : 'DITOLAK'} (${by || 'telefon'})`);
    relay.send({ t: 'ask_done', qid: pd.id, allow, by: by || 'telefon' });
    sendState();
    return true;
  }

  // ------------------------------------------------------------ alat otak
  async function tool(name, a) {
    a = a || {};
    switch (name) {
      case 'senarai_projek': {
        const list = listProjects(cfg.projectsRoot);
        if (!list.length) return `Tiada projek dijumpai dalam ${cfg.projectsRoot}.`;
        return `Projek dalam ${cfg.projectsRoot}: ` + list.map((p) => {
          const o = sessions.get(p.name);
          return p.name + (p.name === state.active ? ' [AKTIF]' : '') + (o ? (o.s.busy ? ' [dibuka, sedang bekerja]' : ' [dibuka]') : '');
        }).join(', ') + '.';
      }
      case 'buka_projek': {
        const f = findProject(a.nama);
        if (f.error) return f.error;
        const p = f.project;
        let proj = sessions.get(p.name);
        if (proj && a.sesi_baharu) { proj.closing = true; proj.s.stop(); sessions.delete(p.name); proj = null; }
        let how;
        if (proj && proj.s.alive) how = 'sudah dibuka';
        else { proj = startProjectSession(p, { fresh: !!a.sesi_baharu }); how = a.sesi_baharu ? 'dibuka dengan perbualan baharu' : 'dibuka (menyambung perbualan terakhir dalam folder itu jika ada)'; }
        state.active = p.name; saveState(); sendState();
        relay.send({ t: 'activity', project: p.name, text: `Projek ${p.name} ${how}`, speak: false, kind: 'open' });
        return `Projek ${p.name} ${how}; kini projek aktif. Folder: ${p.dir}`;
      }
      case 'hantar_arahan': {
        let proj;
        if (a.projek) {
          const f = findProject(a.projek);
          if (f.error) return f.error;
          proj = sessions.get(f.project.name) || startProjectSession(f.project);
          state.active = f.project.name; saveState();
        } else {
          if (!state.active) return 'Tiada projek aktif. Tanya Zack projek mana, atau guna buka_projek.';
          proj = sessions.get(state.active);
          if (!proj) {
            const f = findProject(state.active);
            if (f.error) return f.error;
            proj = startProjectSession(f.project);
          }
        }
        if (!a.arahan || !String(a.arahan).trim()) return 'Arahan kosong.';
        const wasBusy = proj.s.busy;
        sendToProject(proj, String(a.arahan));
        return wasBusy
          ? `Projek ${proj.name} masih bekerja; arahan dimasukkan ke giliran dan akan dibuat selepas tugasan semasa.`
          : `Arahan dihantar ke Claude Code dalam projek ${proj.name}. Kemajuan akan dilaporkan kepada Zack secara automatik.`;
      }
      case 'hentikan_tugas': {
        const name2 = a.projek ? (findProject(a.projek).project || {}).name : state.active;
        const proj = name2 && sessions.get(name2);
        if (!proj) return 'Tiada sesi projek yang dibuka untuk dihentikan.';
        if (!proj.s.busy) return `Projek ${proj.name} tidak sedang bekerja.`;
        for (const [id, pd] of pending) if (pd.project === proj.name) answer(id, false, 'dihentikan');
        proj.interrupted = true;
        proj.s.interrupt();
        return `Isyarat henti dihantar ke projek ${proj.name}.`;
      }
      case 'tutup_projek': {
        const name2 = a.projek ? (findProject(a.projek).project || {}).name : state.active;
        const proj = name2 && sessions.get(name2);
        if (!proj) return 'Tiada projek dibuka untuk ditutup.';
        proj.closing = true;
        proj.s.stop();
        sessions.delete(proj.name);
        if (state.active === proj.name) state.active = null;
        saveState(); sendState();
        return `Projek ${proj.name} ditutup. Perbualannya disimpan dan boleh disambung bila dibuka semula.`;
      }
      case 'status_pc': {
        const parts = [];
        parts.push(`Projek aktif: ${state.active || 'tiada'}.`);
        for (const x of sessions.values()) parts.push(`${x.name}: ${x.s.busy ? 'sedang bekerja' : 'menunggu arahan'}; aktiviti terakhir: ${x.last}.`);
        if (!sessions.size) parts.push('Tiada sesi projek dibuka.');
        if (pending.size) parts.push(`Kelulusan menunggu: ${[...pending.values()].map((p) => p.text).join(' | ')}`);
        parts.push(`Mod kelulusan terminal: ${state.autoBash ? 'auto' : 'tanya'}.`);
        return parts.join(' ');
      }
      case 'buka_aplikasi': {
        let project = null;
        if (a.projek) {
          const f = findProject(a.projek);
          if (f.error) return f.error;
          project = f.project;
        }
        const r = openApp({ app: String(a.aplikasi || ''), project, file: a.fail, force: !!a.paksa });
        log('buka_aplikasi: ' + r);
        relay.send({ t: 'activity', project: project ? project.name : 'PC', text: r, speak: false, kind: 'app' });
        return r;
      }
      case 'semak_cetakan': {
        let folder = path.join(cfg.projectsRoot, 'X3D_PRINT');
        if (a.folder) {
          if (path.isAbsolute(a.folder)) folder = a.folder;
          else { const f = findProject(a.folder); if (f.error) return f.error; folder = f.project.dir; }
        }
        if (!fs.existsSync(folder)) return `Folder ${folder} tidak dijumpai.`;
        const name = 'Cetak3D';
        let proj = sessions.get(name);
        const busyNow = proj && proj.s.busy;
        if (!proj || proj.dir !== folder || !proj.s.alive) {
          if (proj) { proj.closing = true; proj.s.stop(); sessions.delete(name); }
          const mcp = findDesktopMcp(/bambu/i);
          let mcpConfig = null;
          if (mcp) {
            mcpConfig = path.join(HOME, 'cetak-mcp.json');
            writeJson(mcpConfig, { mcpServers: { 'bambu-printer': mcp.config } });
            log(`semak_cetakan: guna MCP ${mcp.name} (${mcp.source})`);
          } else log('semak_cetakan: MCP Bambu tidak dijumpai; guna CLI');
          proj = startProjectSession({ name, dir: folder }, { fresh: true, mcpConfig, autoBash: true, print: true });
          proj.mcpName = mcp ? 'bambu-printer' : null;
        }
        const bambu = CATALOG.find((c) => c.key === 'bambu');
        const files = Array.isArray(a.fail) ? a.fail : a.fail ? String(a.fail).split(/\s*,\s*/) : [];
        sendToProject(proj, buildTask({ files, folder, bambuExe: bambu && bambu.find(), hasMcp: !!proj.mcpName, mcpName: proj.mcpName, note: a.nota }));
        return `${busyNow ? 'Semakan sebelum ini masih berjalan; tugasan ini dimasukkan ke giliran. ' : ''}Semakan & slicing dimulakan dalam ${folder}${files.length ? ' untuk ' + files.join(', ') : ' untuk model terbaru'}. Ia tidak akan menghantar apa-apa ke pencetak. Laporan akan dibacakan bila siap.`;
      }
      case 'mod_kelulusan':
        state.autoBash = a.mod === 'auto'; saveState(); sendState();
        return `Mod kelulusan kini "${state.autoBash ? 'auto' : 'tanya'}".`;
      default:
        return { isError: true, text: 'Alat tidak dikenali: ' + name };
    }
  }

  // ------------------------------------------------------------ HTTP localhost (untuk jarvis-mcp.js)
  const server = http.createServer((req, res) => {
    const reply = (code, obj) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); };
    if (req.method === 'GET' && req.url === '/health') return reply(200, { ok: true, v: VERSION });
    if (req.method !== 'POST' || req.url !== '/tool') return reply(404, { error: 'not_found' });
    if (req.headers['x-hub-key'] !== hubKey) return reply(403, { error: 'key' });
    let body = '';
    req.on('data', (d) => { body += d; if (body.length > 100000) req.destroy(); });
    req.on('end', async () => {
      try {
        const { name, args } = JSON.parse(body || '{}');
        const r = await tool(name, args);
        if (typeof r === 'string') reply(200, { text: r });
        else reply(200, r);
      } catch (e) {
        log('ralat alat: ' + e.stack);
        reply(500, { isError: true, text: 'Ralat dalaman hub: ' + e.message });
      }
    });
  });
  server.on('error', (e) => {
    if (e.code === 'EADDRINUSE') { log(`Port ${cfg.port} sedang digunakan — mungkin Jarvis Hub sudah berjalan. Keluar.`); process.exit(0); }
    log('ralat pelayan: ' + e.message);
  });

  // ------------------------------------------------------------ mesej daripada telefon
  relay.on('message', (m) => {
    switch (m.t) {
      case 'hello':
        log(`telefon disambung (app ${m.app || '?'})`);
        sendState();
        break;
      case 'say': {
        const text = String(m.text || '').trim();
        if (!text) break;
        log(`Zack: ${text}`);
        toBrain(`${statusLine()}\n${text}`);
        break;
      }
      case 'decision':
        if (!answer(m.qid || null, !!m.allow, 'telefon')) relay.send({ t: 'reply', text: 'Tiada permintaan kelulusan yang menunggu.' });
        break;
      case 'stop': {
        const proj = state.active && sessions.get(state.active);
        if (proj && proj.s.busy) {
          for (const [id, pd] of pending) if (pd.project === proj.name) answer(id, false, 'dihentikan');
          proj.interrupted = true;
          proj.s.interrupt();
          relay.send({ t: 'reply', text: `Baik, saya hentikan kerja ${proj.name}.` });
        } else relay.send({ t: 'reply', text: 'Tiada kerja yang sedang berjalan.' });
        break;
      }
      case 'reset_brain':
        if (brain) { const b = brain; brain = null; b.stop(); }
        state.brainSessionId = null; saveState();
        startBrain();
        relay.send({ t: 'reply', text: 'Ingatan perbualan Jarvis sudah dikosongkan.' });
        break;
      default:
        log('mesej tidak dikenali: ' + JSON.stringify(m).slice(0, 200));
    }
  });
  relay.on('presence', (on) => log(`telefon ${on ? 'dalam talian' : 'luar talian'}`));
  relay.on('unauthorized', () => log('Relay menolak token hub. Jalankan semula "setup".'));

  server.listen(cfg.port, '127.0.0.1', () => {
    log(`HTTP dalaman di 127.0.0.1:${cfg.port}`);
    relay.start();
    startBrain();
    relay.send({ t: 'hub_online', hub: VERSION });
    sendState();
  });

  const shutdown = () => {
    if (shuttingDown) return;
    shuttingDown = true;
    log('Hub ditutup.');
    relay.stop();
    if (brain) brain.stop();
    for (const x of sessions.values()) { x.closing = true; x.s.stop(); }
    setTimeout(() => process.exit(0), 1500);
  };
  process.on('SIGINT', shutdown);
  process.on('SIGTERM', shutdown);
  process.on('uncaughtException', (e) => log('uncaught: ' + (e.stack || e)));
  process.on('unhandledRejection', (e) => log('unhandled: ' + (e && e.stack || e)));
}

// ---------------------------------------------------------------- main
const sub = process.argv[2];
if (sub === 'setup') cmdSetup().catch((e) => { console.error('Setup gagal: ' + e.message + (e.data ? ' ' + JSON.stringify(e.data) : '')); process.exit(1); });
else if (sub === 'pair') cmdPair().catch((e) => { console.error('Gagal dapatkan kod: ' + e.message); process.exit(1); });
else if (sub === 'apps') console.log(describeApps());
else if (sub === '--version' || sub === '-v') console.log(VERSION);
else runHub();
