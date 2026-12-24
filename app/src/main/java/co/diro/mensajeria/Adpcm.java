package co.diro.mensajeria;

/**
 * Compresión IMA ADPCM: 60 ms de voz a 8 kHz caben en 244 bytes (4 de cabecera y 240 de audio).
 * shortcut: calidad de llamada telefónica y unos 4 KB por segundo y oyente, pasar a Opus si se pide mejor sonido.
 */
final class Adpcm {
    static final int SAMPLE_RATE = 8000;
    static final int SAMPLES = 480;
    static final int FRAME_BYTES = 4 + SAMPLES / 2;

    private static final int[] INDEX_STEP = {-1, -1, -1, -1, 2, 4, 6, 8};
    private static final int[] STEPS = {
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97,
        107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428,
        4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350,
        22385, 24623, 27086, 29794, 32767};

    private int predicted;
    private int index;

    byte[] encode(short[] pcm) {
        byte[] frame = new byte[FRAME_BYTES];
        predicted = pcm[0];
        frame[0] = (byte) predicted;
        frame[1] = (byte) (predicted >> 8);
        frame[2] = (byte) index;
        for (int i = 0; i < SAMPLES; i++) {
            int step = STEPS[index];
            int diff = pcm[i] - predicted;
            int code = diff < 0 ? 8 : 0;
            diff = Math.abs(diff);
            if (diff >= step) { code |= 4; diff -= step; }
            if (diff >= step >> 1) { code |= 2; diff -= step >> 1; }
            if (diff >= step >> 2) code |= 1;
            apply(code);
            frame[4 + i / 2] |= (byte) (code << (i % 2 * 4));
        }
        return frame;
    }

    /** Devuelve null si el cuadro no es válido: llega de la red. */
    static short[] decode(byte[] frame) {
        if (frame.length != FRAME_BYTES || frame[2] < 0 || frame[2] >= STEPS.length) return null;
        Adpcm state = new Adpcm();
        state.predicted = (short) (frame[0] & 0xFF | frame[1] << 8);
        state.index = frame[2];
        short[] pcm = new short[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            state.apply(frame[4 + i / 2] >> (i % 2 * 4) & 15);
            pcm[i] = (short) state.predicted;
        }
        return pcm;
    }

    private void apply(int code) {
        int step = STEPS[index];
        int delta = step >> 3;
        if ((code & 4) != 0) delta += step;
        if ((code & 2) != 0) delta += step >> 1;
        if ((code & 1) != 0) delta += step >> 2;
        predicted += (code & 8) != 0 ? -delta : delta;
        predicted = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, predicted));
        index = Math.max(0, Math.min(STEPS.length - 1, index + INDEX_STEP[code & 7]));
    }
}
