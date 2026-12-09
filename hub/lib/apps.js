'use strict';
// Cari dan buka aplikasi desktop pada PC (Windows): Epic Games Launcher, Unreal Editor, Blender,
// Bambu Studio, dan mana-mana pintasan dalam Start Menu.

const fs = require('fs');
const os = require('os');
const path = require('path');
const { spawn, execFileSync } = require('child_process');
const { norm, score } = require('./projects');

const ENV = process.env;
const PF = ENV.ProgramFiles || 'C:\\Program Files';
const PF86 = ENV['ProgramFiles(x86)'] || 'C:\\Program Files (x86)';
const PD = ENV.ProgramData || 'C:\\ProgramData';
const LAD = ENV.LOCALAPPDATA || path.join(os.homedir(), 'AppData', 'Local');
const AD = ENV.APPDATA || path.join(os.homedir(), 'AppData', 'Roaming');

const exists = (p) => { try { return fs.statSync(p).isFile(); } catch { return false; } };
const isDir = (p) => { try { return fs.statSync(p).isDirectory(); } catch { return false; } };
const ls = (d) => { try { return fs.readdirSync(d); } catch { return []; } };

// Bandingkan versi "5.8" vs "5.10"
function verCmp(a, b) {
  const pa = String(a).split(/[^0-9]+/).filter(Boolean).map(Number);
  const pb = String(b).split(/[^0-9]+/).filter(Boolean).map(Number);
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const d = (pa[i] || 0) - (pb[i] || 0);
    if (d) return d;
  }
  return 0;
}

// ------------------------------------------------------------ Start Menu
function startMenuShortcuts() {
  const roots = [path.join(PD, 'Microsoft', 'Windows', 'Start Menu', 'Programs'), path.join(AD, 'Microsoft', 'Windows', 'Start Menu', 'Programs')];
  const out = [];
  const walk = (d, depth) => {
    for (const n of ls(d)) {
      const p = path.join(d, n);
      if (n.toLowerCase().endsWith('.lnk') || n.toLowerCase().endsWith('.url')) out.push({ name: n.replace(/\.(lnk|url)$/i, ''), path: p });
      else if (depth < 3 && isDir(p)) walk(p, depth + 1);
    }
  };
  roots.forEach((r) => walk(r, 0));
  return out.filter((s) => !/uninstall|nyahpasang|readme|help|website|documentation/i.test(s.name));
}

// ------------------------------------------------------------ Unreal
function unrealEngines() {
  const found = new Map(); // versi -> { version, dir, exe }
  const add = (dir, version) => {
    const exe = path.join(dir, 'Engine', 'Binaries', 'Win64', 'UnrealEditor.exe');
    if (exists(exe)) found.set(path.resolve(dir).toLowerCase(), { version, dir, exe });
  };
  // Senarai rasmi Epic Launcher
  try {
    const dat = JSON.parse(fs.readFileSync(path.join(PD, 'Epic', 'UnrealEngineLauncher', 'LauncherInstalled.dat'), 'utf8'));
    for (const it of dat.InstallationList || []) {
      if (/^UE_/i.test(it.AppName || '')) add(it.InstallLocation, (it.AppName || '').replace(/^UE_/i, ''));
    }
  } catch {}
  // Lokasi lazim
  for (const base of [path.join(PF, 'Epic Games'), path.join(PF86, 'Epic Games'), 'C:\\Epic Games', 'D:\\Epic Games', 'D:\\Program Files\\Epic Games', 'E:\\Epic Games']) {
    for (const n of ls(base)) if (/^UE_\d/i.test(n)) add(path.join(base, n), n.replace(/^UE_/i, ''));
  }
  // Binaan sumber berdaftar (HKCU\Software\Epic Games\Unreal Engine\Builds)
  if (process.platform === 'win32') {
    try {
      const outp = execFileSync('reg', ['query', 'HKCU\\Software\\Epic Games\\Unreal Engine\\Builds'], { encoding: 'utf8', windowsHide: true, timeout: 5000 });
      for (const line of outp.split(/\r?\n/)) {
        const m = line.match(/^\s+(\S+)\s+REG_SZ\s+(.+)$/);
        if (m) add(m[2].trim(), m[1]);
      }
    } catch {}
  }
  return [...found.values()].sort((a, b) => verCmp(b.version, a.version));
}

function findUproject(dir) {
  const top = ls(dir).filter((n) => n.toLowerCase().endsWith('.uproject')).map((n) => path.join(dir, n));
  if (top.length) return top[0];
  for (const n of ls(dir)) {
    const sub = path.join(dir, n);
    if (n.startsWith('.') || !isDir(sub)) continue;
    const f = ls(sub).find((x) => x.toLowerCase().endsWith('.uproject'));
    if (f) return path.join(sub, f);
  }
  return null;
}

