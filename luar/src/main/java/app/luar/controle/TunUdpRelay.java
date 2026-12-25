package app.luar.controle;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Relay UDP local para o modo Tailscale quando o WebRTC NÃO coleta o
 * candidato host da TUN (100.x) neste aparelho.
 *
 * Por que isso acontece: o NetworkMonitorAutoDetect do SDK enumera as
 * redes via ConnectivityManager e descarta a rede quando
 * getNetworkInfo()/getLinkProperties() voltam nulos ou o tipo mapeia
 * para CONNECTION_NONE — comportamento que varia por fabricante/versão
 * do Android para a rede VPN. No POCO F5 (Eclipse) a TUN é coletada;
 * no aparelho do Luar, não — mesmo com o field trial
 * getAllNetworksFromCache:false e factory nova por conexão. Sem
 * candidato host100, o ICE fica em checking para sempre.
 *
 * Correção (v2, dois sockets): anunciamos ao parceiro um candidato
 * host sintético (nosso IP 100.x + porta do relay) e fazemos ponte:
 *
 *   parceiro 100.x ⇄ socket TUN (bindNetwork na VPN) ⇄ socket local
 *                     ⇄ socket ICE real do WebRTC
 *
 * Dois sockets porque um só não serve: com bindNetwork(VPN) TODA
 * saída é forçada para dentro do túnel, inclusive a perna local até
 * o socket ICE (que mora num IP Wi-Fi/celular) — o Tailscale
 * descartaria. Então a perna TUN usa bindNetwork (garante saída pelo
 * túnel com origem 100.x mesmo se a interface TUN não aparecer no
 * NetworkInterface) e a perna local é um socket comum. Para o ICE
 * local, o "parceiro" aparece no endereço do socket local (candidato
 * peer-reflexive); a mídia dele volta para cá e sai pela TUN com
 * origem exatamente o candidato sintético anunciado. DTLS/SRTP,
 * vídeo, som e canais de dados passam sem saber do relay.
 *
 * O endereço do parceiro é aprendido do primeiro pacote que chega
 * pela TUN; o endereço do socket ICE local é aprendido da primeira
 * resposta dele (antes disso, o pacote do parceiro é entregue a
 * todos os endereços locais candidatos na porta do ICE).
 */
final class TunUdpRelay {

    private static final String TAG = "TunUdpRelay";

    private DatagramSocket tunSocket;
    private DatagramSocket localSocket;
    private volatile boolean running;
    private volatile int generation;
    private volatile InetSocketAddress peer;
    private volatile InetSocketAddress learnedLocalIce;
    private volatile List<InetSocketAddress> localTargets = new ArrayList<>();
    volatile long fromPeer;
    volatile long fromLocal;
    /** Como o socket TUN foi preso: "bindNetwork+IP", "bindNetwork",
     *  "IP" ou "wildcard⚠️" — vai para o diagnóstico. */
    volatile String mode = "—";
    volatile String lastError = "";
    volatile boolean vpnVisible;

