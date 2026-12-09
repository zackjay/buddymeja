#!/usr/bin/env node
'use strict';
// Pelayan MCP (stdio) untuk "otak" Jarvis. Setiap alat diteruskan ke Jarvis Hub melalui HTTP localhost.

const HUB = process.env.JARVIS_HUB_URL || 'http://127.0.0.1:47821';
const KEY = process.env.JARVIS_HUB_KEY || '';

const TOOLS = [
  {
    name: 'senarai_projek',
    description: 'Senaraikan projek dalam folder projek PC devpx (cth C:\\ProjectX), berserta projek yang sedang dibuka/aktif dan sama ada ia sedang bekerja.',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  },
  {
    name: 'buka_projek',
    description: 'Buka (atau tukar ke) projek dan jadikannya projek aktif. Secara lalai menyambung perbualan Claude Code terakhir dalam folder projek itu; set sesi_baharu=true untuk mula perbualan baharu. Nama boleh separa/lisan, cth "sim harvester".',
    inputSchema: {
      type: 'object',
      properties: {
        nama: { type: 'string', description: 'Nama projek seperti disebut Zack' },
        sesi_baharu: { type: 'boolean', description: 'Mula perbualan baharu (bukan sambung yang lama)' },
      },
      required: ['nama'],
      additionalProperties: false,
    },
  },
  {
    name: 'hantar_arahan',
    description: 'Hantar arahan kerja kepada Claude Code dalam projek (lalai: projek aktif), sama seperti Zack menaipnya dalam chat projek itu. Pulang segera; kemajuan dilaporkan kepada Zack secara automatik dan laporan akhir akan sampai kepada anda sebagai mesej [LAPORAN].',
    inputSchema: {
      type: 'object',
      properties: {
        arahan: { type: 'string', description: 'Arahan lengkap dan jelas untuk Claude Code' },
        projek: { type: 'string', description: 'Pilihan: nama projek jika bukan projek aktif' },
      },
      required: ['arahan'],
      additionalProperties: false,
    },
  },
  {
    name: 'hentikan_tugas',
    description: 'Hentikan tugasan yang sedang dijalankan oleh Claude Code (seperti menekan Esc). Sesi kekal dibuka.',
    inputSchema: { type: 'object', properties: { projek: { type: 'string' } }, additionalProperties: false },
  },
  {
    name: 'tutup_projek',
    description: 'Tutup sesi Claude Code projek (lalai: projek aktif). Perbualan disimpan dan boleh disambung kemudian.',
    inputSchema: { type: 'object', properties: { projek: { type: 'string' } }, additionalProperties: false },
  },
  {
    name: 'status_pc',
    description: 'Status semasa: projek aktif, projek yang dibuka, siapa sedang bekerja, aktiviti terakhir, kelulusan yang menunggu, mod kelulusan.',
    inputSchema: { type: 'object', properties: {}, additionalProperties: false },
  },
  {
    name: 'buka_aplikasi',
    description: 'Buka aplikasi desktop pada PC devpx: Epic Games Launcher, Unreal Editor, Blender, Bambu Studio, atau aplikasi lain dalam Start Menu. Untuk Unreal, isi projek supaya fail .uproject projek itu dibuka dengan versi enjin yang betul. Boleh juga beri fail (relatif kepada folder projek) untuk dibuka, cth model .blend atau .3mf.',
    inputSchema: {
      type: 'object',
      properties: {
        aplikasi: { type: 'string', description: 'Nama aplikasi, cth "unreal", "epic games", "blender", "bambu studio"' },
        projek: { type: 'string', description: 'Pilihan: nama projek (untuk Unreal: buka .uproject projek ini)' },
        fail: { type: 'string', description: 'Pilihan: laluan fail relatif kepada folder projek untuk dibuka dengan aplikasi itu' },
        paksa: { type: 'boolean', description: 'Buka walaupun aplikasi sudah berjalan' },
      },
      required: ['aplikasi'],
      additionalProperties: false,
    },
  },
  {
    name: 'semak_cetakan',
    description: 'Semak dan slice model 3D yang hendak dicetak dengan Bambu Studio (pencetak Bambu Lab P1S) dan hasilkan laporan: status setiap model, masa cetak, berat filamen, amaran/ralat dan cadangan. Lalai: fail terbaru dalam C:\\ProjectX\\X3D_PRINT. Tidak menghantar apa-apa ke pencetak. Laporan akhir sampai sebagai mesej [LAPORAN].',
    inputSchema: {
      type: 'object',
      properties: {
        fail: { type: 'string', description: 'Pilihan: nama model (dipisah koma), cth "panel12_casing_kiri, token30"' },
        folder: { type: 'string', description: 'Pilihan: nama projek atau laluan folder lain' },
        nota: { type: 'string', description: 'Pilihan: keperluan tambahan Zack, cth "guna PETG", "10 keping"' },
      },
      additionalProperties: false,
    },
  },
  {
    name: 'mod_kelulusan',
    description: 'Tukar mod kelulusan arahan terminal untuk semua projek: "tanya" (lalai, setiap arahan perlu "lulus" Zack) atau "auto" (arahan biasa diluluskan automatik; arahan berbahaya seperti padam, push, format masih ditanya). Hanya guna bila Zack minta secara jelas.',
    inputSchema: {
      type: 'object',
      properties: { mod: { type: 'string', enum: ['tanya', 'auto'] } },
      required: ['mod'],
      additionalProperties: false,
    },
  },
];

function send(obj) {
  process.stdout.write(JSON.stringify(obj) + '\n');
}

async function callHub(name, args) {
  const res = await fetch(`${HUB}/tool`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-Hub-Key': KEY },
    body: JSON.stringify({ name, args: args || {} }),
  });
  const data = await res.json().catch(() => ({ text: `Hub memulangkan HTTP ${res.status}` }));
  return { text: String(data.text || ''), isError: !res.ok || !!data.isError };
}

async function handle(msg) {
  const { id, method, params } = msg;
  if (id === undefined || id === null) return; // notifikasi
  try {
    switch (method) {
      case 'initialize':
        return send({
          jsonrpc: '2.0', id,
          result: {
            protocolVersion: (params && params.protocolVersion) || '2025-06-18',
            capabilities: { tools: {} },
            serverInfo: { name: 'jarvis', version: '0.5.0' },
          },
        });
      case 'ping':
        return send({ jsonrpc: '2.0', id, result: {} });
      case 'tools/list':
        return send({ jsonrpc: '2.0', id, result: { tools: TOOLS } });
      case 'tools/call': {
        const r = await callHub(params.name, params.arguments);
        return send({ jsonrpc: '2.0', id, result: { content: [{ type: 'text', text: r.text }], isError: r.isError } });
      }
      default:
        return send({ jsonrpc: '2.0', id, error: { code: -32601, message: 'Kaedah tidak disokong: ' + method } });
    }
  } catch (e) {
    return send({ jsonrpc: '2.0', id, result: { content: [{ type: 'text', text: 'Hub tidak dapat dihubungi: ' + e.message }], isError: true } });
  }
}

let buf = '';
process.stdin.setEncoding('utf8');
process.stdin.on('data', (d) => {
  buf += d;
  let i;
  while ((i = buf.indexOf('\n')) >= 0) {
    const line = buf.slice(0, i).trim();
    buf = buf.slice(i + 1);
    if (!line) continue;
    let msg;
    try { msg = JSON.parse(line); } catch { continue; }
    handle(msg);
  }
});
process.stdin.on('end', () => process.exit(0));
