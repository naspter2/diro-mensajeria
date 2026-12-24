package co.diro.mensajeria;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Request;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * Canal sin servidor: los celulares del mismo WiFi se hablan directo.
 * Da los mismos mensajes que server.js, así RadioService no distingue uno de otro.
 * Todo va cifrado con la clave del equipo y el canal; lo que no se puede descifrar se ignora.
 */
final class WifiSocket implements WebSocket {
    static final int PORT = 47474;
    private static final int HELLO_MS = 2000;
    private static final int GONE_MS = 10000;
    private static final int SILENCE_MS = 1000;
    private static final int MAX_PACKET = 1024;
    private static final int NONCE_BYTES = 12;
    private static final int HEADER_BYTES = 1 + Long.BYTES; // tipo y quién lo manda
    private static final byte HELLO = 'H';
    private static final byte AUDIO = 'A';
    private static final byte END = 'E';
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final class Peer {
        String name;
        InetAddress address;
        long seen;
    }

    private final long id = RANDOM.nextLong();
    private final String name;
    private final WebSocketListener listener;
    private final ExecutorService out = Executors.newSingleThreadExecutor(); // Android prohíbe usar la red en el hilo principal
    private final Map<Long, Peer> peers = new TreeMap<>();
    private volatile SecretKeySpec key;
    private volatile DatagramSocket udp;
    private volatile boolean closed;
    private Long speaker;
    private long lastAudio;
    private long nextHello;
    private boolean talking;

    WifiSocket(String name, String channel, String teamKey, Callable<DatagramSocket> open, WebSocketListener listener) {
        this.name = name;
        this.listener = listener;
        new Thread(() -> run(channel, teamKey, open), "wifi").start();
    }

