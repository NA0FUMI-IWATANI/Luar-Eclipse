package app.luar.controle;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.util.Log;

import java.util.ArrayDeque;

/**
 * Reproduz o áudio interno do Eclipse (pacotes de 10 ms, IMA ADPCM
 * estéreo 32 kHz, pelo canal de dados rápido). Buffer de jitter
 * mínimo: guarda ~3 quadros (30 ms); quadro velho é descartado em
 * vez de tocar atrasado — som atrasado é pior que um clique.
 */
final class AudioPlayer {

    private static final String TAG = "LuarAudio";
    private static final int SAMPLE_RATE = 32_000;
    private static final int FRAME_SAMPLES = 320;
    private static final int TARGET_FRAMES = 3;
    private static final int MAX_FRAMES = 7;

    private final ArrayDeque<short[]> queue = new ArrayDeque<>();
    private volatile boolean running;
    private Thread thread;
    private AudioTrack track;
    private volatile float volume = 1f;
    private volatile long packetsReceived;
    private volatile long packetsDropped;
    private int lastSeq = -1;

    void setVolume(float v) {
        volume = Math.max(0f, Math.min(1.5f, v));
    }

    long received() { return packetsReceived; }
    long dropped() { return packetsDropped; }
    boolean isRunning() { return running; }

    int bufferedMs() {
        synchronized (queue) {
            return queue.size() * 10;
        }
    }

    synchronized void start() {
        if (running) return;
        try {
            int minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build())
                    .setBufferSizeInBytes(Math.max(minBuffer,
                            FRAME_SAMPLES * 2 * 2 * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(
                            AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                releaseTrack();
                return;
            }
            track.play();
        } catch (Throwable t) {
            Log.w(TAG, "iniciar reprodução de áudio", t);
            releaseTrack();
            return;
        }
        running = true;
        lastSeq = -1;
        thread = new Thread(this::loop, "luar-audio");
        thread.start();
    }

    synchronized void stop() {
        running = false;
        synchronized (queue) {
            queue.clear();
            queue.notifyAll();
        }
        releaseTrack();
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private void releaseTrack() {
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try { t.pause(); t.flush(); } catch (Throwable ignored) {}
            try { t.release(); } catch (Throwable ignored) {}
        }
    }

    /** Pacote binário do canal rápido: 'A','U',versão,seq,pred/idx L,R. */
    void onPacket(byte[] packet) {
        if (!running || packet == null || packet.length < 11 + FRAME_SAMPLES
                || packet[0] != 'A' || packet[1] != 'U') {
            return;
        }
        int seq = ((packet[3] & 0xFF) << 8) | (packet[4] & 0xFF);
        if (lastSeq >= 0) {
            int ahead = (seq - lastSeq) & 0xFFFF;
            if (ahead == 0 || ahead > 0x8000) {
                // Duplicado ou velho (chegou depois de quadros mais
                // novos): descartar, nunca tocar atrasado.
                packetsDropped++;
                return;
            }
            if (ahead > 1) packetsDropped += ahead - 1; // perdidos
        }
        lastSeq = seq;
        Adpcm left = new Adpcm();
        Adpcm right = new Adpcm();
        left.predictor = (short) ((packet[5] << 8) | (packet[6] & 0xFF));
        left.index = Math.min(88, packet[7] & 0xFF);
        right.predictor = (short) ((packet[8] << 8) | (packet[9] & 0xFF));
        right.index = Math.min(88, packet[10] & 0xFF);
        short[] pcm = new short[FRAME_SAMPLES * 2];
        float gain = volume;
        for (int i = 0; i < FRAME_SAMPLES; i++) {
            int b = packet[11 + i] & 0xFF;
            int l = left.decode((b >> 4) & 15);
            int r = right.decode(b & 15);
            pcm[i * 2] = clamp16(Math.round(l * gain));
            pcm[i * 2 + 1] = clamp16(Math.round(r * gain));
        }
        packetsReceived++;
        synchronized (queue) {
            // Fila cheia = estamos atrasados: joga fora o mais velho.
            while (queue.size() >= MAX_FRAMES) {
                queue.pollFirst();
                packetsDropped++;
            }
            queue.addLast(pcm);
            queue.notifyAll();
        }
    }

    private void loop() {
        boolean primed = false;
        while (running) {
            short[] frame;
            synchronized (queue) {
                while (running && queue.isEmpty()) {
                    primed = false;
                    try {
                        queue.wait(200);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (!running) return;
                if (!primed && queue.size() < TARGET_FRAMES) {
                    // Junta ~30 ms antes de começar, para o jitter da
                    // rede não virar picote; depois toca contínuo.
                    try {
                        queue.wait(15);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!running) return;
                }
                primed = true;
                frame = queue.pollFirst();
            }
            AudioTrack t = track;
            if (t == null || frame == null) continue;
            try {
                t.write(frame, 0, frame.length, AudioTrack.WRITE_BLOCKING);
            } catch (Throwable e) {
                Log.w(TAG, "escrever áudio", e);
                return;
            }
        }
    }

    private static short clamp16(int v) {
        return (short) Math.max(-32768, Math.min(32767, v));
    }
}
