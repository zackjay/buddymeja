package com.msims.buddymeja;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Servis latar depan yang menjadikan telefon sebuah peranti "Hardware Buddy"
 * untuk app Claude desktop: pelayan GATT Nordic UART + iklan BLE.
 */
@SuppressLint("MissingPermission") // kebenaran disemak sebelum servis dimulakan
public class BuddyService extends Service {

    public static final String ACTION_START = "com.msims.buddymeja.START";
    public static final String ACTION_STOP = "com.msims.buddymeja.STOP";
    public static final String ACTION_RESTART = "com.msims.buddymeja.RESTART";
    public static final String ACTION_APPROVE = "com.msims.buddymeja.APPROVE";
    public static final String ACTION_DENY = "com.msims.buddymeja.DENY";
    public static final String EXTRA_ID = "id";

    // Nordic UART Service (REFERENCE.md)
    static final UUID SERVICE_UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID RX_UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID TX_UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final String CH_STATUS = "status";
    private static final String CH_PROMPT = "prompt";
    private static final int NOTIF_STATUS = 1;
    private static final int NOTIF_PROMPT = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private BluetoothManager btManager;
    private BluetoothAdapter adapter;
    private BluetoothGattServer server;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothGattCharacteristic txChar;

    // Keadaan setiap pusat (central) yang bersambung, mengikut alamat
    private final Map<String, LineFramer> framers = new HashMap<>();
    private final Map<String, Integer> mtus = new HashMap<>();
    private final Map<String, ByteArrayOutputStream> prepared = new HashMap<>();
    private final Map<String, BluetoothDevice> devices = new HashMap<>();
    private final Set<String> subscribed = new HashSet<>();
    private BluetoothDevice active; // desktop yang menerima notify

    // Baris keluar, dipecah ikut MTU, dihantar satu demi satu
    private final ArrayDeque<byte[]> outQueue = new ArrayDeque<>();
    private boolean sending;
    private long sendingSince;

    private final Set<String> answeredIds = new HashSet<>();
    private long startedAt;
    private boolean receiverRegistered;

