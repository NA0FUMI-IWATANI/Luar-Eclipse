package app.eclipse.host;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.util.Log;

/**
 * Áudio interno do host (som do jogo/app) via AudioPlaybackCapture,
 * usando o mesmo aceite de MediaProjection da captura de tela.
 *
 * O SDK WebRTC não expõe entrada para esse áudio na faixa de mídia
 * (o módulo de áudio dele só grava microfone), então os quadros vão
 * pelo canal de dados rápido (sem ordem/retransmissão): pacotes de
 * 10 ms em IMA ADPCM estéreo 32 kHz (~256 kbps), com descarte de
 * quadro velho em vez de fila — o som acompanha o vídeo sem acumular
 * atraso. Pacote perdido vira um clique de 10 ms, nunca dessincronia.
 *
 * Limites honestos: exige a permissão RECORD_AUDIO concedida ao
 * Eclipse (regra do Android para capturar áudio, mesmo sem usar o
 * microfone) e apps podem bloquear a captura do próprio áudio
 * (nesses, chega silêncio).
 */
final class AudioCapture {

    private static final String TAG = "EclipseAudio";
    static final int SAMPLE_RATE = 32_000;
    static final int FRAME_SAMPLES = 320; // 10 ms por canal
    static final int PACKET_BYTES = 11 + FRAME_SAMPLES; // cabeçalho + nibbles

    interface Sink {
        /** true se o pacote foi enviado (false = descartado p/ não enfileirar). */
        boolean send(byte[] packet);
    }

    private final Context context;
    private final Sink sink;
    private volatile boolean running;
    private Thread thread;
    private AudioRecord record;
    private volatile String status = "off";
    private volatile long packetsSent;
    private volatile long packetsDropped;
    private long lastFailMs;

    AudioCapture(Context context, Sink sink) {
        this.context = context.getApplicationContext();
        this.sink = sink;
    }

    String status() { return status; }
    boolean isRunning() { return running; }
    long sent() { return packetsSent; }
    long dropped() { return packetsDropped; }

    synchronized void start(MediaProjection projection) {
        if (running) return;
        // Erro recente: não ficar tentando recriar o AudioRecord a
        // cada ciclo de estatísticas.
        if (status.startsWith("erro")
                && System.currentTimeMillis() - lastFailMs < 15_000) {
            return;
        }
        if (projection == null) {
            status = "sem-captura";
            return;
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            // Sem esta permissão o Android não deixa capturar nem o
            // áudio interno. O Eclipse pede na tela inicial.
            status = "sem-permissao";
            return;
        }
        try {
            AudioPlaybackCaptureConfiguration config =
                    new AudioPlaybackCaptureConfiguration.Builder(projection)
                            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                            .addMatchingUsage(AudioAttributes.USAGE_GAME)
                            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                            .build();
            int minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int bufferSize = Math.max(minBuffer,
                    FRAME_SAMPLES * 2 * 2 * 4);
            record = new AudioRecord.Builder()
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                            .build())
                    .setBufferSizeInBytes(bufferSize)
                    .setAudioPlaybackCaptureConfig(config)
                    .build();
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                status = "erro-inicializar";
                lastFailMs = System.currentTimeMillis();
                releaseRecord();
                return;
            }
            record.startRecording();
            if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                status = "erro-iniciar";
                lastFailMs = System.currentTimeMillis();
                releaseRecord();
                return;
            }
        } catch (Throwable t) {
            Log.w(TAG, "iniciar captura de áudio", t);
            status = "erro:" + t.getClass().getSimpleName();
            lastFailMs = System.currentTimeMillis();
            releaseRecord();
            return;
        }
        running = true;
        status = "ligado";
        thread = new Thread(this::loop, "eclipse-audio");
        thread.start();
        Log.i(TAG, "áudio interno ligado");
    }

    synchronized void stop() {
        running = false;
        if (status.equals("ligado")) status = "off";
        releaseRecord();
        Thread t = thread;
        thread = null;
        if (t != null) t.interrupt();
    }

    private void releaseRecord() {
        AudioRecord r = record;
        record = null;
        if (r != null) {
            try { r.stop(); } catch (Throwable ignored) {}
            try { r.release(); } catch (Throwable ignored) {}
        }
    }

    private void loop() {
        short[] pcm = new short[FRAME_SAMPLES * 2];
        byte[] packet = new byte[PACKET_BYTES];
        Adpcm left = new Adpcm();
        Adpcm right = new Adpcm();
        int seq = 0;
        while (running) {
            AudioRecord r = record;
            if (r == null) break;
            int filled = 0;
            while (running && filled < pcm.length) {
                int read;
                try {
                    read = r.read(pcm, filled, pcm.length - filled,
                            AudioRecord.READ_BLOCKING);
                } catch (Throwable t) {
                    read = -1;
                }
                if (read <= 0) {
                    if (running) {
                        status = "erro-leitura";
                        Log.w(TAG, "leitura de áudio falhou: " + read);
                    }
                    running = false;
                    break;
                }
                filled += read;
            }
            if (!running || filled < pcm.length) break;

            // Cabeçalho: 'A','U', versão, seq, preditor/índice L e R.
            // O preditor do cabeçalho é o estado ANTES deste quadro:
            // o Luar reinicia o decodificador nele a cada pacote.
            packet[0] = 'A';
            packet[1] = 'U';
            packet[2] = 1;
            packet[3] = (byte) (seq >> 8);
            packet[4] = (byte) seq;
            packet[5] = (byte) (left.predictor >> 8);
            packet[6] = (byte) left.predictor;
            packet[7] = (byte) left.index;
            packet[8] = (byte) (right.predictor >> 8);
            packet[9] = (byte) right.predictor;
            packet[10] = (byte) right.index;
            seq = (seq + 1) & 0xFFFF;
            for (int i = 0; i < FRAME_SAMPLES; i++) {
                int l = left.encode(pcm[i * 2]);
                int rr = right.encode(pcm[i * 2 + 1]);
                packet[11 + i] = (byte) ((l << 4) | rr);
            }
            if (sink.send(packet.clone())) {
                packetsSent++;
            } else {
                packetsDropped++;
            }
        }
        running = false;
    }
}
