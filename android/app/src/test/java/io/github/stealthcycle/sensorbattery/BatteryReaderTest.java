package io.github.stealthcycle.sensorbattery;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import android.bluetooth.*;
import org.junit.Test;
import java.util.*;

@SuppressWarnings("deprecation")
public class BatteryReaderTest {
    private int connections;

    /** What a simulated sensor does on its n-th connection. */
    enum Link { ANSWERS, SILENT_READ, SILENT_SERVICES, DROPS, NO_CONNECT, NO_BATTERY, NOTIFY_ONLY, READ_ERROR, BAD_VALUE }

    private BluetoothGattCharacteristic ch(UUID u, byte[] v) {
        BluetoothGattCharacteristic c = mock(BluetoothGattCharacteristic.class);
        when(c.getUuid()).thenReturn(u);
        when(c.getValue()).thenReturn(v);
        when(c.getProperties()).thenReturn(BluetoothGattCharacteristic.PROPERTY_READ | BluetoothGattCharacteristic.PROPERTY_NOTIFY);
        BluetoothGattDescriptor d = mock(BluetoothGattDescriptor.class);
        when(c.getDescriptor(BatteryReader.CCCD)).thenReturn(d);
        return c;
    }

    private BluetoothGatt gatt(Link l, BluetoothGattCallback cb) {
        BluetoothGatt g = mock(BluetoothGatt.class);
        BluetoothGattCharacteristic level = ch(BatteryReader.LEVEL, new byte[]{(byte) (l == Link.BAD_VALUE ? 200 : 57)});
        BluetoothGattCharacteristic maker = ch(BatteryReader.uuid("2a29"), "Magene\0".getBytes());
        BluetoothGattService bs = mock(BluetoothGattService.class), dis = mock(BluetoothGattService.class);
        when(bs.getUuid()).thenReturn(BatteryReader.BATTERY);
        when(bs.getCharacteristic(BatteryReader.LEVEL)).thenReturn(level);
        when(dis.getUuid()).thenReturn(BatteryReader.DIS);
        when(dis.getCharacteristic(BatteryReader.uuid("2a29"))).thenReturn(maker);
        when(g.getServices()).thenReturn(l == Link.NO_BATTERY ? List.of(dis) : List.of(bs, dis));
        when(g.getService(BatteryReader.BATTERY)).thenReturn(l == Link.NO_BATTERY ? null : bs);
        when(g.getService(BatteryReader.DIS)).thenReturn(dis);
        when(g.discoverServices()).thenAnswer(x -> { if (l != Link.SILENT_SERVICES) cb.onServicesDiscovered(g, 0); return true; });
        when(g.setCharacteristicNotification(any(), anyBoolean())).thenReturn(true);
        when(g.writeDescriptor(any())).thenAnswer(x -> {
            if (l == Link.SILENT_READ) return true;
            cb.onDescriptorWrite(g, x.getArgument(0), 0); cb.onCharacteristicChanged(g, level); return true; });
        when(g.readCharacteristic(any())).thenAnswer(x -> {
            if (l == Link.SILENT_READ || l == Link.NOTIFY_ONLY) return true;
            if (l == Link.DROPS) cb.onConnectionStateChange(g, 19, BluetoothProfile.STATE_DISCONNECTED);
            else cb.onCharacteristicRead(g, x.getArgument(0), l == Link.READ_ERROR ? 133 : 0);
            return true; });
        doAnswer(x -> { cb.onConnectionStateChange(g, 0, BluetoothProfile.STATE_DISCONNECTED); return null; }).when(g).disconnect();
        return g;
    }

    private final List<BluetoothGatt> gatts = new ArrayList<>();

    private BatteryReader.Result run(Link... links) {
        BluetoothDevice dev = mock(BluetoothDevice.class);
        when(dev.connectGatt(any(), anyBoolean(), any(), anyInt())).thenAnswer(x -> {
            Link l = links[Math.min(connections++, links.length - 1)];
            BluetoothGattCallback cb = x.getArgument(2);
            BluetoothGatt g = gatt(l, cb);
            gatts.add(g);
            if (l == Link.NO_CONNECT) cb.onConnectionStateChange(g, 133, BluetoothProfile.STATE_DISCONNECTED);
            else cb.onConnectionStateChange(g, 0, BluetoothProfile.STATE_CONNECTED);
            return g;
        });
        BatteryReader r = new BatteryReader(null, dev, m -> { });
        r.connectMs = r.answerMs = r.discoverMs = 60; r.settleMs = r.restMs = 1;
        BatteryReader.Result out = r.run();
        for (BluetoothGatt g : gatts) verify(g).close(); // never leak a connection
        return out;
    }

    private void expect(Integer level, int conns, BatteryReader.Result r) {
        assertEquals(r.log.toString(), level, r.level);
        assertEquals(r.log.toString(), conns, connections);
    }

    @Test public void answersFirstTime() {
        BatteryReader.Result r = run(Link.ANSWERS);
        expect(57, 1, r); assertEquals("Magene", r.info.get("maker")); assertNull(r.error);
    }
    @Test public void quietLinksAreReplaced() { expect(57, 3, run(Link.SILENT_READ, Link.SILENT_SERVICES, Link.ANSWERS)); }
    @Test public void droppedAndFailedReadsAreRetried() { expect(57, 4, run(Link.DROPS, Link.READ_ERROR, Link.BAD_VALUE, Link.ANSWERS)); }
    @Test public void fourthTrySubscribes() { expect(57, 4, run(Link.NOTIFY_ONLY)); }
    @Test public void alwaysQuietGivesUpAfterSix() { BatteryReader.Result r = run(Link.SILENT_READ); expect(null, 6, r); assertTrue(r.connected); assertNotNull(r.error); }
    @Test public void unreachableGivesUpAfterTwo() { BatteryReader.Result r = run(Link.NO_CONNECT); expect(null, 2, r); assertFalse(r.connected); }
    @Test public void noBatteryServiceStopsAtOnce() { BatteryReader.Result r = run(Link.NO_BATTERY); expect(null, 1, r); assertTrue(r.missing); }
    @Test public void firstConnectFailureIsRetried() { expect(57, 2, run(Link.NO_CONNECT, Link.ANSWERS)); }
}
