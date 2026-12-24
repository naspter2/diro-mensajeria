package co.diro.mensajeria;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.crypto.spec.SecretKeySpec;

/** Corre en el celular del mensajero: entra con su usuario al celular del administrador y recibe sus domicilios. */
final class DispatchClient implements Closeable {
    interface Listener {
        void onLink(boolean linked, boolean denied);

        void onMessage(JSONObject message);
    }

    private static final int MAX_STATE = 4 * 1024 * 1024;
    private static final int PING_SECONDS = 10;

    private final String user;
    private final SecretKeySpec userKey;
    private final SecretKeySpec teamKey;
    private final Callable<Socket> open;
    private final Listener listener;
    private final ScheduledExecutorService out = Executors.newSingleThreadScheduledExecutor();
    private volatile SealedStream stream;
    private boolean busy;
    private boolean closed;

    DispatchClient(String user, SecretKeySpec userKey, SecretKeySpec teamKey, Callable<Socket> open, Listener listener)
            throws JSONException {
        this.user = user;
        this.userKey = userKey;
        this.teamKey = teamKey;
        this.open = open;
        this.listener = listener;
        String ping = new JSONObject().put("t", "ping").toString();
        out.scheduleWithFixedDelay(() -> write(ping), PING_SECONDS, PING_SECONDS, TimeUnit.SECONDS);
    }

    /** Se llama con cada saludo del administrador, así que también sirve para reconectar. */
    synchronized void adminAt(InetAddress address) {
        if (busy || closed) return;
        busy = true;
        new Thread(() -> run(address), "domicilios").start();
    }

    private void run(InetAddress address) {
        boolean denied = false;
        try (Socket socket = open.call()) {
            socket.connect(new InetSocketAddress(address, DispatchServer.PORT), 5000);
            socket.setSoTimeout(DispatchServer.QUIET_MS);
            SealedStream s = new SealedStream(socket, teamKey);
            byte[] proof = Crypto.encrypt(userKey, s.read(DispatchServer.MAX_ACTION).getBytes(StandardCharsets.UTF_8));
            s.write(new JSONObject().put("user", user).put("proof", Base64.getEncoder().encodeToString(proof)).toString());
            denied = !s.read(DispatchServer.MAX_ACTION).equals("ok");
            if (denied) return;
            s.use(userKey);
            stream = s;
            listener.onLink(true, false);
            while (true) listener.onMessage(new JSONObject(s.read(MAX_STATE)));
        } catch (Exception ignored) { // se perdió la conexión; el próximo saludo del administrador la reabre
        } finally {
            stream = null;
            listener.onLink(false, denied);
            synchronized (this) {
                busy = denied; // con la contraseña mala no tiene sentido insistir
            }
        }
    }

    synchronized void send(JSONObject action) {
        if (closed) return;
        String text = action.toString();
        out.execute(() -> write(text));
    }

    private void write(String text) {
        SealedStream s = stream;
        if (s == null) return;
        try {
            s.write(text);
        } catch (IOException e) {
            disconnect(s);
        }
    }

    private static void disconnect(SealedStream s) {
        try {
            s.close();
        } catch (IOException ignored) { // ya estaba cerrada
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        out.shutdown();
        SealedStream s = stream;
        if (s != null) disconnect(s);
    }
}
