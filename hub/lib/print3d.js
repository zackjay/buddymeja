'use strict';
// Semakan & slicing model 3D untuk Jarvis: cari pelayan MCP Bambu daripada Claude Desktop
// dan bina arahan tugasan untuk sesi Claude Code "Cetak3D".

const fs = require('fs');
const os = require('os');
const path = require('path');

const AD = process.env.APPDATA || path.join(os.homedir(), 'AppData', 'Roaming');
const CLAUDE_DIR = path.join(AD, 'Claude');

function readJson(p) { try { return JSON.parse(fs.readFileSync(p, 'utf8')); } catch { return null; } }

function subst(v, vars) {
  if (typeof v === 'string') return v.replace(/\$\{([^}]+)\}/g, (m, k) => (k in vars ? String(vars[k]) : m));
  if (Array.isArray(v)) return v.map((x) => subst(x, vars));
  if (v && typeof v === 'object') { const o = {}; for (const k of Object.keys(v)) o[k] = subst(v[k], vars); return o; }
  return v;
}

/** Cari konfigurasi pelayan MCP (cth bambu-printer) yang dipasang dalam Claude Desktop. */
function findDesktopMcp(re = /bambu/i) {
  // 1) claude_desktop_config.json
  const cfg = readJson(path.join(CLAUDE_DIR, 'claude_desktop_config.json'));
  if (cfg && cfg.mcpServers) {
    for (const [name, c] of Object.entries(cfg.mcpServers)) {
      if (re.test(name) && c && c.command) return { name, source: 'config', config: { type: 'stdio', command: c.command, args: c.args || [], env: c.env || {} } };
    }
  }
  // 2) Sambungan Desktop (.mcpb)
  const extRoot = path.join(CLAUDE_DIR, 'Claude Extensions');
  let dirs = [];
  try { dirs = fs.readdirSync(extRoot); } catch {}
  for (const id of dirs) {
    const dir = path.join(extRoot, id);
    const man = readJson(path.join(dir, 'manifest.json'));
    if (!man || !(re.test(id) || re.test(man.name || '') || re.test(man.display_name || ''))) continue;
    const mc = man.server && man.server.mcp_config;
    if (!mc || !mc.command) continue;
    const settings = readJson(path.join(CLAUDE_DIR, 'Claude Extensions Settings', id + '.json')) || {};
    if (settings.isEnabled === false) continue;
    const vars = { __dirname: dir, HOME: os.homedir(), pathSeparator: path.sep, '/': path.sep };
    const uc = man.user_config || {};
    for (const k of Object.keys(uc)) if (uc[k] && uc[k].default !== undefined) vars['user_config.' + k] = Array.isArray(uc[k].default) ? uc[k].default.join(',') : uc[k].default;
    for (const [k, v] of Object.entries(settings.userConfig || {})) vars['user_config.' + k] = Array.isArray(v) ? v.join(',') : v;
    const c = subst(mc, vars);
    return { name: man.name || id, source: 'extension', config: { type: 'stdio', command: c.command, args: c.args || [], env: c.env || {} } };
  }
  return null;
}

// Alat MCP Bambu yang selamat diluluskan automatik (baca / slice / semak). Lain-lain ditanya kepada Zack.
const SAFE_MCP = /(slice|inspect|__get_|__list_|_info\b|info$|analy|status|guidance|assess|self_check|diagnostics|discover|propose|resolve_3mf|templates|check_fit|part_meshes|printability|measure|validate|version|health)/i;
const NEVER_AUTO = /(start_print|print_3mf|print_collar|upload|cancel|pause|resume|delete|set_|clear_hms|skip_objects|reread|x2d_native|print_route|network_call|bambu_connect_import)/i;

function mcpVerdict(tool) {
  if (NEVER_AUTO.test(tool)) return 'ask';
  if (SAFE_MCP.test(tool)) return 'allow';
  return 'ask';
}

function stamp() {
  const d = new Date();
  const p = (n) => String(n).padStart(2, '0');
  return `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}-${p(d.getHours())}${p(d.getMinutes())}`;
}

function buildTask({ files, folder, bambuExe, hasMcp, mcpName, note }) {
  const st = stamp();
  const out = `_jarvis_slice\\${st}`;
  const which = files && files.length
    ? 'Model yang diminta: ' + files.join(', ') + ' (cari dalam folder ini atau subfoldernya; padanan nama separa dibenarkan).'
    : 'Model: fail .3mf/.stl/.step dalam folder ini yang paling baru diubah dan belum ada laporan dalam _jarvis_slice (maksimum 5). Abaikan pendua seperti nama_1.stl jika versi tanpa _1 sama.';
  return `TUGAS JARVIS — SEMAK & SLICE MODEL 3D (pencetak Bambu Lab P1S, plat 256 x 256 x 256 mm, lalai PLA).
${which}
Folder kerja: ${folder}
Bambu Studio: ${bambuExe || 'C:\\Program Files\\Bambu Studio\\bambu-studio.exe'}
${hasMcp ? `Alat MCP "${mcpName}" tersedia (slice_stl, slice_with_template, inspect_print_file, get_stl_info, dll.) — utamakan alat ini untuk slicing dan pemeriksaan.` : 'Tiada alat MCP Bambu; guna CLI Bambu Studio (cth --slice 0 --outputdir <dir> --export-3mf <fail>; untuk STL guna --load-settings profil P1S 0.20mm Standard dan --load-filaments Bambu PLA Basic dari folder profil sistem Bambu Studio). Jika CLI tidak memberi output, semak kod keluar dan log.'}

Peraturan:
1. JANGAN ubah atau padam fail asal. Semua output dalam ${out}\\.
2. JANGAN hantar ke pencetak, jangan muat naik, jangan mula/jeda/batal cetakan.
3. Untuk setiap model: (a) semak geometri — saiz muat plat, mesh tertutup/manifold, bahagian terapung, overhang besar yang perlu sokongan, dinding terlalu nipis; (b) slice (fail .3mf projek: guna tetapan dalam fail); (c) dapatkan anggaran masa cetak, berat dan panjang filamen, bilangan plat, serta semua amaran/ralat slicer.
4. Tulis laporan ${out}\\laporan.md (jadual: model, status OK/PERLU PERHATIAN/GAGAL, masa, filamen g, isu, cadangan).
${note ? '5. Nota daripada Zack: ' + note + '\n' : ''}
Akhiri dengan ringkasan Bahasa Melayu yang sesuai dibacakan: bagi setiap model — status, masa cetak, berat filamen, isu utama dan cadangan pembetulan; kemudian jumlah masa dan filamen.`;
}

module.exports = { findDesktopMcp, mcpVerdict, buildTask };