function engineFor(uproject, engines) {
  let assoc = '';
  try { assoc = String(JSON.parse(fs.readFileSync(uproject, 'utf8')).EngineAssociation || ''); } catch {}
  if (assoc) {
    const e = engines.find((x) => x.version.toLowerCase() === assoc.toLowerCase())
      || engines.find((x) => x.version.startsWith(assoc + '.') || assoc.startsWith(x.version));
    if (e) return { engine: e, assoc };
  }
  return { engine: engines[0] || null, assoc };
}

// ------------------------------------------------------------ katalog aplikasi
function firstExisting(list) { return list.find(exists) || null; }

function newestIn(base, pattern, exeName) {
  const dirs = ls(base).filter((n) => pattern.test(n)).sort((a, b) => verCmp(b, a));
  for (const d of dirs) { const p = path.join(base, d, exeName); if (exists(p)) return p; }
  return null;
}

const CATALOG = [
  {
    key: 'epic', label: 'Epic Games Launcher', process: 'EpicGamesLauncher.exe',
    aliases: ['epic', 'epic games', 'epic launcher', 'epic games launcher', 'launcher epic'],
    find: () => firstExisting([
      path.join(PF86, 'Epic Games', 'Launcher', 'Portal', 'Binaries', 'Win64', 'EpicGamesLauncher.exe'),
      path.join(PF, 'Epic Games', 'Launcher', 'Portal', 'Binaries', 'Win64', 'EpicGamesLauncher.exe'),
      path.join(PF86, 'Epic Games', 'Launcher', 'Portal', 'Binaries', 'Win32', 'EpicGamesLauncher.exe'),
      path.join(LAD, 'Epic Games', 'Launcher', 'EpicGamesLauncher.exe'),
    ]),
    fileExt: [],
  },
  {
    key: 'unreal', label: 'Unreal Editor', process: 'UnrealEditor.exe',
    aliases: ['unreal', 'unreal engine', 'unreal editor', 'ue', 'ue5', 'unreal engine 5', 'enjin unreal'],
    find: () => (unrealEngines()[0] || {}).exe || null,
    fileExt: ['.uproject'],
  },
  {
    key: 'blender', label: 'Blender', process: 'blender.exe',
    aliases: ['blender', 'blender 3d'],
    find: () => newestIn(path.join(PF, 'Blender Foundation'), /^Blender/i, 'blender.exe')
      || firstExisting([path.join(PF, 'Steam', 'steamapps', 'common', 'Blender', 'blender.exe'), path.join(PF86, 'Steam', 'steamapps', 'common', 'Blender', 'blender.exe')]),
    fileExt: ['.blend', '.fbx', '.obj', '.glb', '.gltf'],
  },
  {
    key: 'bambu', label: 'Bambu Studio', process: 'bambu-studio.exe',
    aliases: ['bambu', 'bambu studio', 'bambu lab', 'bambulab', 'bambu lab studio', 'bambulab studio', 'slicer'],
    find: () => firstExisting([path.join(PF, 'Bambu Studio', 'bambu-studio.exe'), path.join(PF86, 'Bambu Studio', 'bambu-studio.exe')]),
    fileExt: ['.3mf', '.stl', '.step', '.stp', '.obj'],
  },
];

function catalogMatch(query) {
  const q = norm(query);
  let best = null;
  for (const app of CATALOG) {
    for (const a of app.aliases) {
      const s = score(q, a);
      if (!best || s > best.s) best = { app, s };
    }
  }
  return best && best.s >= 70 ? best.app : null;
}

// ------------------------------------------------------------ pelancaran
function launch(file, args, cwd) {
  const child = spawn(file, args || [], { cwd: cwd || path.dirname(file), detached: true, stdio: 'ignore', windowsHide: false });
  child.on('error', () => {});
  child.unref();
}

function shellOpen(target) {
  // explorer.exe membuka pintasan .lnk, protokol atau fail mengikut persatuan Windows
  const child = spawn('explorer.exe', [target], { detached: true, stdio: 'ignore' });
  child.on('error', () => {});
  child.unref();
}

function running(processName) {
  if (process.platform !== 'win32' || !processName) return false;
  try {
    const out = execFileSync('tasklist', ['/FI', `IMAGENAME eq ${processName}`, '/FO', 'CSV', '/NH'], { encoding: 'utf8', windowsHide: true, timeout: 5000 });
    return out.toLowerCase().includes(processName.toLowerCase());
  } catch { return false; }
}

