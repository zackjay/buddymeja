'use strict';
// Senarai projek dalam folder akar (cth C:\ProjectX) dan padanan nama yang disebut secara lisan.

const fs = require('fs');
const path = require('path');

const MARKERS = ['.git', 'CLAUDE.md', 'package.json', 'index.html', '.claude', 'Source', 'Content'];

function hasMarker(dir) {
  try {
    const items = fs.readdirSync(dir);
    if (items.some((n) => n.endsWith('.uproject') || n.endsWith('.sln'))) return true;
    return MARKERS.some((m) => items.includes(m));
  } catch { return false; }
}

function subdirs(dir) {
  try {
    return fs.readdirSync(dir, { withFileTypes: true })
      .filter((d) => d.isDirectory() && !d.name.startsWith('.') && !d.name.startsWith('_') && !d.name.startsWith('$'))
      .map((d) => path.join(dir, d.name));
  } catch { return []; }
}

// Projek = folder tahap 1; jika folder tahap 1 nampak seperti kategori (tiada penanda projek
// dan ada subfolder), subfolder tahap 2 turut disenaraikan.
function listProjects(root) {
  const out = [];
  for (const d of subdirs(root)) {
    out.push({ name: path.basename(d), dir: d });
    if (!hasMarker(d)) {
      for (const s of subdirs(d)) {
        if (hasMarker(s)) out.push({ name: path.basename(s), dir: s, group: path.basename(d) });
      }
    }
  }
  return out;
}

function norm(s) {
  return String(s || '').toLowerCase()
    .replace(/\bprojek\b|\bproject\b/g, '')
    .replace(/[^a-z0-9]/g, '');
}

function lev(a, b) {
  const m = a.length, n = b.length;
  if (!m) return n; if (!n) return m;
  let prev = Array.from({ length: n + 1 }, (_, j) => j);
  for (let i = 1; i <= m; i++) {
    const cur = [i];
    for (let j = 1; j <= n; j++) {
      cur[j] = Math.min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1));
    }
    prev = cur;
  }
  return prev[n];
}

function score(query, name) {
  const q = norm(query), n = norm(name);
  if (!q || !n) return 0;
  if (q === n) return 100;
  if (n.startsWith(q) || q.startsWith(n)) return 85;
  if (n.includes(q) || q.includes(n)) return 75;
  const d = lev(q, n);
  return Math.round(Math.max(0, 1 - d / Math.max(q.length, n.length)) * 70);
}

// Pulangkan { best, candidates } — best null jika tiada padanan yang yakin.
function matchProject(projects, query) {
  const ranked = projects
    .map((p) => ({ ...p, score: score(query, p.name) }))
    .sort((a, b) => b.score - a.score);
  const top = ranked[0];
  const second = ranked[1];
  const confident = top && top.score >= 50 && (!second || top.score - second.score >= 8 || top.score === 100);
  return { best: confident ? top : null, candidates: ranked.slice(0, 4).filter((r) => r.score >= 30) };
}

module.exports = { listProjects, matchProject, norm, score };
