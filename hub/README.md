# Jarvis Hub (PC devpx)

"Otak perantara" antara aplikasi Jarvis di telefon dan Claude Code pada PC.

```
Telefon (Jarvis) ⇄ relay https://jarvis.msims.tech/r/api.php ⇄ Jarvis Hub ⇄ Claude Code (satu sesi per projek)
```

* **Otak** — satu sesi Claude Code (`--model sonnet`) bertindak sebagai Jarvis: menjawab soalan umum dan
  menggunakan alat `senarai_projek`, `buka_projek`, `hantar_arahan`, `hentikan_tugas`, `tutup_projek`,
  `status_pc`, `mod_kelulusan` (pelayan MCP `jarvis-mcp.js`).
* **Sesi projek** — `claude -p` stream-json dalam folder projek (lalai menyambung perbualan terakhir folder itu,
  `--permission-mode acceptEdits`). Setiap tindakan diceritakan ke telefon; laporan akhir diringkaskan oleh otak.
* **Kelulusan** — dijawab oleh hub melalui `--permission-prompt-tool stdio`. Baca/cari/sunting dalam folder
  projek: automatik. Arahan terminal (kecuali yang baca sahaja), fail di luar projek, padam, `git push` dan
  sebagainya: ditanya kepada Zack ("lulus" / "tolak"). Tiada jawapan dalam 10 minit = ditolak.

## Pasang

```powershell
iwr https://raw.githubusercontent.com/zackjay/buddymeja/main/hub/pasang.ps1 -OutFile $env:TEMP\pasang.ps1
powershell -ExecutionPolicy Bypass -File $env:TEMP\pasang.ps1 -Reg <kunci-pendaftaran>
```

Pemasang memasang Node.js dan Claude Code jika belum ada, menyalin hub ke `%USERPROFILE%\JarvisHub`,
mendaftar dengan relay, memaparkan **kod padanan 6 digit** (sah 30 minit) dan memasang mula automatik
semasa log masuk Windows.

* Kod padanan baharu: `node %USERPROFILE%\JarvisHub\jarvis-hub.js pair`
* Hentikan: `%USERPROFILE%\JarvisHub\henti-hub.cmd` — mula semula: `mula-tersembunyi.vbs`
* Log: `%USERPROFILE%\.jarvis-hub\hub.log` — konfigurasi: `config.json` (folder sama)

Claude Code mesti sudah log masuk (jalankan `claude` sekali dan log masuk dengan akaun Claude).
