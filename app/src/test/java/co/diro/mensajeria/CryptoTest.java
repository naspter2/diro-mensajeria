package co.diro.mensajeria;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import javax.crypto.spec.SecretKeySpec;

public class CryptoTest {
    @Test
    public void soloDescifraLaMismaLlave() throws Exception {
        String luis = Crypto.userKey("Luis", "secreta1", "ABCDEFGHJKMN");
        assertEquals(luis, Crypto.userKey("luis", "secreta1", "ABCDEFGHJKMN"));
        SecretKeySpec key = Crypto.key(luis);
        byte[] plain = {1, 2, 3};
        byte[] sealed = Crypto.encrypt(key, plain);
        assertArrayEquals(plain, Crypto.decrypt(key, sealed, sealed.length));
        assertNull(Crypto.decrypt(Crypto.key(Crypto.userKey("Ana", "secreta1", "ABCDEFGHJKMN")), sealed, sealed.length));
        assertNull(Crypto.decrypt(Crypto.key(Crypto.teamKey("ABCDEFGHJKMN")), sealed, sealed.length));
        assertNull(Crypto.decrypt(key, sealed, 5));
        sealed[sealed.length - 1] ^= 1;
        assertNull(Crypto.decrypt(key, sealed, sealed.length));
    }
}
