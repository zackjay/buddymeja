<?php
/*
 * Jarvis Relay — peti surat ringkas antara telefon (Jarvis app) dan PC (Jarvis Hub).
 * PHP 8 + SQLite. Tiada data kekal: mesej dipadam selepas diterima atau selepas 15 minit.
 *
 * Pengesahan:
 *   X-Jarvis-Token : token saluran (64 hex), dikongsi hub & telefon
 *   X-Jarvis-Role  : "hub" atau "phone"
 *   X-Jarvis-Reg   : kunci pendaftaran (hanya untuk action=register)
 *
 * Tindakan (?a=...):
 *   register    POST {token}            -> daftar saluran baharu (perlu X-Jarvis-Reg)
 *   pair_code   POST (hub)              -> kod 6 digit sah 10 minit
 *   pair_claim  POST {code}             -> {token} untuk telefon (had cubaan ikut IP)
 *   send        POST (hub|phone) {msgs:[...]} atau satu objek
 *   recv        GET  (hub|phone) &after=<id>&wait=<s>  long-poll
 *   status      GET  (hub|phone)        -> siapa dalam talian
 */

declare(strict_types=1);
header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store');
header('X-Content-Type-Options: nosniff');

const MSG_TTL = 900;        // saat
const CODE_TTL = 1800;
const MAX_CODE_TTL = 14400;   // had 4 jam
const MAX_BODY = 65536;
const MAX_QUEUE = 500;
const MAX_WAIT = 25;
const ONLINE_WINDOW = 45;

