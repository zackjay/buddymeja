<?php
// Hanya cincangan SHA-256 kunci pendaftaran disimpan di sini (selamat untuk repo).
// Data disimpan dua tingkat di atas (di luar public_html) apabila dipasang di public_html/r/.
return [
    'reg_key_sha256' => '505129fbea4f546c250a14f0cd56c5c417c254b82c2b50d22a9dd82d137e310f',
    'data_dir' => dirname(__DIR__, 2) . '/jarvis_data',
];