/**
 * Buka aplikasi.
 * @param {object} o
 * @param {string} o.app          nama aplikasi seperti disebut
 * @param {{name:string,dir:string}|null} o.project  projek (pilihan)
 * @param {string} [o.file]       fail dalam projek (pilihan, relatif kepada folder projek)
 * @param {boolean} [o.force]     buka walaupun sudah berjalan
 * @returns {string} ayat untuk otak/Zack
 */
function openApp({ app, project, file, force }) {
  if (process.platform !== 'win32') return 'Membuka aplikasi hanya disokong pada Windows.';
  const cat = catalogMatch(app);

  // Unreal + projek: buka .uproject dengan enjin yang betul
  if (cat && cat.key === 'unreal' && (project || file)) {
    let up = file && project ? path.resolve(project.dir, file) : project ? findUproject(project.dir) : null;
    if (!up || !exists(up)) return `Tiada fail .uproject dijumpai dalam ${project ? project.name : 'folder itu'}.`;
    if (!force && running('UnrealEditor.exe')) {
      return `Unreal Editor sudah berjalan. Saya tidak buka satu lagi supaya projek tidak terbuka dua kali; minta "buka juga" jika memang perlu.`;
    }
    const engines = unrealEngines();
    const { engine, assoc } = engineFor(up, engines);
    if (engine) {
      launch(engine.exe, [up], path.dirname(up));
      return `Unreal Editor ${engine.version} sedang dibuka dengan ${path.basename(up)}${assoc && engine.version !== assoc ? ` (projek minta ${assoc})` : ''}. Biasanya ambil 1–3 minit.`;
    }
    shellOpen(up);
    return `Membuka ${path.basename(up)} melalui Windows (enjin Unreal tidak dijumpai secara terus).`;
  }

  if (cat) {
    const exe = cat.find();
    let target = null;
    if (file) {
      target = project ? path.resolve(project.dir, file) : path.resolve(file);
      if (!exists(target)) return `Fail ${file} tidak dijumpai${project ? ' dalam ' + project.name : ''}.`;
    }
    if (!exe) {
      const sc = startMenuShortcuts().map((s) => ({ ...s, s: Math.max(...cat.aliases.map((a) => score(a, s.name))) })).sort((a, b) => b.s - a.s)[0];
      if (sc && sc.s >= 70) { shellOpen(sc.path); return `${cat.label} sedang dibuka.`; }
      if (cat.key === 'epic') { shellOpen('com.epicgames.launcher://'); return 'Epic Games Launcher sedang dibuka.'; }
      return `${cat.label} tidak dijumpai pada PC ini.`;
    }
    const already = running(cat.process);
    if (already && !target && !force) {
      launch(exe, []); // kebanyakan aplikasi hanya akan menonjolkan tetingkap sedia ada
      return `${cat.label} sudah berjalan; saya bawa ke depan.`;
    }
    launch(exe, target ? [target] : []);
    return `${cat.label} sedang dibuka${target ? ' dengan ' + path.basename(target) : ''}.`;
  }

  // Lain-lain: cari pintasan Start Menu
  const list = startMenuShortcuts().map((s) => ({ ...s, s: score(app, s.name) })).sort((a, b) => b.s - a.s);
  if (list[0] && list[0].s >= 70) {
    shellOpen(list[0].path);
    return `${list[0].name} sedang dibuka.`;
  }
  const cands = list.filter((x) => x.s >= 40).slice(0, 3).map((x) => x.name);
  return `Saya tidak jumpa aplikasi "${app}".${cands.length ? ' Mungkin: ' + cands.join(', ') + '?' : ''}`;
}

// Ringkasan untuk diagnostik ("node jarvis-hub.js apps")
function describeApps() {
  const lines = [];
  for (const c of CATALOG) lines.push(`${c.label}: ${c.find() || 'TIDAK DIJUMPAI (guna Start Menu jika ada)'}`);
  const eng = unrealEngines();
  lines.push('Enjin Unreal: ' + (eng.length ? eng.map((e) => `${e.version} -> ${e.exe}`).join(' | ') : 'tiada'));
  const sm = startMenuShortcuts();
  lines.push(`Pintasan Start Menu: ${sm.length}`);
  for (const k of ['epic', 'unreal', 'blender', 'bambu']) {
    const m = sm.filter((s) => norm(s.name).includes(k)).map((s) => s.name);
    if (m.length) lines.push(`  ${k}: ${m.slice(0, 4).join(', ')}`);
  }
  return lines.join('\n');
}

module.exports = { openApp, describeApps, unrealEngines, findUproject, catalogMatch, verCmp, CATALOG };