function out(int $code, array $data): never {
    http_response_code($code);
    echo json_encode($data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

$cfg = @include __DIR__ . '/config.php';
if (!is_array($cfg) || (empty($cfg['reg_key']) && empty($cfg['reg_key_sha256']))) out(500, ['error' => 'config']);

$dataDir = $cfg['data_dir'] ?? (dirname(__DIR__) . '/jarvis_data');
if (!is_dir($dataDir) && !@mkdir($dataDir, 0700, true)) {
    $dataDir = __DIR__ . '/_data';
    if (!is_dir($dataDir)) @mkdir($dataDir, 0700, true);
    @file_put_contents($dataDir . '/.htaccess', "Require all denied\nDeny from all\n");
}

try {
    $db = new PDO('sqlite:' . $dataDir . '/relay.sqlite', null, null, [
        PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
        PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
        PDO::ATTR_TIMEOUT => 5,
    ]);
    $db->exec('PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA busy_timeout=5000;');
    $db->exec('CREATE TABLE IF NOT EXISTS channels (ch TEXT PRIMARY KEY, created INT, hub_seen INT DEFAULT 0, phone_seen INT DEFAULT 0)');
    $db->exec('CREATE TABLE IF NOT EXISTS msgs (id INTEGER PRIMARY KEY AUTOINCREMENT, ch TEXT, dest TEXT, body TEXT, ts INT)');
    $db->exec('CREATE INDEX IF NOT EXISTS msgs_q ON msgs (ch, dest, id)');
    $db->exec('CREATE TABLE IF NOT EXISTS codes (code TEXT PRIMARY KEY, token TEXT, exp INT)');
    $db->exec('CREATE TABLE IF NOT EXISTS hits (ip TEXT, ts INT)');
} catch (Throwable $e) {
    out(500, ['error' => 'db']);
}

$now = time();
if (random_int(1, 50) === 1) {
    $db->prepare('DELETE FROM msgs WHERE ts < ?')->execute([$now - MSG_TTL]);
    $db->prepare('DELETE FROM codes WHERE exp < ?')->execute([$now]);
    $db->prepare('DELETE FROM hits WHERE ts < ?')->execute([$now - 1800]);
}

$a = $_GET['a'] ?? '';
$method = $_SERVER['REQUEST_METHOD'] ?? 'GET';

function body(): array {
    $raw = file_get_contents('php://input', false, null, 0, MAX_BODY + 1);
    if ($raw === false || strlen($raw) > MAX_BODY) out(413, ['error' => 'too_large']);
    if ($raw === '') return [];
    $j = json_decode($raw, true);
    if (!is_array($j)) out(400, ['error' => 'json']);
    return $j;
}

function hdr(string $name): string {
    $k = 'HTTP_' . strtoupper(str_replace('-', '_', $name));
    return trim((string)($_SERVER[$k] ?? ''));
}

function validToken(string $t): bool {
    return (bool)preg_match('/^[a-f0-9]{64}$/', $t);
}

function auth(PDO $db): array {
    $token = hdr('X-Jarvis-Token');
    $role = hdr('X-Jarvis-Role');
    if (!validToken($token) || !in_array($role, ['hub', 'phone'], true)) out(401, ['error' => 'auth']);
    $ch = hash('sha256', $token);
    $st = $db->prepare('SELECT ch FROM channels WHERE ch = ?');
    $st->execute([$ch]);
    if (!$st->fetch()) out(401, ['error' => 'unknown_channel']);
    return [$ch, $role, $token];
}

function touch_seen(PDO $db, string $ch, string $role, int $now): void {
    $col = $role === 'hub' ? 'hub_seen' : 'phone_seen';
    $db->prepare("UPDATE channels SET $col = ? WHERE ch = ?")->execute([$now, $ch]);
}

function presence(PDO $db, string $ch, int $now): array {
    $st = $db->prepare('SELECT hub_seen, phone_seen FROM channels WHERE ch = ?');
    $st->execute([$ch]);
    $r = $st->fetch() ?: ['hub_seen' => 0, 'phone_seen' => 0];
    return [
        'hub_online' => ($now - (int)$r['hub_seen']) < ONLINE_WINDOW,
        'phone_online' => ($now - (int)$r['phone_seen']) < ONLINE_WINDOW,
    ];
}

switch ($a) {
    case 'ping':
        out(200, ['ok' => true, 'name' => 'jarvis-relay', 'v' => 1, 'now' => $now]);

    case 'register': {
        if ($method !== 'POST') out(405, ['error' => 'method']);
        $given = hdr('X-Jarvis-Reg');
        $ok = !empty($cfg['reg_key_sha256'])
            ? hash_equals((string)$cfg['reg_key_sha256'], hash('sha256', $given))
            : hash_equals((string)$cfg['reg_key'], $given);
        if ($given === '' || !$ok) out(403, ['error' => 'reg']);
        $b = body();
        $token = (string)($b['token'] ?? '');
        if (!validToken($token)) out(400, ['error' => 'token']);
        $db->prepare('INSERT OR IGNORE INTO channels (ch, created) VALUES (?, ?)')
           ->execute([hash('sha256', $token), $now]);
        out(200, ['ok' => true]);
    }

    case 'pair_code': {
        if ($method !== 'POST') out(405, ['error' => 'method']);
        [$ch, $role, $token] = auth($db);
        if ($role !== 'hub') out(403, ['error' => 'role']);
        $db->prepare('DELETE FROM codes WHERE token = ?')->execute([$token]);
        $b = body();
        $ttl = max(60, min(MAX_CODE_TTL, (int)($b['ttl'] ?? CODE_TTL)));
        for ($i = 0; $i < 20; $i++) {
            $code = str_pad((string)random_int(0, 999999), 6, '0', STR_PAD_LEFT);
            $st = $db->prepare('INSERT OR IGNORE INTO codes (code, token, exp) VALUES (?, ?, ?)');
            $st->execute([$code, $token, $now + $ttl]);
            if ($st->rowCount() === 1) out(200, ['code' => $code, 'expires_in' => $ttl]);
        }
        out(503, ['error' => 'busy']);
    }

    case 'pair_claim': {
        if ($method !== 'POST') out(405, ['error' => 'method']);
        $ip = (string)($_SERVER['REMOTE_ADDR'] ?? '?');
        $st = $db->prepare('SELECT COUNT(*) c FROM hits WHERE ip = ? AND ts > ?');
        $st->execute([$ip, $now - 1800]);
        if ((int)$st->fetch()['c'] >= 10) out(429, ['error' => 'too_many']);
        $db->prepare('INSERT INTO hits (ip, ts) VALUES (?, ?)')->execute([$ip, $now]);
        $b = body();
        $code = preg_replace('/\D/', '', (string)($b['code'] ?? ''));
        $st = $db->prepare('SELECT token FROM codes WHERE code = ? AND exp >= ?');
        $st->execute([$code, $now]);
        $r = $st->fetch();
        if (!$r) out(404, ['error' => 'code']);
        $db->prepare('DELETE FROM codes WHERE code = ?')->execute([$code]);
        out(200, ['token' => $r['token']]);
    }

    case 'send': {
        if ($method !== 'POST') out(405, ['error' => 'method']);
        [$ch, $role] = auth($db);
        $b = body();
        $list = isset($b['msgs']) && is_array($b['msgs']) ? $b['msgs'] : [$b];
        $dest = $role === 'hub' ? 'phone' : 'hub';
        $ins = $db->prepare('INSERT INTO msgs (ch, dest, body, ts) VALUES (?, ?, ?, ?)');
        $db->beginTransaction();
        $n = 0;
        foreach ($list as $m) {
            if (!is_array($m) || $m === []) continue;
            unset($m['id']);
            $ins->execute([$ch, $dest, json_encode($m, JSON_UNESCAPED_UNICODE), $now]);
            $n++;
        }
        $db->commit();
        // had giliran: buang yang paling lama jika melebihi
        $db->prepare('DELETE FROM msgs WHERE ch = ? AND dest = ? AND id NOT IN (SELECT id FROM msgs WHERE ch = ? AND dest = ? ORDER BY id DESC LIMIT ' . MAX_QUEUE . ')')
           ->execute([$ch, $dest, $ch, $dest]);
        touch_seen($db, $ch, $role, $now);
        out(200, ['ok' => true, 'n' => $n] + presence($db, $ch, $now));
    }

    case 'recv': {
        [$ch, $role] = auth($db);
        $after = max(0, (int)($_GET['after'] ?? 0));
        $wait = min(MAX_WAIT, max(0, (int)($_GET['wait'] ?? 20)));
        @set_time_limit($wait + 20);
        if ($after > 0) {
            $db->prepare('DELETE FROM msgs WHERE ch = ? AND dest = ? AND id <= ?')->execute([$ch, $role, $after]);
        }
        $sel = $db->prepare('SELECT id, body FROM msgs WHERE ch = ? AND dest = ? AND id > ? ORDER BY id LIMIT 50');
        $deadline = microtime(true) + $wait;
        $lastTouch = 0;
        do {
            $t = time();
            if ($t - $lastTouch >= 5) { touch_seen($db, $ch, $role, $t); $lastTouch = $t; }
            $sel->execute([$ch, $role, $after]);
            $rows = $sel->fetchAll();
            if ($rows) {
                $msgs = [];
                foreach ($rows as $r) {
                    $m = json_decode($r['body'], true) ?: [];
                    $m['id'] = (int)$r['id'];
                    $msgs[] = $m;
                }
                out(200, ['msgs' => $msgs] + presence($db, $ch, time()));
            }
            if (connection_aborted()) exit;
            usleep(300000);
        } while (microtime(true) < $deadline);
        out(200, ['msgs' => []] + presence($db, $ch, time()));
    }

    case 'status': {
        [$ch, $role] = auth($db);
        touch_seen($db, $ch, $role, $now);
        out(200, ['ok' => true] + presence($db, $ch, $now));
    }

    default:
        out(404, ['error' => 'action']);
}