    private void run(String channel, String teamKey, Callable<DatagramSocket> open) {
        try {
            key = deriveKey(teamKey, channel);
            udp = open.call();
            udp.setSoTimeout(200);
            listener.onOpen(this, null);
            announceUsers();
            DatagramPacket packet = new DatagramPacket(new byte[MAX_PACKET], MAX_PACKET);
            while (!closed) {
                long now = System.nanoTime() / 1_000_000;
                if (nextHello == 0 || now >= nextHello) {
                    nextHello = now + HELLO_MS;
                    sayHello();
                }
                expire(now);
                packet.setLength(MAX_PACKET);
                try {
                    udp.receive(packet);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                byte[] plain = decrypt(key, packet.getData(), packet.getLength());
                if (plain != null && plain.length >= HEADER_BYTES) receive(plain, packet.getAddress(), now);
            }
        } catch (Exception e) {
            if (!closed) listener.onFailure(this, e, null);
        } finally {
            cancel();
        }
    }

    static SecretKeySpec deriveKey(String teamKey, String channel) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(teamKey.toCharArray(),
                ("diro " + channel).getBytes(StandardCharsets.UTF_8), 100_000, 256);
        return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(), "AES");
    }

    static byte[] encrypt(SecretKeySpec key, byte[] plain) throws GeneralSecurityException {
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        byte[] sealed = cipher.doFinal(plain);
        return ByteBuffer.allocate(NONCE_BYTES + sealed.length).put(nonce).put(sealed).array();
    }

    /** Devuelve null si el paquete es de otro equipo, de otro canal o está alterado. */
    static byte[] decrypt(SecretKeySpec key, byte[] packet, int length) {
        if (length <= NONCE_BYTES) return null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, packet, 0, NONCE_BYTES));
            return cipher.doFinal(packet, NONCE_BYTES, length - NONCE_BYTES);
        } catch (GeneralSecurityException e) {
            return null;
        }
    }

    private byte[] seal(byte type, byte[] body) throws GeneralSecurityException {
        return encrypt(key, ByteBuffer.allocate(HEADER_BYTES + body.length).put(type).putLong(id).put(body).array());
    }

    /** El saludo va a toda la red para descubrir gente, y directo a los conocidos porque el WiFi pierde muchas difusiones. */
    private void sayHello() throws IOException, GeneralSecurityException {
        byte[] body = name.getBytes(StandardCharsets.UTF_8);
        byte[] packet = seal(HELLO, body);
        boolean sent = false;
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!network.isUp() || network.isLoopback()) continue;
            for (InterfaceAddress address : network.getInterfaceAddresses()) {
                if (address.getBroadcast() == null) continue;
                try {
                    udp.send(new DatagramPacket(packet, packet.length, address.getBroadcast(), PORT));
                    sent = true;
                } catch (IOException ignored) { // una red que no es la del WiFi
                }
            }
        }
        if (!sent) throw new IOException("No hay WiFi");
        sendToPeers(HELLO, body);
    }

    private synchronized void sendToPeers(byte type, byte[] body) {
        if (closed || peers.isEmpty()) return;
        List<InetAddress> addresses = new ArrayList<>();
        for (Peer peer : peers.values()) addresses.add(peer.address);
        out.execute(() -> {
            try {
                byte[] packet = seal(type, body);
                for (InetAddress address : addresses) {
                    try {
                        udp.send(new DatagramPacket(packet, packet.length, address, PORT));
                    } catch (IOException ignored) { // ese celular se fue; expire() lo saca de la lista
                    }
                }
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private synchronized void receive(byte[] plain, InetAddress address, long now) {
        ByteBuffer buffer = ByteBuffer.wrap(plain);
        byte type = buffer.get();
        long from = buffer.getLong();
        if (from == id) return;
        byte[] body = new byte[buffer.remaining()];
        buffer.get(body);

        Peer peer = peers.get(from);
        boolean isNew = peer == null;
        if (isNew) {
            if (type != HELLO) return;
            peer = new Peer();
            peer.name = new String(body, StandardCharsets.UTF_8);
            peers.put(from, peer);
            nextHello = 0; // que me conozca ya, sin esperar el próximo saludo
        }
        peer.address = address;
        peer.seen = now;
        if (isNew) announceUsers();
        if (type == AUDIO) receiveAudio(from, peer, body, now);
        if (type == END && speaker != null && speaker == from) endTurn();
    }

    private void receiveAudio(long from, Peer peer, byte[] frame, long now) {
        if (talking) { // dos oprimieron a la vez: sigue el de menor id, y ambos llegan a la misma conclusión
            if (from > id) return;
            send("end");
        }
        if (speaker == null) {
            speaker = from;
            listener.onMessage(this, "{\"t\":\"start\",\"name\":" + JSONObject.quote(peer.name) + "}");
        }
        if (speaker != from) return;
        lastAudio = now;
        listener.onMessage(this, ByteString.of(frame));
    }

    private void endTurn() {
        speaker = null;
        listener.onMessage(this, "{\"t\":\"end\"}");
    }

    private synchronized void expire(long now) {
        if (speaker != null && now - lastAudio > SILENCE_MS) endTurn();
        if (peers.values().removeIf(peer -> now - peer.seen > GONE_MS)) announceUsers();
    }

    private synchronized void announceUsers() {
        List<String> names = new ArrayList<>();
        names.add(name);
        for (Peer peer : peers.values()) names.add(peer.name);
        listener.onMessage(this, "{\"t\":\"users\",\"users\":" + new JSONArray(names) + "}");
    }

    @Override
    public synchronized boolean send(String text) {
        if (closed) return false;
        if (text.equals("talk")) {
            if (speaker != null) return true; // ya se ve en pantalla quién habla
            talking = true;
            listener.onMessage(this, "{\"t\":\"granted\"}");
        } else if (text.equals("end") && talking) {
            talking = false;
            sendToPeers(END, new byte[0]);
            endTurn();
        }
        return true;
    }

    @Override
    public synchronized boolean send(ByteString frame) {
        if (talking) sendToPeers(AUDIO, frame.toByteArray());
        return talking;
    }

    @Override
    public long queueSize() {
        return 0;
    }

    @Override
    public Request request() {
        return null; // RadioService no lo usa
    }

    @Override
    public boolean close(int code, String reason) {
        cancel();
        return true;
    }

    @Override
    public synchronized void cancel() {
        closed = true;
        out.shutdown();
        if (udp != null) udp.close();
    }
}