    // --------------------------------------------------------------- kitaran hayat

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        PcLink.get(this).start();
        btManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = btManager == null ? null : btManager.getAdapter();
        BuddyState.approved = Prefs.approved(this);
        BuddyState.denied = Prefs.denied(this);
        BuddyState.owner = Prefs.owner(this);
        createChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : String.valueOf(intent.getAction());
        switch (action) {
            case ACTION_STOP:
                shutdown();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                return START_NOT_STICKY;
            case ACTION_APPROVE:
            case ACTION_DENY:
                if (BuddyState.serviceRunning && intent != null) {
                    decide(intent.getStringExtra(EXTRA_ID), ACTION_APPROVE.equals(action));
                    return START_STICKY;
                }
                stopSelf(startId);
                return START_NOT_STICKY;
            case ACTION_RESTART:
                if (!enterForeground()) return START_NOT_STICKY;
                stopBle();
                main.postDelayed(this::startBle, 800);
                return START_STICKY;
            default:
                if (!enterForeground()) return START_NOT_STICKY;
                if (server == null) startBle();
                return START_STICKY;
        }
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    private boolean enterForeground() {
        try {
            startForeground(NOTIF_STATUS, buildStatusNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } catch (RuntimeException e) {
            BuddyState.error = "Servis tidak dapat bermula: " + e.getClass().getSimpleName();
            BuddyState.log("startForeground gagal: " + e);
            BuddyState.changed();
            stopSelf();
            return false;
        }
        if (!BuddyState.serviceRunning) {
            BuddyState.serviceRunning = true;
            startedAt = SystemClock.elapsedRealtime();
        }
        if (!receiverRegistered) {
            IntentFilter f = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(btStateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(btStateReceiver, f);
            }
            receiverRegistered = true;
        }
        main.removeCallbacks(watchdog);
        main.postDelayed(watchdog, 1000);
        BuddyState.changed();
        return true;
    }

    private void shutdown() {
        main.removeCallbacksAndMessages(null);
        stopBle();
        if (receiverRegistered) {
            try {
                unregisterReceiver(btStateReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            receiverRegistered = false;
        }
        cancelPromptNotification();
        BuddyState.serviceRunning = false;
        BuddyState.prompt = null;
        BuddyState.changed();
    }

    // --------------------------------------------------------------- Bluetooth

    private boolean hasBtPermissions() {
        return checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED;
    }

    private void startBle() {
        BuddyState.error = "";
        if (!hasBtPermissions()) {
            BuddyState.error = "Kebenaran Bluetooth belum diberi. Buka app dan benarkan.";
            BuddyState.changed();
            return;
        }
        if (adapter == null) {
            BuddyState.error = "Telefon ini tiada Bluetooth.";
            BuddyState.changed();
            return;
        }
        if (!adapter.isEnabled()) {
            BuddyState.error = "Bluetooth dimatikan. Hidupkan Bluetooth.";
            BuddyState.changed();
            updateStatusNotification();
            return;
        }
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) {
            BuddyState.error = "Telefon ini tidak menyokong iklan BLE.";
            BuddyState.changed();
            return;
        }

        server = btManager.openGattServer(this, gattCallback);
        if (server == null) {
            BuddyState.error = "Gagal membuka pelayan GATT.";
            BuddyState.changed();
            return;
        }

        boolean enc = Prefs.requireEncryption(this);
        BluetoothGattService svc = new BluetoothGattService(SERVICE_UUID,
                BluetoothGattService.SERVICE_TYPE_PRIMARY);

        BluetoothGattCharacteristic rx = new BluetoothGattCharacteristic(RX_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE
                        | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                enc ? BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED
                        : BluetoothGattCharacteristic.PERMISSION_WRITE);

        txChar = new BluetoothGattCharacteristic(TX_UUID,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                enc ? BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED
                        : BluetoothGattCharacteristic.PERMISSION_READ);
        BluetoothGattDescriptor cccd = new BluetoothGattDescriptor(CCCD_UUID,
                enc ? (BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED
                        | BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED)
                        : (BluetoothGattDescriptor.PERMISSION_READ
                        | BluetoothGattDescriptor.PERMISSION_WRITE));
        txChar.addDescriptor(cccd);

        svc.addCharacteristic(rx);
        svc.addCharacteristic(txChar);
        if (!server.addService(svc)) {
            BuddyState.error = "Gagal menambah perkhidmatan Nordic UART.";
            BuddyState.changed();
        }
        BuddyState.log("Pelayan GATT dibuka (penyulitan " + (enc ? "wajib" : "tidak") + ")");
        // Iklan dimulakan dalam onServiceAdded
    }

    private void startAdvertising() {
        if (advertiser == null) return;
        String name = adapter.getName();
        BuddyState.advertisedName = name == null ? "" : name;
        if (name == null || !name.startsWith("Claude")) {
            BuddyState.notice = "Nama Bluetooth \"" + name + "\" tidak bermula dengan \"Claude\": "
                    + "desktop tidak akan menyenaraikannya. Tukar nama dalam Tetapan app.";
        } else {
            BuddyState.notice = "";
        }

        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true)
                .setTimeout(0)
                .build();
        // Nama dalam paket utama (desktop menapis ikut nama); UUID 128-bit dalam
        // scan response kerana kedua-duanya tidak muat dalam 31 bait.
        AdvertiseData data = new AdvertiseData.Builder()
                .setIncludeDeviceName(true)
                .setIncludeTxPowerLevel(false)
                .build();
        AdvertiseData scanResponse = new AdvertiseData.Builder()
                .addServiceUuid(new ParcelUuid(SERVICE_UUID))
                .build();
        try {
            advertiser.startAdvertising(settings, data, scanResponse, advCallback);
        } catch (RuntimeException e) {
            BuddyState.error = "Iklan BLE gagal: " + e.getMessage();
            BuddyState.log("startAdvertising: " + e);
            BuddyState.changed();
        }
    }

    private void stopBle() {
        if (advertiser != null) {
            try {
                advertiser.stopAdvertising(advCallback);
            } catch (RuntimeException ignored) {
            }
        }
        BuddyState.advertising = false;
        if (server != null) {
            synchronized (lock) {
                for (BluetoothDevice d : devices.values()) {
                    try {
                        server.cancelConnection(d);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            try {
                server.close();
            } catch (RuntimeException ignored) {
            }
            server = null;
        }
        synchronized (lock) {
            framers.clear();
            mtus.clear();
            prepared.clear();
            devices.clear();
            subscribed.clear();
            outQueue.clear();
            sending = false;
            active = null;
        }
        BuddyState.connected = false;
        BuddyState.subscribed = false;
        BuddyState.secure = false;
        BuddyState.deviceName = "";
        BuddyState.changed();
    }

    private final AdvertiseCallback advCallback = new AdvertiseCallback() {
        @Override
        public void onStartSuccess(AdvertiseSettings settingsInEffect) {
            BuddyState.advertising = true;
            BuddyState.log("Mengiklan sebagai \"" + BuddyState.advertisedName + "\"");
            BuddyState.changed();
            updateStatusNotification();
        }

        @Override
        public void onStartFailure(int errorCode) {
            BuddyState.advertising = false;
            if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) {
                BuddyState.advertising = true;
            } else if (errorCode == ADVERTISE_FAILED_DATA_TOO_LARGE) {
                BuddyState.error = "Nama Bluetooth terlalu panjang untuk iklan BLE. Gunakan nama pendek, cth. Claude-Jarvis.";
            } else {
                BuddyState.error = "Iklan BLE gagal (kod " + errorCode + ").";
            }
            BuddyState.log("Iklan gagal, kod " + errorCode);
            BuddyState.changed();
        }
    };

    private final BluetoothGattServerCallback gattCallback = new BluetoothGattServerCallback() {

        @Override
        public void onServiceAdded(int status, BluetoothGattService service) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                main.post(BuddyService.this::startAdvertising);
            } else {
                BuddyState.error = "Perkhidmatan GATT gagal ditambah (status " + status + ").";
                BuddyState.changed();
            }
        }

        @Override
        public void onConnectionStateChange(BluetoothDevice device, int status, int newState) {
            String addr = device.getAddress();
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                synchronized (lock) {
                    devices.put(addr, device);
                    framers.put(addr, new LineFramer());
                    mtus.put(addr, 23);
                }
                String n = device.getName();
                BuddyState.connected = true;
                BuddyState.deviceName = (n == null || n.isEmpty()) ? addr : n;
                BuddyState.secure = device.getBondState() == BluetoothDevice.BOND_BONDED;
                BuddyState.log("Bersambung: " + BuddyState.deviceName);
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                boolean none;
                synchronized (lock) {
                    devices.remove(addr);
                    framers.remove(addr);
                    mtus.remove(addr);
                    prepared.remove(addr);
                    subscribed.remove(addr);
                    if (active != null && addr.equals(active.getAddress())) {
                        active = null;
                        outQueue.clear();
                        sending = false;
                    }
                    none = devices.isEmpty();
                }
                BuddyState.log("Terputus: " + addr + " (status " + status + ")");
                if (none) {
                    BuddyState.connected = false;
                    BuddyState.subscribed = false;
                    BuddyState.secure = false;
                    BuddyState.deviceName = "";
                    BuddyState.prompt = null;
                    cancelPromptNotification();
                }
            }
            BuddyState.changed();
            updateStatusNotification();
        }

        @Override
        public void onMtuChanged(BluetoothDevice device, int mtu) {
            synchronized (lock) {
                mtus.put(device.getAddress(), mtu);
            }
            BuddyState.log("MTU " + mtu);
        }

        @Override
        public void onCharacteristicReadRequest(BluetoothDevice device, int requestId, int offset,
                                                BluetoothGattCharacteristic characteristic) {
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, new byte[0]);
        }

