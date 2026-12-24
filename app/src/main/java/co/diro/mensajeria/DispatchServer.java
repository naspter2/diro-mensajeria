package co.diro.mensajeria;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.crypto.spec.SecretKeySpec;

/** Corre en el celular del administrador: atiende a los mensajeros y le manda a cada uno solo lo que puede ver. */
final class DispatchServer implements Closeable {
    static final int PORT = 47475;
    static final int QUIET_MS = 30000; // sin noticias en este tiempo, el otro se fue
    static final int MAX_ACTION = 16 * 1024;

    private static final class Client {
        final SealedStream stream;
        final String key;
        final ThreadPoolExecutor out = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), new ThreadPoolExecutor.DiscardPolicy());

        Client(SealedStream stream, String key) {
            this.stream = stream;
            this.key = key;
        }

        void send(JSONObject message) {
            String text = message.toString();
            out.execute(() -> {
                try {
                    stream.write(text);
                } catch (IOException e) {
                    close();
                }
            });
        }

        /** Se despide y cierra, sin que el mensaje se pierda. */
        void dismiss(JSONObject last) {
            send(last);
            out.execute(this::close);
        }

        void close() {
            out.shutdown();
            try {
                stream.close();
            } catch (IOException ignored) { // ya estaba cerrada
            }
        }
    }

    private final Dispatch dispatch;
    private final String admin;
    private final SecretKeySpec teamKey;
    private final Runnable onChange;
    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final Map<String, JSONObject> places = new ConcurrentHashMap<>();
    private volatile ServerSocket listener;
    private volatile boolean closed;

    DispatchServer(Dispatch dispatch, String admin, SecretKeySpec teamKey, Runnable onChange) {
        this.dispatch = dispatch;
        this.admin = admin;
        this.teamKey = teamKey;
        this.onChange = onChange;
        new Thread(this::listen, "domicilios").start();
    }

    private void listen() {
        while (!closed) {
            try (ServerSocket server = new ServerSocket()) {
                listener = server;
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(PORT));
                while (!closed) {
                    Socket socket = server.accept();
                    new Thread(() -> serve(socket), "mensajero").start();
                }
            } catch (IOException e) { // puerto ocupado o red caída: se intenta otra vez
                if (!closed) pause();
            }
        }
    }

    private static void pause() {
        try {
            Thread.sleep(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void serve(Socket socket) {
        String name = null;
        Client client = null;
        try (SealedStream stream = new SealedStream(socket, teamKey)) {
            socket.setSoTimeout(QUIET_MS);
            // El mensajero demuestra que sabe su contraseña cifrando un texto nuevo; la contraseña nunca viaja.
            String challenge = UUID.randomUUID().toString();
            stream.write(challenge);
            JSONObject hello = new JSONObject(stream.read(MAX_ACTION));
            JSONObject courier = dispatch.courier(hello.getString("user"));
            byte[] proof = Base64.getDecoder().decode(hello.getString("proof"));
            byte[] answer = courier == null ? null : Crypto.decrypt(Crypto.key(courier.getString("key")), proof, proof.length);
            if (answer == null || !challenge.equals(new String(answer, StandardCharsets.UTF_8))) {
                stream.write("no");
                return;
            }
            stream.write("ok");
            stream.use(Crypto.key(courier.getString("key")));
            name = courier.getString("name");
            client = new Client(stream, courier.getString("key"));
            Client previous = clients.put(name, client);
            if (previous != null) previous.dismiss(new JSONObject().put("t", "replaced"));
            client.send(dispatch.stateFor(name));
            onChange.run();
            while (true) handle(name, client, new JSONObject(stream.read(MAX_ACTION)));
        } catch (IOException | JSONException | IllegalArgumentException ignored) { // se fue, o mandó algo que no se entiende
        } finally {
            if (client != null) {
                clients.remove(name, client);
                client.close();
                if (!closed) onChange.run();
            }
        }
    }

    private void handle(String name, Client client, JSONObject action) throws JSONException {
        String type = action.getString("t");
        if (type.equals("ping")) {
            client.send(action);
        } else if (type.equals("place")) {
            double lat = action.getDouble("lat");
            double lon = action.getDouble("lon");
            if (!(Math.abs(lat) <= 90 && Math.abs(lon) <= 180)) return;
            places.put(name, new JSONObject().put("lat", lat).put("lon", lon).put("at", System.currentTimeMillis()));
            onChange.run();
        } else {
            String error = dispatch.apply(name, action);
            if (error != null) client.send(new JSONObject().put("t", "error").put("text", error));
            sendStates();
        }
    }

    /** Lo que hace el propio administrador. Devuelve el motivo si no se puede. */
    String act(JSONObject action) {
        String error = dispatch.apply(admin, action);
        if (error == null) sendStates();
        return error;
    }

    private void sendStates() {
        for (Map.Entry<String, Client> entry : clients.entrySet()) {
            try {
                JSONObject courier = dispatch.courier(entry.getKey());
                // Eliminado o con otra contraseña: debe volver a entrar.
                if (courier == null || !courier.getString("key").equals(entry.getValue().key)) entry.getValue().close();
                else entry.getValue().send(dispatch.stateFor(entry.getKey()));
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        }
        onChange.run();
    }

    List<JSONObject> history(String courier, LocalDate day) throws JSONException {
        return dispatch.history(courier, day);
    }

    JSONObject state() throws JSONException {
        JSONObject state = dispatch.stateFor(admin);
        JSONArray couriers = new JSONArray();
        JSONArray names = state.getJSONObject("accounts").names();
        for (int i = 0; names != null && i < names.length(); i++) {
            String name = names.getString(i);
            JSONObject courier = new JSONObject().put("name", name).put("online", clients.containsKey(name));
            JSONObject saved = dispatch.courier(name);
            if (saved != null) courier.put("password", saved.optString("password"));
            if (places.containsKey(name)) courier.put("place", places.get(name));
            couriers.put(courier);
        }
        return state.put("couriers", couriers);
    }

    @Override
    public void close() {
        closed = true;
        try {
            if (listener != null) listener.close();
        } catch (IOException ignored) { // ya estaba cerrado
        }
        for (Client client : clients.values()) client.close();
    }
}
