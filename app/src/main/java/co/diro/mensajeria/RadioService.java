package co.diro.mensajeria;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/** Mantiene la radio, los domicilios y la ubicación aunque la pantalla esté apagada. Su estado solo se toca en el hilo principal. */
public class RadioService extends Service {
    static RadioService running;
    static Runnable onChange = () -> {};
    /** Por qué se cerró la sesión sola; se muestra en la entrada. */
    static String loginError = "";

    private static final int FRAME_PCM_BYTES = Adpcm.SAMPLES * 2;
    private static final int RETRY_MS = 3000;
    private static final int KEEP_ALIVE_MS = 10 * 60 * 1000; // Render apaga el plan gratis a los 15 min sin mensajes
    private static final int PLACE_MS = 15000;
    private static final int SEARCH_MS = 5000;
    private static final int ADMIN_GONE_MS = 10000;
    private static final long MAX_QUEUED_BYTES = 8 * 1024; // unos 2 s: con mala señal se corta en vez de llegar tarde

    boolean online;
    String status = "Conectando…";
    String speaker;
    List<String> users = new ArrayList<>();
    /** Domicilios, historial y cuentas que puede ver este usuario; null hasta que lleguen. */
    JSONObject state;
    boolean linked;
    private boolean refused;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread playerThread = new HandlerThread("reproductor");
    private final OkHttpClient http = new OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build();
    private Handler player;
    private AudioTrack track;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.MulticastLock broadcastLock;
    private WebSocket socket;
    private boolean pressed;
    private volatile AudioRecord recorder;
    private DispatchServer server;
    private DispatchClient client;
    private Location lastPlace;
    private volatile long adminAt = -ADMIN_GONE_MS;
    private Set<String> alerted;

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("radio", MODE_PRIVATE);
    }

    static HttpUrl serverUrl(String address) {
        return HttpUrl.parse("https://" + address.trim().replaceFirst("^\\w+://", ""));
    }

    boolean isAdmin() {
        return isAdmin(this);
    }

    static boolean isAdmin(Context context) {
        return prefs(context).getString("role", "").equals("admin");
    }

    /** El mensajero solo está adentro cuando el celular del administrador ya reconoció su usuario y contraseña. */
    static boolean loggedIn(Context context) {
        return isAdmin(context) || !prefs(context).getString("verified", "").isEmpty();
    }

    static void endSession(Context context) {
        prefs(context).edit().remove("role").remove("verified").apply();
    }

    /** Datos del equipo en el celular del administrador, o null si todavía no ha creado uno. */
    static String readTeam(Context context) throws IOException {
        try {
            return new String(teamFile(context).readFully(), StandardCharsets.UTF_8);
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    static void writeTeam(Context context, String team) throws IOException {
        AtomicFile file = teamFile(context);
        FileOutputStream out = file.startWrite();
        try {
            out.write(team.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException e) {
            file.failWrite(out);
            throw e;
        }
    }

    private static AtomicFile teamFile(Context context) {
        return new AtomicFile(new File(context.getFilesDir(), "equipo.json"));
    }

    boolean isTalking() {
        return recorder != null;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("radio", "Radio activo", NotificationManager.IMPORTANCE_LOW));
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("domicilios", "Domicilios", NotificationManager.IMPORTANCE_HIGH));
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "diro:radio");
        broadcastLock = getApplicationContext().getSystemService(WifiManager.class).createMulticastLock("diro:wifi");
        broadcastLock.setReferenceCounted(false);
        playerThread.start();
        player = new Handler(playerThread.getLooper());
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(Adpcm.SAMPLE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(5 * FRAME_PCM_BYTES, AudioTrack.getMinBufferSize(
                        Adpcm.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) startForeground(1, notification());
            else startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    | (sharesPlace() ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0));
        } catch (IllegalStateException | SecurityException e) { // Android no deja revivir el servicio en segundo plano
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running == null) {
            running = this;
            wakeLock.acquire();
            startDispatch();
            connect();
            main.postDelayed(this::keepAlive, KEEP_ALIVE_MS);
            onChange.run();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = null;
        main.removeCallbacksAndMessages(null);
        recorder = null;
        if (socket != null) socket.cancel();
        socket = null;
        if (server != null) server.close();
        if (client != null) client.close();
        getSystemService(LocationManager.class).removeUpdates(placeListener);
        player.post(track::release);
        playerThread.quitSafely();
        if (wakeLock.isHeld()) wakeLock.release();
        if (broadcastLock.isHeld()) broadcastLock.release();
        onChange.run();
    }

    private Notification notification() {
        return new Notification.Builder(this, "radio")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(online && linked ? "Conectado" : "Desconectado")
                .setOngoing(true)
                .setContentIntent(openApp())
                .build();
    }

    private PendingIntent openApp() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    }

    private void setStatus(boolean online, String status) {
        this.online = online;
        this.status = status;
        refreshNotification();
        onChange.run();
    }

    private void refreshNotification() {
        getSystemService(NotificationManager.class).notify(1, notification());
    }

    private void closeSession(String reason) {
        loginError = reason;
        endSession(this);
        stopSelf();
    }

    private void connect() {
        SharedPreferences prefs = prefs(this);
        // shortcut: con servidor solo funciona la radio, falta llevar Dispatch a server.js para la versión final
        String address = getString(R.string.default_server);
        String name = prefs.getString("name", "");
        if (address.isEmpty()) {
            broadcastLock.acquire(); // sin esto Android descarta los saludos de los demás
            socket = new WifiSocket(name, server != null, Crypto.key(prefs.getString("teamKey", "")), this::openWifi, listener,
                    admin -> {
                        adminAt = SystemClock.elapsedRealtime();
                        if (client != null) client.adminAt(admin);
                    });
            return;
        }
        HttpUrl url = serverUrl(address).newBuilder()
                .addQueryParameter("name", name)
                .addQueryParameter("channel", "general").build();
        socket = http.newWebSocket(new Request.Builder().url(url)
                .header("Authorization", "Bearer " + Uri.encode(prefs.getString("code", ""))).build(), listener);
    }

    private void startDispatch() {
        SharedPreferences prefs = prefs(this);
        String name = prefs.getString("name", "");
        try {
            // El celular donde se creó el equipo atiende a todos, aunque aquí se haya entrado como mensajero.
            String team = readTeam(this);
            JSONObject saved = team == null ? null : new JSONObject(team);
            if (saved != null && saved.getString("code").equals(prefs.getString("code", ""))) {
                server = new DispatchServer(new Dispatch(team, this::saveTeam), saved.getString("admin"),
                        Crypto.key(prefs.getString("teamKey", "")), () -> main.post(this::refreshAdmin));
            }
            if (isAdmin()) {
                linked = true;
                refreshAdmin();
            } else {
                client = new DispatchClient(name, Crypto.key(prefs.getString("userKey", "")),
                        Crypto.key(prefs.getString("teamKey", "")), this::openTcp, dispatchListener);
                watchPlace();
                main.postDelayed(this::refreshSearch, 300); // da tiempo a que abra el servidor de este mismo celular
            }
        } catch (IOException | JSONException e) {
            Toast.makeText(this, "No se pudieron leer los datos del equipo", Toast.LENGTH_LONG).show();
        }
    }

    /** Mientras no aparece el administrador, el motivo puede cambiar sin que llegue ningún mensaje. */
    private void refreshSearch() {
        if (!linked && server != null) client.adminAt(InetAddress.getLoopbackAddress());
        if (!linked) onChange.run();
        main.postDelayed(this::refreshSearch, SEARCH_MS);
    }

    /** Por qué este mensajero no está conectado con el administrador, o vacío si ya lo está. */
    String linkProblem() {
        if (linked) return "";
        if (SystemClock.elapsedRealtime() - adminAt < ADMIN_GONE_MS) {
            return !refused ? "Conectando con el administrador…" : "Se ve al administrador, pero este WiFi no deja conectar con él. Prueben con otro WiFi o con el que comparte un celular.";
        }
        if (socket instanceof WifiSocket && ((WifiSocket) socket).hearsStranger()) {
            return "Hay otro celular con DIRO en este WiFi, pero con otro código de equipo o una versión vieja. Sal y revisa el código.";
        }
        return "No se ve al administrador. Revisa que tenga la app abierta y que los dos estén en este mismo WiFi.";
    }

    private void saveTeam(String team) {
        try {
            writeTeam(this, team);
        } catch (IOException e) {
            main.post(() -> Toast.makeText(this, "No se pudo guardar. Revisa si el celular tiene espacio.", Toast.LENGTH_LONG).show());
        }
    }

    private void refreshAdmin() {
        if (server == null || !isAdmin()) return;
        try {
            show(server.state());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private final DispatchClient.Listener dispatchListener = new DispatchClient.Listener() {
        @Override
        public void onLink(boolean nowLinked, boolean nowDenied) {
            main.post(() -> {
                refused = !linked && !nowLinked; // un intento que no llegó a entrar, no una conexión que se cayó
                linked = nowLinked;
                if (nowDenied) {
                    closeSession("Usuario o contraseña incorrectos");
                    return;
                }
                if (linked) {
                    prefs(RadioService.this).edit().putString("verified", "1").apply();
                    sendPlace();
                }
                refreshNotification();
                onChange.run();
            });
        }

        @Override
        public void onMessage(JSONObject message) {
            main.post(() -> {
                String type = message.optString("t");
                if (type.equals("state")) show(message);
                if (type.equals("error")) Toast.makeText(RadioService.this, message.optString("text"), Toast.LENGTH_LONG).show();
            });
        }
    };

    private void show(JSONObject newState) {
        state = newState;
        alertChanges();
        onChange.run();
    }

    /** Avisa con sonido lo que espera una respuesta: al mensajero lo asignado y al administrador lo rechazado. */
    private void alertChanges() {
        String waiting = isAdmin() ? Dispatch.REJECTED : Dispatch.OFFERED;
        Set<String> current = new HashSet<>();
        JSONArray orders = state.optJSONArray("orders");
        for (int i = 0; orders != null && i < orders.length(); i++) {
            JSONObject order = orders.optJSONObject(i);
            if (!order.optString("status").equals(waiting)) continue;
            String mark = order.optInt("id") + " " + order.optJSONObject("times").optLong(waiting);
            current.add(mark);
            if (alerted == null ? isAdmin() : alerted.contains(mark)) continue;
            String title = isAdmin() ? order.optString("rejectedBy") + " no aceptó un domicilio" : "Domicilio nuevo";
            getSystemService(NotificationManager.class).notify(100 + order.optInt("id"),
                    new Notification.Builder(this, "domicilios")
                            .setSmallIcon(R.drawable.ic_notification)
                            .setContentTitle(title)
                            .setContentText(order.optString("address"))
                            .setAutoCancel(true)
                            .setContentIntent(openApp())
                            .build());
        }
        alerted = current;
    }

    /** Pide un cambio sobre usuarios o domicilios. Devuelve el motivo si no se puede. */
    String act(JSONObject action) {
        if (isAdmin()) return server == null ? "No se pudieron leer los datos del equipo" : server.act(action);
        if (client == null || !linked) return "Sin conexión con el administrador";
        client.send(action);
        return null; // si el administrador no lo admite, llega como mensaje "error"
    }

    /** Buscador del historial del administrador. */
    List<JSONObject> history(String courier, LocalDate day) {
        try {
            return server == null ? new ArrayList<>() : server.history(courier, day);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean sharesPlace() {
        return !isAdmin() && (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED);
    }

    @SuppressWarnings("MissingPermission") // sharesPlace() lo comprueba
    private void watchPlace() {
        if (!sharesPlace()) return;
        LocationManager places = getSystemService(LocationManager.class);
        // El proveedor "fused" ahorra batería sin encender el GPS, y en la calle el punto quedaría lejos.
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            if (places.getAllProviders().contains(provider)) places.requestLocationUpdates(provider, PLACE_MS, 0, placeListener, Looper.getMainLooper());
        }
    }

    private final LocationListener placeListener = new LocationListener() {
        @Override
        public void onLocationChanged(Location place) {
            boolean worse = lastPlace != null && place.getTime() - lastPlace.getTime() < 4 * PLACE_MS
                    && place.getAccuracy() > 2 * lastPlace.getAccuracy() + 50;
            if (worse) return; // la ubicación por antenas llega entre las del GPS y haría saltar el punto
            lastPlace = place;
            sendPlace();
        }

        // Antes de Android 11 estos métodos no tienen cuerpo propio y la app se cerraría al llamarlos.
        @Override
        public void onProviderEnabled(String provider) {
        }

        @Override
        public void onProviderDisabled(String provider) {
        }

        @Override
        public void onStatusChanged(String provider, int status, Bundle extras) {
        }
    };

    private void sendPlace() {
        if (lastPlace == null) return;
        try {
            client.send(new JSONObject().put("t", "place").put("lat", lastPlace.getLatitude()).put("lon", lastPlace.getLongitude()));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private DatagramSocket openWifi() throws IOException {
        DatagramSocket udp = new DatagramSocket(null);
        udp.setReuseAddress(true);
        udp.setBroadcast(true);
        udp.bind(new InetSocketAddress(WifiSocket.PORT));
        Network wifi = wifi();
        if (wifi != null) wifi.bindSocket(udp);
        return udp;
    }

    private Socket openTcp() throws IOException {
        Socket tcp = new Socket();
        Network wifi = server != null ? null : wifi(); // hacia este mismo celular no se pasa por el WiFi
        if (wifi != null) wifi.bindSocket(tcp);
        return tcp;
    }

    /** Hay que amarrar las conexiones al WiFi: si este no tiene internet, Android las mandaría por los datos móviles. */
    private Network wifi() {
        ConnectivityManager networks = getSystemService(ConnectivityManager.class);
        for (Network network : networks.getAllNetworks()) {
            NetworkCapabilities type = networks.getNetworkCapabilities(network);
            if (type != null && type.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !type.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return network;
        }
        return null; // por ejemplo, cuando este celular es el que comparte el WiFi
    }

    private void keepAlive() {
        if (online) socket.send("k");
        main.postDelayed(this::keepAlive, KEEP_ALIVE_MS);
    }

    private final WebSocketListener listener = new WebSocketListener() {
        @Override
        public void onOpen(WebSocket s, Response response) {
            main.post(() -> {
                if (s == socket) setStatus(true, "Conectado");
            });
        }

        @Override
        public void onMessage(WebSocket s, String text) {
            try {
                JSONObject message = new JSONObject(text);
                String type = message.getString("t");
                if (!loggedIn(RadioService.this) && !type.equals("users")) return; // sin usuario válido no se oye el canal
                if (type.equals("start")) player.post(RadioService.this::startPlayback);
                if (type.equals("end")) player.post(track::stop);
                main.post(() -> {
                    if (s == socket) handle(type, message);
                });
            } catch (JSONException ignored) { // mensaje de una versión más nueva del servidor
            }
        }

        @Override
        public void onMessage(WebSocket s, ByteString frame) {
            short[] pcm = Adpcm.decode(frame.toByteArray());
            if (pcm != null && loggedIn(RadioService.this)) player.post(() -> track.write(pcm, 0, pcm.length));
        }

        @Override
        public void onClosing(WebSocket s, int code, String reason) {
            s.close(1000, null);
            main.post(() -> lost(s, 0));
        }

        @Override
        public void onFailure(WebSocket s, Throwable error, Response response) {
            int code = response == null ? 0 : response.code();
            main.post(() -> lost(s, code));
        }
    };

    private void handle(String type, JSONObject message) {
        switch (type) {
            case "users":
                users = new ArrayList<>();
                JSONArray names = message.optJSONArray("users");
                for (int i = 0; names != null && i < names.length(); i++) users.add(names.optString(i));
                break;
            case "start":
            case "busy":
                speaker = message.optString("name");
                break;
            case "granted":
                if (pressed) startRecording();
                else socket.send("end");
                break;
            case "end":
                speaker = null;
                recorder = null;
                break;
        }
        onChange.run();
    }

    private void lost(WebSocket s, int httpCode) {
        if (s != socket) return;
        socket = null;
        pressed = false;
        recorder = null;
        speaker = null;
        users = new ArrayList<>();
        player.post(track::stop);
        if (httpCode == 401) {
            setStatus(false, "Clave del equipo incorrecta");
        } else {
            setStatus(false, "Sin conexión, reintentando…");
            main.postDelayed(this::connect, RETRY_MS);
        }
    }

    void press() {
        pressed = true;
        if (online) socket.send("talk");
    }

    void release() {
        pressed = false;
        if (recorder == null) return;
        recorder = null;
        socket.send("end");
        onChange.run();
    }

    /** Llena el búfer con silencio: es el colchón que absorbe los retrasos de la red. */
    private void startPlayback() {
        track.play();
        short[] silence = new short[track.getBufferSizeInFrames() - Adpcm.SAMPLES];
        track.write(silence, 0, silence.length);
    }

    @SuppressWarnings("MissingPermission") // MainActivity no inicia el servicio sin el permiso
    private void startRecording() {
        if (recorder != null) return;
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, Adpcm.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(4 * FRAME_PCM_BYTES, AudioRecord.getMinBufferSize(
                        Adpcm.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)));
        if (mic.getState() != AudioRecord.STATE_INITIALIZED) {
            mic.release();
            socket.send("end");
            Toast.makeText(this, "No se pudo abrir el micrófono", Toast.LENGTH_LONG).show();
            return;
        }
        recorder = mic;
        WebSocket s = socket;
        new Thread(() -> {
            Adpcm encoder = new Adpcm();
            short[] pcm = new short[Adpcm.SAMPLES];
            mic.startRecording();
            while (recorder == mic && mic.read(pcm, 0, pcm.length) == pcm.length) {
                if (s.queueSize() < MAX_QUEUED_BYTES) s.send(ByteString.of(encoder.encode(pcm)));
            }
            mic.release();
        }, "microfono").start();
    }
}