        @Override
        public void onCharacteristicWriteRequest(BluetoothDevice device, int requestId,
                                                 BluetoothGattCharacteristic characteristic,
                                                 boolean preparedWrite, boolean responseNeeded,
                                                 int offset, byte[] value) {
            if (!RX_UUID.equals(characteristic.getUuid())) {
                if (responseNeeded) {
                    respond(device, requestId, BluetoothGatt.GATT_WRITE_NOT_PERMITTED, offset, null);
                }
                return;
            }
            if (preparedWrite) {
                synchronized (lock) {
                    ByteArrayOutputStream b = prepared.get(device.getAddress());
                    if (b == null) {
                        b = new ByteArrayOutputStream();
                        prepared.put(device.getAddress(), b);
                    }
                    if (value != null) b.write(value, 0, value.length);
                }
                if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value);
                return;
            }
            if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null);
            onBytes(device, value);
        }

        @Override
        public void onExecuteWrite(BluetoothDevice device, int requestId, boolean execute) {
            byte[] data = null;
            synchronized (lock) {
                ByteArrayOutputStream b = prepared.remove(device.getAddress());
                if (b != null && execute) data = b.toByteArray();
            }
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null);
            if (data != null) onBytes(device, data);
        }

        @Override
        public void onDescriptorReadRequest(BluetoothDevice device, int requestId, int offset,
                                            BluetoothGattDescriptor descriptor) {
            boolean on;
            synchronized (lock) {
                on = subscribed.contains(device.getAddress());
            }
            respond(device, requestId, BluetoothGatt.GATT_SUCCESS, 0,
                    on ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            : BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE);
        }

        @Override
        public void onDescriptorWriteRequest(BluetoothDevice device, int requestId,
                                             BluetoothGattDescriptor descriptor,
                                             boolean preparedWrite, boolean responseNeeded,
                                             int offset, byte[] value) {
            if (CCCD_UUID.equals(descriptor.getUuid())) {
                boolean on = value != null && value.length > 0 && (value[0] & 0x01) != 0;
                synchronized (lock) {
                    if (on) {
                        subscribed.add(device.getAddress());
                        active = device;
                    } else {
                        subscribed.remove(device.getAddress());
                        if (active != null && device.getAddress().equals(active.getAddress())) {
                            active = null;
                            outQueue.clear();
                            sending = false;
                        }
                    }
                    BuddyState.subscribed = !subscribed.isEmpty();
                }
                BuddyState.secure = device.getBondState() == BluetoothDevice.BOND_BONDED;
                BuddyState.log("Notify " + (on ? "dihidupkan" : "dimatikan") + " oleh desktop");
                BuddyState.changed();
            }
            if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value);
        }

        @Override
        public void onNotificationSent(BluetoothDevice device, int status) {
            synchronized (lock) {
                sending = false;
            }
            main.post(BuddyService.this::pump);
        }
    };

    private void respond(BluetoothDevice d, int requestId, int status, int offset, byte[] value) {
        BluetoothGattServer s = server;
        if (s == null) return;
        try {
            s.sendResponse(d, requestId, status, offset, value);
        } catch (RuntimeException e) {
            BuddyState.log("sendResponse: " + e);
        }
    }

    // --------------------------------------------------------------- protokol

    private void onBytes(BluetoothDevice device, byte[] value) {
        List<String> lines;
        synchronized (lock) {
            if (active == null) active = device;
            LineFramer f = framers.get(device.getAddress());
            if (f == null) {
                f = new LineFramer();
                framers.put(device.getAddress(), f);
            }
            lines = f.feed(value);
        }
        for (String line : lines) {
            main.post(() -> Protocol.dispatch(line, handler));
        }
    }

    private final Protocol.Handler handler = new Protocol.Handler() {
        @Override
        public void onSnapshot(Protocol.Snapshot s) {
            BuddyState.snapshot = s;
            BuddyState.snapshotAt = System.currentTimeMillis();
            Protocol.Prompt p = s.prompt;
            Protocol.Prompt current = BuddyState.prompt;
            if (p != null && !answeredIds.contains(p.id)) {
                if (current == null || !current.id.equals(p.id)) {
                    BuddyState.prompt = p;
                    BuddyState.promptAt = System.currentTimeMillis();
                    BuddyState.log("Kebenaran diminta: " + p.tool);
                    alertPrompt(p);
                }
            } else if (p == null && current != null) {
                // Diselesaikan di desktop atau dibatalkan
                BuddyState.prompt = null;
                cancelPromptNotification();
            }
            BuddyState.changed();
        }

        @Override
        public void onTurn(String role, String text) {
            if ("assistant".equals(role) && text != null && !text.isEmpty()) {
                BuddyState.lastTurn = text;
                BuddyState.changed();
            }
        }

        @Override
        public void onTimeSync(long epochSec, int offsetSec) {
            BuddyState.log("Masa desktop diselaraskan");
        }

        @Override
        public void onCommand(String cmd, JSONObject m) {
            switch (cmd) {
                case "status":
                    send(Protocol.statusAck(buildStatus()));
                    break;
                case "name":
                    Prefs.setBuddyName(BuddyService.this, m.optString("name", ""));
                    send(Protocol.ack(cmd, true, 0, null));
                    BuddyState.log("Nama buddy: " + m.optString("name", ""));
                    break;
                case "owner":
                    String o = m.optString("name", "");
                    Prefs.setOwner(BuddyService.this, o);
                    BuddyState.owner = o;
                    send(Protocol.ack(cmd, true, 0, null));
                    BuddyState.changed();
                    break;
                case "unpair":
                    Prefs.setBuddyName(BuddyService.this, "");
                    send(Protocol.ack(cmd, true, 0, null));
                    BuddyState.notice = "Desktop telah melupakan peranti ini. Buang juga pairing PC "
                            + "dalam Tetapan Bluetooth telefon.";
                    BuddyState.log("Desktop minta unpair");
                    BuddyState.changed();
                    break;
                case "permission":
                    break; // arah keluar sahaja; abaikan
                default:
                    if (Protocol.isFolderPushStep(cmd)) {
                        // Fasa 1: pek watak tidak disimpan, tetapi ack supaya desktop tidak tersekat
                        send(Protocol.ack(cmd, true, 0, null));
                        if ("char_begin".equals(cmd)) BuddyState.log("Pek watak diterima (diabaikan dalam Fasa 1)");
                    } else {
                        send(Protocol.ack(cmd, false, 0, "unsupported"));
                        BuddyState.log("Arahan tidak dikenali: " + cmd);
                    }
            }
        }

        @Override
        public void onUnknown(String line) {
            BuddyState.log("Baris tidak dikenali: " + (line.length() > 80 ? line.substring(0, 80) + "…" : line));
        }
    };

    private Protocol.Status buildStatus() {
        Protocol.Status st = new Protocol.Status();
        String bn = Prefs.buddyName(this);
        String an = adapter == null ? null : adapter.getName();
        st.name = !bn.isEmpty() ? bn : (an == null ? "Jarvis" : an);
        BluetoothDevice a;
        synchronized (lock) {
            a = active;
        }
        st.secure = a != null && a.getBondState() == BluetoothDevice.BOND_BONDED;
        BuddyState.secure = st.secure;

        BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
        if (bm != null) {
            st.batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            int ua = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            if (ua != Integer.MIN_VALUE) st.batteryMa = ua / 1000;
        }
        Intent batt = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (batt != null) {
            st.usb = batt.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            st.batteryMv = batt.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
        }
        st.uptimeSec = (SystemClock.elapsedRealtime() - startedAt) / 1000;
        st.heap = Runtime.getRuntime().freeMemory();
        st.approved = BuddyState.approved;
        st.denied = BuddyState.denied;
        return st;
    }

    /** Hantar keputusan Lulus/Tolak untuk prompt semasa (dipanggil dari UI atau notifikasi). */
    public void decide(String id, boolean approve) {
        Protocol.Prompt p = BuddyState.prompt;
        if (id == null || id.isEmpty()) {
            if (p == null) return;
            id = p.id;
        }
        if (answeredIds.contains(id)) return;
        answeredIds.add(id);
        send(Protocol.permission(id, approve));
        if (approve) {
            BuddyState.approved++;
            BuddyState.happyUntil = System.currentTimeMillis() + 2500;
        } else {
            BuddyState.denied++;
        }
        Prefs.setCounts(this, BuddyState.approved, BuddyState.denied);
        if (p != null && id.equals(p.id)) BuddyState.prompt = null;
        cancelPromptNotification();
        BuddyState.log((approve ? "LULUS " : "TOLAK ") + id);
        BuddyState.changed();
    }

    /** Pintu masuk dari MainActivity (proses sama). */
    public static void decideFromUi(Context c, String id, boolean approve) {
        Intent i = new Intent(c, BuddyService.class);
        i.setAction(approve ? ACTION_APPROVE : ACTION_DENY);
        i.putExtra(EXTRA_ID, id);
        c.startService(i);
    }

    // --------------------------------------------------------------- penghantaran

    private void send(String json) {
        synchronized (lock) {
            if (active == null || !subscribed.contains(active.getAddress())) {
                BuddyState.log("Tidak dihantar (desktop belum melanggan notify)");
                return;
            }
            int mtu = mtus.containsKey(active.getAddress()) ? mtus.get(active.getAddress()) : 23;
            for (byte[] part : LineFramer.chunk(json, mtu - 3)) outQueue.addLast(part);
        }
        pump();
    }

    private void pump() {
        BluetoothGattServer s = server;
        byte[] chunk;
        BluetoothDevice d;
        synchronized (lock) {
            if (s == null || sending || outQueue.isEmpty() || active == null || txChar == null) return;
            chunk = outQueue.pollFirst();
            d = active;
            sending = true;
            sendingSince = SystemClock.elapsedRealtime();
        }
        boolean ok;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ok = s.notifyCharacteristicChanged(d, txChar, false, chunk) == BluetoothStatusCodes.SUCCESS;
            } else {
                ok = notifyLegacy(s, d, chunk);
            }
        } catch (RuntimeException e) {
            ok = false;
            BuddyState.log("notify: " + e);
        }
        if (!ok) {
            synchronized (lock) {
                outQueue.addFirst(chunk);
                sending = false;
            }
            main.postDelayed(this::pump, 15);
        }
    }

    @SuppressWarnings("deprecation")
    private boolean notifyLegacy(BluetoothGattServer s, BluetoothDevice d, byte[] chunk) {
        txChar.setValue(chunk);
        return s.notifyCharacteristicChanged(d, txChar, false);
    }

    /** Pulihkan jika onNotificationSent tidak pernah tiba; semak sambungan basi. */
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            boolean kick = false;
            synchronized (lock) {
                if (sending && SystemClock.elapsedRealtime() - sendingSince > 1000) {
                    sending = false;
                    kick = true;
                }
            }
            if (kick) pump();
            if (BuddyState.isStale()) BuddyState.changed();
            main.postDelayed(this, 1000);
        }
    };

    private final BroadcastReceiver btStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (st == BluetoothAdapter.STATE_ON) {
                BuddyState.log("Bluetooth dihidupkan");
                stopBle();
                main.postDelayed(BuddyService.this::startBle, 800);
            } else if (st == BluetoothAdapter.STATE_TURNING_OFF || st == BluetoothAdapter.STATE_OFF) {
                BuddyState.log("Bluetooth dimatikan");
                stopBle();
                BuddyState.error = "Bluetooth dimatikan. Hidupkan Bluetooth.";
                BuddyState.changed();
                updateStatusNotification();
            }
        }
    };

    // --------------------------------------------------------------- notifikasi

    private void createChannels() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel status = new NotificationChannel(CH_STATUS, "Status Buddy",
                NotificationManager.IMPORTANCE_LOW);
        status.setShowBadge(false);
        nm.createNotificationChannel(status);

        NotificationChannel prompt = new NotificationChannel(CH_PROMPT, "Permintaan kebenaran",
                NotificationManager.IMPORTANCE_HIGH);
        prompt.enableVibration(true);
        prompt.setVibrationPattern(new long[]{0, 220, 120, 220, 120, 400});
        prompt.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        nm.createNotificationChannel(prompt);
    }

    private PendingIntent openAppIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification buildStatusNotification() {
        String text;
        if (!BuddyState.error.isEmpty()) {
            text = BuddyState.error;
        } else if (BuddyState.connected) {
            text = "Bersambung ke " + BuddyState.deviceName;
        } else if (BuddyState.advertising) {
            text = "Menunggu app Claude desktop…";
        } else {
            text = "Memulakan Bluetooth…";
        }
        return new Notification.Builder(this, CH_STATUS)
                .setSmallIcon(R.drawable.ic_stat_buddy)
                .setContentTitle("Jarvis aktif")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(openAppIntent())
                .setCategory(Notification.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .build();
    }

    private void updateStatusNotification() {
        if (!BuddyState.serviceRunning) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_STATUS, buildStatusNotification());
    }

    private void alertPrompt(Protocol.Prompt p) {
        wakeScreen();
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;

        Intent approve = new Intent(this, BuddyService.class).setAction(ACTION_APPROVE).putExtra(EXTRA_ID, p.id);
        Intent deny = new Intent(this, BuddyService.class).setAction(ACTION_DENY).putExtra(EXTRA_ID, p.id);
        PendingIntent piApprove = PendingIntent.getService(this, 10, approve,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent piDeny = PendingIntent.getService(this, 11, deny,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Icon icon = Icon.createWithResource(this, R.drawable.ic_stat_buddy);

        Notification.Action aApprove = new Notification.Action.Builder(icon, "Lulus", piApprove)
                .setAuthenticationRequired(true) // mesti buka kunci telefon untuk meluluskan
                .build();
        Notification.Action aDeny = new Notification.Action.Builder(icon, "Tolak", piDeny).build();

        String tool = p.tool.isEmpty() ? "Alat" : p.tool;
        Notification pub = new Notification.Builder(this, CH_PROMPT)
                .setSmallIcon(R.drawable.ic_stat_buddy)
                .setContentTitle("Claude perlukan kebenaran")
                .build();
        Notification n = new Notification.Builder(this, CH_PROMPT)
                .setSmallIcon(R.drawable.ic_stat_buddy)
                .setContentTitle("Kebenaran: " + tool)
                .setContentText(p.hint)
                .setStyle(new Notification.BigTextStyle().bigText(p.hint))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(pub)
                .setContentIntent(openAppIntent())
                .setAutoCancel(true)
                .addAction(aDeny)
                .addAction(aApprove)
                .build();
        nm.notify(NOTIF_PROMPT, n);
    }

    private void cancelPromptNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIF_PROMPT);
    }

    @SuppressWarnings("deprecation")
    private void wakeScreen() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null) return;
        try {
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "buddymeja:prompt");
            wl.acquire(8000);
        } catch (RuntimeException e) {
            BuddyState.log("wakeScreen: " + e);
        }
    }
}
