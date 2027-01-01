package io.github.stealthcycle.sensorbattery;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Connects to one sensor, reads its battery level and disconnects. Blocking: run it off the main
 * thread, one at a time.
 *
 * Some sensors (seen with Magene radars) accept a connection that then goes completely quiet,
 * while the next connection answers in a fraction of a second. So a silent link is dropped after
 * a few seconds and a new one is made, up to TRIES times.
 */
@SuppressLint("MissingPermission") // MainActivity checks permissions before starting a read.
@SuppressWarnings("deprecation")   // The older GATT calls work on every Android version we support.
final class BatteryReader {
    static final int TRIES = 6;

    static UUID uuid(String s) { return UUID.fromString("0000" + s + "-0000-1000-8000-00805f9b34fb"); }
    static final UUID BATTERY = uuid("180f"), LEVEL = uuid("2a19"), DIS = uuid("180a"), CCCD = uuid("2902");

    static final class Result {
        Integer level;
        boolean connected, missing;
        String error;
        final List<String> services = new ArrayList<>();
        final Map<String, String> info = new LinkedHashMap<>();
        final List<String> log = new ArrayList<>();
    }

    interface Progress { void on(String text); }

    /** Waits, shortened by tests. */
    long connectMs = 15000, answerMs = 4000, discoverMs = 6000, settleMs = 600, restMs = 1200, bondMs = 30000;

    private enum Kind { CONNECTED, DISCONNECTED, SERVICES, READ, NOTIFY_ON, NOTIFIED }

    private static final class Event {
        final Kind kind; final int status; final UUID uuid; final byte[] value;
        Event(Kind k, int s, UUID u, byte[] v) { kind = k; status = s; uuid = u; value = v; }
    }

    /** A link problem that a fresh connection may fix. */
    private static final class LinkException extends Exception {
        LinkException(String m) { super(m); }
    }

    private final Context ctx;
    private final BluetoothDevice device;
    private final Progress progress;
    private final Result r = new Result();
    private final long start = System.nanoTime();
    private volatile boolean cancelled;

    BatteryReader(Context ctx, BluetoothDevice device, Progress progress) {
        this.ctx = ctx; this.device = device; this.progress = progress;
    }

    void cancel() { cancelled = true; }

    private void note(String m) {
        r.log.add(String.format(Locale.US, "%.1fs %s", (System.nanoTime() - start) / 1e9, m));
    }

    Result run() {
        int noConnect = 0;
        for (int i = 1; i <= TRIES && !cancelled; i++) {
            Link link = new Link();
            try {
                note("Connection " + i);
                progress.on(i == 1 ? "Connecting…" : "No answer yet, trying again (" + i + " of " + TRIES + ")…");
                try {
                    link.connect();
                } catch (LinkException e) {
                    note(e.getMessage());
                    r.error = e.getMessage();
                    // Nothing at the other end: two tries are enough.
                    if (++noConnect >= 2 && !r.connected) return r;
                    continue;
                }
                r.connected = true;
                progress.on("Reading battery…");
                if (readOnce(link, i == 4)) return r;
                if (r.missing) return r;
            } catch (LinkException e) {
                note(e.getMessage());
                r.error = e.getMessage();
            } catch (SecurityException e) {
                note("Not allowed: " + e.getMessage());
                r.error = "Bluetooth permission is missing";
                return r;
            } catch (InterruptedException e) {
                cancelled = true;
            } finally {
                link.close();
            }
            try { if (i < TRIES && !cancelled) Thread.sleep(restMs); } catch (InterruptedException e) { cancelled = true; }
        }
        if (cancelled) r.error = "Stopped";
        return r;
    }