    /** Rede VPN (Tailscale) visível para este app, ou null. Se o app
     *  estiver excluído da VPN, ela some daqui — e isso é diagnóstico. */
    static Network findVpnNetwork(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return null;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps != null && caps.hasTransport(
                        NetworkCapabilities.TRANSPORT_VPN)) {
                    return n;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "findVpnNetwork", t);
        }
        return null;
    }

    /** IP 100.64/10 da rede VPN via LinkProperties, ou null. Funciona
     *  mesmo quando a interface TUN não aparece no NetworkInterface. */
    static String vpnTunIp(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network vpn = findVpnNetwork(ctx);
            if (cm == null || vpn == null) return null;
            LinkProperties lp = cm.getLinkProperties(vpn);
            if (lp == null) return null;
            for (LinkAddress la : lp.getLinkAddresses()) {
                InetAddress addr = la.getAddress();
                if (addr instanceof Inet4Address
                        && isTailscaleIp(addr.getHostAddress())) {
                    return addr.getHostAddress();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "vpnTunIp", t);
        }
        return null;
    }

    static boolean isTailscaleIp(String ip) {
        if (ip == null) return false;
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) return false;
        try {
            int first = Integer.parseInt(parts[0]);
            int second = Integer.parseInt(parts[1]);
            return first == 100 && second >= 64 && second <= 127;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Sobe o relay; devolve a porta anunciada (socket TUN) ou -1.
     * Quem chama precisa do tunIp de alguma fonte (interface,
     * LinkProperties ou endereço local da sinalização) para anunciar
     * o candidato sintético; sem ele o relay até sobe com
     * bindNetwork, mas não há endereço para anunciar.
     */
    synchronized int start(Context ctx, String tunIp,
                           List<InetSocketAddress> targets) {
        try {
            if (isRunning()) {
                setLocalTargets(targets);
                return tunSocket.getLocalPort();
            }
            stopLocked();
            localTargets = new ArrayList<>(targets);
            learnedLocalIce = null;
            peer = null;
            fromPeer = 0;
            fromLocal = 0;
            lastError = "";

            Network vpn = ctx != null ? findVpnNetwork(ctx) : null;
            vpnVisible = vpn != null;
            tunSocket = openTunSocket(vpn, tunIp);
            if (tunSocket == null) return -1;
            localSocket = new DatagramSocket(0);
            tuneBuffers(tunSocket);
            tuneBuffers(localSocket);
            // DSCP EF (expedited forwarding) no socket do túnel:
            // quem respeitar QoS no caminho prioriza o vídeo.
            try { tunSocket.setTrafficClass(0xB8); }
            catch (Exception ignored) {}
            running = true;
            int gen = ++generation;
            Thread t1 = new Thread(() -> tunLoop(gen), "tun-relay-in");
            Thread t2 = new Thread(() -> localLoop(gen), "tun-relay-out");
            t1.setDaemon(true);
            t2.setDaemon(true);
            // A ponte está no caminho do vídeo/comandos: prioridade
            // máxima para o repasse não esperar atrás de trabalho
            // de fundo (cada ms aqui é input lag direto).
            t1.setPriority(Thread.MAX_PRIORITY);
            t2.setPriority(Thread.MAX_PRIORITY);
            t1.start();
            t2.start();
            Log.i(TAG, "relay no ar porta " + tunSocket.getLocalPort()
                    + " modo " + mode + " alvos locais " + localTargets);
            return tunSocket.getLocalPort();
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName()
                    + (t.getMessage() != null ? ": " + t.getMessage() : "");
            Log.w(TAG, "não consegui subir o relay da TUN", t);
            stopLocked();
            return -1;
        }
    }

    /** Tenta, nesta ordem: bindNetwork+IP da TUN, bindNetwork
     *  wildcard, IP da TUN sem bindNetwork, wildcard puro. */
    private DatagramSocket openTunSocket(Network vpn, String tunIp) {
        StringBuilder errors = new StringBuilder();
        if (vpn != null && tunIp != null) {
            DatagramSocket s = tryOpen(vpn, tunIp, errors);
            if (s != null) { mode = "bindNetwork+IP"; return s; }
        }
        if (vpn != null) {
            DatagramSocket s = tryOpen(vpn, null, errors);
            if (s != null) { mode = "bindNetwork"; return s; }
        }
        if (tunIp != null) {
            DatagramSocket s = tryOpen(null, tunIp, errors);
            if (s != null) { mode = "IP"; return s; }
        }
        DatagramSocket s = tryOpen(null, null, errors);
        if (s != null) { mode = "wildcard⚠️"; return s; }
        lastError = errors.toString();
        mode = "falhou";
        return null;
    }

    private DatagramSocket tryOpen(Network vpn, String bindIp,
                                   StringBuilder errors) {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket(null);
            if (vpn != null) vpn.bindSocket(s);
            if (bindIp != null) {
                s.bind(new InetSocketAddress(
                        InetAddress.getByName(bindIp), 0));
            } else {
                s.bind(new InetSocketAddress(0));
            }
            return s;
        } catch (Throwable t) {
            errors.append(t.getClass().getSimpleName()).append(' ');
            try { if (s != null) s.close(); } catch (Throwable ignored) {}
            return null;
        }
    }

    private static void tuneBuffers(DatagramSocket s) {
        // Vídeo até 15 Mbps: buffers generosos para não descartar
        // rajadas enquanto a thread repassa.
        try { s.setReceiveBufferSize(1 << 20); } catch (Exception ignored) {}
        try { s.setSendBufferSize(1 << 20); } catch (Exception ignored) {}
    }

    /** ICE restart troca a porta do socket local: reaponta a ponte. */
    synchronized void setLocalTargets(List<InetSocketAddress> targets) {
        localTargets = new ArrayList<>(targets);
        learnedLocalIce = null;
    }

    synchronized void stop() {
        stopLocked();
    }

    private void stopLocked() {
        running = false;
        generation++;
        try { if (tunSocket != null) tunSocket.close(); }
        catch (Throwable ignored) {}
        try { if (localSocket != null) localSocket.close(); }
        catch (Throwable ignored) {}
        tunSocket = null;
        localSocket = null;
        peer = null;
        learnedLocalIce = null;
    }

    boolean isRunning() {
        return running && tunSocket != null && !tunSocket.isClosed()
                && localSocket != null && !localSocket.isClosed();
    }

    int port() {
        return isRunning() ? tunSocket.getLocalPort() : -1;
    }

    /** Parceiro → TUN → socket local → ICE real. */
    private void tunLoop(int gen) {
        byte[] buf = new byte[65535];
        while (running && gen == generation) {
            DatagramSocket in = tunSocket;
            DatagramSocket out = localSocket;
            if (in == null || out == null) return;
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                in.receive(pkt);
                peer = new InetSocketAddress(pkt.getAddress(), pkt.getPort());
                fromPeer++;
                InetSocketAddress learned = learnedLocalIce;
                if (learned != null) {
                    out.send(new DatagramPacket(pkt.getData(),
                            pkt.getOffset(), pkt.getLength(), learned));
                } else {
                    // Ainda não sabemos em qual IP local o socket ICE
                    // mora (candidato mascarado .local): entrega em
                    // todos os endereços locais na porta do ICE; a
                    // resposta revela o certo.
                    for (InetSocketAddress target : localTargets) {
                        try {
                            out.send(new DatagramPacket(pkt.getData(),
                                    pkt.getOffset(), pkt.getLength(),
                                    target));
                        } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable t) {
                if (running && gen == generation) {
                    lastError = "tunLoop: " + t.getClass().getSimpleName();
                    Log.w(TAG, "relay tunLoop", t);
                }
                return;
            }
        }
    }

    /** ICE real → socket local → TUN → parceiro. */
    private void localLoop(int gen) {
        byte[] buf = new byte[65535];
        while (running && gen == generation) {
            DatagramSocket in = localSocket;
            DatagramSocket out = tunSocket;
            if (in == null || out == null) return;
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                in.receive(pkt);
                learnedLocalIce = new InetSocketAddress(
                        pkt.getAddress(), pkt.getPort());
                InetSocketAddress dst = peer;
                if (dst == null) continue;
                fromLocal++;
                out.send(new DatagramPacket(pkt.getData(),
                        pkt.getOffset(), pkt.getLength(), dst));
            } catch (Throwable t) {
                if (running && gen == generation) {
                    lastError = "localLoop: " + t.getClass().getSimpleName();
                    Log.w(TAG, "relay localLoop", t);
                }
                return;
            }
        }
    }
}
