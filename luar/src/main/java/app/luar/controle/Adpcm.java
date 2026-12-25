package app.luar.controle;

/**
 * IMA ADPCM (4 bits/amostra): comprime o áudio interno do host para
 * ~256 kbps estéreo a 32 kHz sem o atraso de um codec com janela
 * grande. Cada pacote carrega preditor/índice dos dois canais, então
 * um pacote perdido no canal rápido não dessincroniza o resto.
 */
final class Adpcm {

    static final int[] STEP = {
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31,
            34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130,
            143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449,
            494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411,
            1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026,
            4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442,
            11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623,
            27086, 29794, 32767
    };
    static final int[] INDEX_ADJUST = {
            -1, -1, -1, -1, 2, 4, 6, 8,
            -1, -1, -1, -1, 2, 4, 6, 8
    };

    int predictor;
    int index;

    int encode(int sample) {
        int step = STEP[index];
        int diff = sample - predictor;
        int nibble = 0;
        if (diff < 0) {
            nibble = 8;
            diff = -diff;
        }
        int delta = step >> 3;
        if (diff >= step) {
            nibble |= 4;
            diff -= step;
            delta += step;
        }
        if (diff >= (step >> 1)) {
            nibble |= 2;
            diff -= (step >> 1);
            delta += (step >> 1);
        }
        if (diff >= (step >> 2)) {
            nibble |= 1;
            delta += (step >> 2);
        }
        predictor += (nibble & 8) != 0 ? -delta : delta;
        if (predictor > 32767) predictor = 32767;
        if (predictor < -32768) predictor = -32768;
        index += INDEX_ADJUST[nibble];
        if (index < 0) index = 0;
        if (index > 88) index = 88;
        return nibble;
    }

    int decode(int nibble) {
        int step = STEP[index];
        int delta = step >> 3;
        if ((nibble & 4) != 0) delta += step;
        if ((nibble & 2) != 0) delta += (step >> 1);
        if ((nibble & 1) != 0) delta += (step >> 2);
        predictor += (nibble & 8) != 0 ? -delta : delta;
        if (predictor > 32767) predictor = 32767;
        if (predictor < -32768) predictor = -32768;
        index += INDEX_ADJUST[nibble & 15];
        if (index < 0) index = 0;
        if (index > 88) index = 88;
        return predictor;
    }
}