    private boolean readOnce(Link link, boolean subscribe) throws LinkException, InterruptedException {
        Thread.sleep(settleMs);
        List<BluetoothGattService> found = link.discover();
        r.services.clear();
        for (BluetoothGattService s : found) r.services.add(s.getUuid().toString());
        note("Services: " + found.size() + (r.services.contains(BATTERY.toString()) ? ", with battery" : ", no battery"));
        if (found.isEmpty()) throw new LinkException("The sensor listed no services");
        BluetoothGattService bs = link.gatt.getService(BATTERY);
        BluetoothGattCharacteristic ch = bs == null ? null : bs.getCharacteristic(LEVEL);
        if (ch == null) { r.missing = true; r.error = "No battery level offered"; return false; }

        byte[] v = null;
        if (subscribe && (ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            // One try by subscribing to battery updates, in case a plain read is what it ignores.
            note("Subscribing to battery updates");
            v = link.subscribe(ch);
        }
        if (v == null) v = link.read(ch);
        if (v.length == 0) throw new LinkException("The sensor sent an empty battery level");
        int n = v[0] & 0xff;
        note("Battery: " + n);
        if (n > 100) throw new LinkException("The sensor sent " + n + ", which isn't a percentage");
        r.level = n;
        r.error = null;

        // Extras, only once the link has answered. Failing here never loses the battery level.
        BluetoothGattService dis = link.gatt.getService(DIS);
        if (dis != null) {
            String[][] want = {{"maker", "2a29"}, {"model", "2a24"}, {"firmware", "2a26"}};
            try {
                for (String[] w : want) {
                    BluetoothGattCharacteristic c = dis.getCharacteristic(uuid(w[1]));
                    if (c == null) continue;
                    String t = new String(link.read(c), StandardCharsets.UTF_8).replace("\0", "").trim();
                    if (!t.isEmpty()) r.info.put(w[0], t.length() > 40 ? t.substring(0, 40) : t);
                }
            } catch (LinkException e) { note("Device info: " + e.getMessage()); }
        }
        return true;
    }

    /** One connection. Every connection has its own queue, so late events can't leak into the next. */
    private final class Link extends BluetoothGattCallback {
        private final LinkedBlockingQueue<Event> events = new LinkedBlockingQueue<>();
        private BluetoothGatt gatt;
        private boolean up;

        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            if (state == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) events.add(new Event(Kind.CONNECTED, status, null, null));
            else if (state == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) events.add(new Event(Kind.DISCONNECTED, status, null, null));
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) { events.add(new Event(Kind.SERVICES, status, null, null)); }
        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            byte[] v = c.getValue();
            events.add(new Event(Kind.READ, status, c.getUuid(), v == null ? new byte[0] : v.clone()));
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) { events.add(new Event(Kind.NOTIFY_ON, status, null, null)); }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] v = c.getValue();
            if (v != null) events.add(new Event(Kind.NOTIFIED, 0, c.getUuid(), v.clone()));
        }

        /** The next event of this kind, or null when the sensor stays silent. */
        private Event await(Kind kind, UUID uuid, long ms) throws LinkException, InterruptedException {
            long now = System.nanoTime(), end = now + ms * 1_000_000L, bondEnd = now + Math.max(ms, bondMs) * 1_000_000L;
            while (true) {
                if (cancelled) throw new LinkException("Stopped");
                now = System.nanoTime();
                // Android is showing its pairing question: give the person time to answer it.
                if (now >= end && !(now < bondEnd && device.getBondState() == BluetoothDevice.BOND_BONDING)) return null;
                Event e = events.poll(Math.min(200, Math.max(1, (end - now) / 1_000_000L)), TimeUnit.MILLISECONDS);
                if (e == null) continue;
                if (e.kind == Kind.DISCONNECTED) {
                    up = false;
                    throw new LinkException((kind == Kind.CONNECTED ? "Couldn't connect" : "The sensor disconnected") + " (code " + e.status + ")");
                }
                if (e.kind == kind && (uuid == null || uuid.equals(e.uuid))) return e;
            }
        }

        void connect() throws LinkException, InterruptedException {
            gatt = device.connectGatt(ctx, false, this, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) throw new LinkException("Android refused the connection");
            if (await(Kind.CONNECTED, null, connectMs) == null) throw new LinkException("Couldn't connect in time");
            up = true;
            note("Connected");
        }

        List<BluetoothGattService> discover() throws LinkException, InterruptedException {
            if (!gatt.discoverServices()) throw new LinkException("Android refused to list services");
            Event e = await(Kind.SERVICES, null, discoverMs);
            if (e == null) throw new LinkException("Silent while listing services");
            if (e.status != BluetoothGatt.GATT_SUCCESS) throw new LinkException("Listing services failed (code " + e.status + ")");
            return gatt.getServices();
        }

        byte[] read(BluetoothGattCharacteristic c) throws LinkException, InterruptedException {
            if (!gatt.readCharacteristic(c)) throw new LinkException("Android refused the read");
            Event e = await(Kind.READ, c.getUuid(), answerMs);
            if (e == null) throw new LinkException("Silent when asked for a value");
            if (e.status != BluetoothGatt.GATT_SUCCESS) throw new LinkException("Read failed (code " + e.status + ")");
            return e.value;
        }

        /** The first battery update, or null if none came and a plain read should follow. */
        byte[] subscribe(BluetoothGattCharacteristic c) throws LinkException, InterruptedException {
            BluetoothGattDescriptor d = c.getDescriptor(CCCD);
            if (d == null || !gatt.setCharacteristicNotification(c, true)) return null;
            d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            if (!gatt.writeDescriptor(d)) return null;
            if (await(Kind.NOTIFY_ON, null, answerMs) == null) throw new LinkException("Silent when subscribing");
            Event e = await(Kind.NOTIFIED, c.getUuid(), 2000);
            return e == null ? null : e.value;
        }

        void close() {
            if (gatt == null) return;
            try {
                gatt.disconnect();
                // Let the link go down before closing, so the sensor is free for the next connection.
                long end = System.nanoTime() + 1_000_000_000L;
                while (up && System.nanoTime() < end) {
                    Event e = events.poll(100, TimeUnit.MILLISECONDS);
                    if (e != null && e.kind == Kind.DISCONNECTED) up = false;
                }
            } catch (InterruptedException e) {
                cancelled = true;
            } catch (SecurityException ignored) {
            } finally {
                try { gatt.close(); } catch (SecurityException ignored) { }
            }
        }
    }
}
