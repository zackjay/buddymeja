'use strict';
// Tukar aktiviti Claude Code kepada ayat Bahasa Melayu yang pendek untuk dipaparkan/dibacakan.

const path = require('path');

function base(p) {
  if (!p) return 'fail';
  return path.basename(String(p).replace(/\\/g, '/'));
}

function clip(s, n) {
  s = String(s || '').replace(/\s+/g, ' ').trim();
  return s.length > n ? s.slice(0, n - 1) + '…' : s;
}

function host(u) {
  try { return new URL(u).hostname; } catch { return clip(u, 40); }
}

// Pulangkan { text, weight } — weight: 0 = rutin (jangan dibaca), 1 = biasa, 2 = penting.
function describeTool(name, input) {
  input = input || {};
  switch (name) {
    case 'Read': return { text: `Membaca ${base(input.file_path)}`, weight: 0 };
    case 'Glob': return { text: `Mencari fail ${clip(input.pattern, 40)}`, weight: 0 };
    case 'Grep': return { text: `Mencari "${clip(input.pattern, 40)}" dalam kod`, weight: 0 };
    case 'LS': return { text: `Melihat folder ${base(input.path)}`, weight: 0 };
    case 'Edit':
    case 'MultiEdit': return { text: `Menyunting ${base(input.file_path)}`, weight: 1 };
    case 'Write': return { text: `Menulis ${base(input.file_path)}`, weight: 1 };
    case 'NotebookEdit': return { text: `Menyunting notebook ${base(input.notebook_path)}`, weight: 1 };
    case 'Bash':
    case 'PowerShell': {
      const what = input.description ? clip(input.description, 70) : clip(input.command, 70);
      return { text: `Menjalankan arahan: ${what}`, weight: 2 };
    }
    case 'WebSearch': return { text: `Mencari di web: ${clip(input.query, 60)}`, weight: 1 };
    case 'WebFetch': return { text: `Membuka laman ${host(input.url)}`, weight: 1 };
    case 'TodoWrite': {
      const todos = Array.isArray(input.todos) ? input.todos : [];
      const cur = todos.find((t) => t.status === 'in_progress');
      const done = todos.filter((t) => t.status === 'completed').length;
      if (cur) return { text: `Tugas ${done + 1}/${todos.length}: ${clip(cur.activeForm || cur.content, 70)}`, weight: 2 };
      return { text: `Menyusun senarai tugas (${todos.length} langkah)`, weight: 1 };
    }
    case 'Task':
    case 'Agent': return { text: `Melancarkan ejen: ${clip(input.description || input.prompt, 60)}`, weight: 2 };
    case 'ExitPlanMode': return { text: 'Pelan sudah siap', weight: 2 };
    default:
      if (name && name.startsWith('mcp__')) {
        const parts = name.split('__');
        return { text: `Menggunakan alat ${parts[2] || name} (${parts[1] || 'MCP'})`, weight: 1 };
      }
      return { text: `Menggunakan ${name}`, weight: 1 };
  }
}

// Teks soalan kelulusan yang dibacakan kepada Zack.
function describeAsk(project, name, input) {
  input = input || {};
  let what;
  switch (name) {
    case 'Bash':
    case 'PowerShell':
      what = 'menjalankan arahan: ' + (input.description ? clip(input.description, 90) : clip(input.command, 90));
      break;
    case 'Edit':
    case 'MultiEdit':
    case 'Write':
      what = `mengubah fail ${base(input.file_path)} di luar folder projek`;
      break;
    case 'WebFetch':
      what = `membuka laman ${host(input.url)}`;
      break;
    default:
      what = `menggunakan ${name}`;
  }
  return `${project} minta kebenaran ${what}. Lulus atau tolak?`;
}

// Ayat pertama (atau dua) daripada teks Claude, untuk paparan aktiviti.
function firstSentences(text, max) {
  const t = String(text || '').replace(/```[\s\S]*?```/g, ' ').replace(/[#*_`>]/g, '').replace(/\s+/g, ' ').trim();
  const m = t.match(/^(.{20,}?[.!?])(\s|$)/);
  return clip(m ? m[1] : t, max || 160);
}

module.exports = { describeTool, describeAsk, firstSentences, clip, base };
