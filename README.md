# Buddy Meja — Fasa 1

App Android yang menjadikan telefon (Samsung S25 Ultra) sebuah **Hardware Buddy** untuk app Claude desktop:
paparan status sesi Claude di meja, dan butang besar **LULUS / TOLAK** apabila Claude minta kebenaran.
Tiada perkakasan tambahan diperlukan.

Protokol mengikut `REFERENCE.md` dalam repo `anthropics/claude-desktop-buddy`: telefon bertindak sebagai
peranti BLE dengan perkhidmatan **Nordic UART**, menerima JSON satu-baris dan membalas keputusan
`{"cmd":"permission","id":…,"decision":"once"|"deny"}`.

> Ciri Hardware Buddy dalam app Claude desktop hanya ada dalam **Developer Mode** dan bukan ciri yang
> disokong secara rasmi. Ia mungkin berubah tanpa notis.

## Apa yang ada dalam Fasa 1

- Iklan BLE + pelayan GATT Nordic UART, berjalan sebagai servis latar depan
- Paparan: robot kecil yang comel (kepala besar, skrin muka bermata LED, antena, cakera telinga,
  panel dada berlampu) — biru-ungu bermata sian = sedia, pic-merah jambu dengan mata fokus dan
  gelembung fikir = bekerja, kuning melompat dengan belon "!" = perlu kebenaran, hijau pudina
  melambai dengan hati = diluluskan, lilac tidur dengan "Zzz" = luar talian; bilangan sesi / berjalan / menunggu, token hari ini, aktiviti terkini, mesej terakhir Claude
- Permintaan kebenaran: skrin menyala, getar + bunyi, kad LULUS/TOLAK; juga butang dalam notifikasi
  (LULUS dari skrin kunci memerlukan telefon dibuka kunci)
- Balasan `status`, `name`, `owner`, `unpair`; pek watak (folder push) diterima dan di-ack tetapi belum dipaparkan
- Mod meja: skrin sentiasa hidup, malap selepas 90 s tanpa aktiviti, kandungan dianjak sedikit setiap minit
  (pelindung burn-in OLED)
- Tukar nama Bluetooth dari dalam app (desktop hanya menyenaraikan peranti yang namanya bermula `Claude`),
  dan pulihkan nama asal
- Demo paparan tanpa desktop (⚙ → Demo paparan)

## 1. Dapatkan APK

Setiap `push` ke `main` membina APK melalui GitHub Actions (tab **Actions → Bina APK**).
APK terkini disimpan sebagai fail `BuddyMeja.apk` dalam cawangan **`apk`**.

Di telefon: buka repo ini di github.com (log masuk) → tukar cawangan ke `apk` → `BuddyMeja.apk` → **Download**.

## 2. Pasang & sediakan di Samsung S25 Ultra

1. Buka `BuddyMeja.apk` → benarkan **Pasang app tidak diketahui** untuk pelayar/Fail Saya.
2. Buka **Buddy Meja** → benarkan **Peranti berdekatan** dan **Notifikasi**.
3. ⚙ → **Tukar nama Bluetooth** → `Claude-S25U` → Tukar. Nama asal disimpan; ⚙ → *Pulihkan nama asal* bila mahu.
   (Nama baharu juga kelihatan pada kereta / peranti Bluetooth lain. Pairing sedia ada tidak terjejas.)
4. ⚙ → **Bateri tanpa had**. Pada Samsung, semak juga: *Tetapan → Aplikasi → Buddy Meja → Bateri → Tanpa had*.
5. Disyorkan jika telefon sentiasa dicas di meja: *Tetapan → Penjagaan bateri dan peranti → Bateri →
   Perlindungan bateri → Maksimum (80%)*.

## 3. Sambung dari PC (devpx)

1. App Claude desktop → **Help → Troubleshooting → Enable Developer Mode**.
2. **Developer → Open Hardware Buddy…** → **Connect** → pilih `Claude-S25U`.
3. Sahkan permintaan pairing pada PC dan telefon (penyulitan hidup secara lalai).
4. Status di telefon bertukar hijau: *Bersambung: …*. Selepas pairing, desktop menyambung semula sendiri.

Uji: minta Claude melakukan sesuatu yang memerlukan kebenaran (contoh: jalankan arahan shell). Telefon akan
menyala dan bergetar → tekan **LULUS** atau **TOLAK**.

## Penyelesaian masalah

| Masalah | Cuba |
| --- | --- |
| Telefon tidak muncul dalam senarai desktop | Nama Bluetooth mesti bermula `Claude`; ⚙ → Mula semula servis; pastikan Bluetooth PC hidup |
| Pairing gagal / bersambung tetapi tiada data | ⚙ → Penyulitan pairing: MATI → sambung semula (untuk diagnosis); buang pairing lama di kedua-dua belah |
| Terputus selepas beberapa minit | Bateri tanpa had; jangan tutup app dari senarai app terkini |
| Mahu lihat apa yang berlaku | ⚙ → Log teknikal |

## Struktur kod

- `LineFramer.java` — kumpul bait BLE sehingga `\n`; pecah mesej keluar ikut MTU
- `Protocol.java` — hurai snapshot / turn / time / arahan; bina ack, status, permission (diuji pada JVM)
- `BuddyService.java` — servis latar depan: iklan BLE, pelayan GATT, baris gilir notify, notifikasi
- `MainActivity.java`, `FaceView.java` — paparan meja
- `app/src/test/…/ProtocolTest.java` — ujian unit protokol (dijalankan setiap binaan)

## Seterusnya

- Fasa 2: meter penggunaan Clawdmeter + butang Space / Shift+Tab (papan kekunci Bluetooth)
- Fasa 3: animasi watak, pek watak daripada desktop, stand cetak P1S, modul dalam Claude OS
