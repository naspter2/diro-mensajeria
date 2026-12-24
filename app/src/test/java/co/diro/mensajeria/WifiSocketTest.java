package co.diro.mensajeria;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import javax.crypto.spec.SecretKeySpec;

public class WifiSocketTest {
    @Test
    public void soloDescifraElMismoEquipoYCanal() throws Exception {
        SecretKeySpec key = WifiSocket.deriveKey("clave del equipo", "general");
        byte[] plain = {1, 2, 3};
        byte[] packet = WifiSocket.encrypt(key, plain);
        assertArrayEquals(plain, WifiSocket.decrypt(key, packet, packet.length));
        assertNull(WifiSocket.decrypt(WifiSocket.deriveKey("otra clave larga", "general"), packet, packet.length));
        assertNull(WifiSocket.decrypt(WifiSocket.deriveKey("clave del equipo", "bodega"), packet, packet.length));
        assertNull(WifiSocket.decrypt(key, packet, 5));
        packet[packet.length - 1] ^= 1;
        assertNull(WifiSocket.decrypt(key, packet, packet.length));
    }
}
