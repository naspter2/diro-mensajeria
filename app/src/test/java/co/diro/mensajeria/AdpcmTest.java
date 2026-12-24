package co.diro.mensajeria;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AdpcmTest {
    @Test
    public void laVozSobreviveLaCompresion() {
        Adpcm encoder = new Adpcm();
        double signal = 0;
        double noise = 0;
        for (int f = 0; f < 20; f++) {
            short[] pcm = new short[Adpcm.SAMPLES];
            for (int i = 0; i < pcm.length; i++) {
                double t = (f * Adpcm.SAMPLES + i) / (double) Adpcm.SAMPLE_RATE;
                pcm[i] = (short) (9000 * Math.sin(2 * Math.PI * 300 * t) + 4000 * Math.sin(2 * Math.PI * 1100 * t));
            }
            byte[] frame = encoder.encode(pcm);
            assertEquals(Adpcm.FRAME_BYTES, frame.length);
            short[] out = Adpcm.decode(frame);
            if (f == 0) continue; // el primer cuadro arranca sin adaptar
            for (int i = 0; i < pcm.length; i++) {
                signal += pcm[i] * (double) pcm[i];
                noise += Math.pow(pcm[i] - out[i], 2);
            }
        }
        assertTrue(10 * Math.log10(signal / noise) > 20);
    }

    @Test
    public void rechazaCuadrosInvalidos() {
        assertNull(Adpcm.decode(new byte[3]));
        byte[] frame = new byte[Adpcm.FRAME_BYTES];
        frame[2] = 89;
        assertNull(Adpcm.decode(frame));
        frame[2] = -1;
        assertNull(Adpcm.decode(frame));
    }
}
