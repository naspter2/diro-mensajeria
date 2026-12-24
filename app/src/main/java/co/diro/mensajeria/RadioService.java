package co.diro.mensajeria;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/** Mantiene la conexión y el audio aunque la pantalla esté apagada. Su estado solo se toca en el hilo principal. */
public class RadioService extends Service {
    static RadioService running;
    static Runnable onChange = () -> {};

    private static final int FRAME_PCM_BYTES = Adpcm.SAMPLES * 2;
    private static final int RETRY_MS = 3000;
    private static final int KEEP_ALIVE_MS = 10 * 60 * 1000; // Render apaga el plan gratis a los 15 min sin mensajes
    private static final long MAX_QUEUED_BYTES = 8 * 1024; // unos 2 s: con mala señal se corta en vez de llegar tarde

    boolean online;
    String status = "Conectando…";
    String speaker;
    List<String> users = new ArrayList<>();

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

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("radio", MODE_PRIVATE);
    }

    static HttpUrl serverUrl(String address) {
        return HttpUrl.parse("https://" + address.trim().replaceFirst("^\\w+://", ""));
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
            startForeground(1, notification());
        } catch (IllegalStateException e) { // Android no deja revivir el servicio en segundo plano
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running == null) {
            running = this;
            wakeLock.acquire();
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
        player.post(track::release);
        playerThread.quitSafely();
        if (wakeLock.isHeld()) wakeLock.release();
        if (broadcastLock.isHeld()) broadcastLock.release();
        onChange.run();
    }

    private Notification notification() {
        return new Notification.Builder(this, "radio")
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(status)
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .build();
    }

    private void setStatus(boolean online, String status) {
        this.online = online;
        this.status = status;
        getSystemService(NotificationManager.class).notify(1, notification());
        onChange.run();
    }

    private void connect() {
        SharedPreferences prefs = prefs(this);
        String server = prefs.getString("server", "");
        String name = prefs.getString("name", "");
        String channel = prefs.getString("channel", "");
        String key = prefs.getString("key", "");
        if (server.isEmpty()) {
            broadcastLock.acquire(); // sin esto Android descarta los saludos de los demás
            socket = new WifiSocket(name, channel.toLowerCase(Locale.ROOT), key, this::openWifi, listener);
            return;
        }
        HttpUrl url = serverUrl(server).newBuilder()
                .addQueryParameter("name", name)
                .addQueryParameter("channel", channel).build();
        socket = http.newWebSocket(new Request.Builder().url(url)
                .header("Authorization", "Bearer " + Uri.encode(key)).build(), listener);
    }

    /** Amarra la conexión al WiFi: si este no tiene internet, Android mandaría todo por los datos móviles. */
    private DatagramSocket openWifi() throws IOException {
        DatagramSocket udp = new DatagramSocket(null);
        udp.setReuseAddress(true);
        udp.setBroadcast(true);
        udp.bind(new InetSocketAddress(WifiSocket.PORT));
        ConnectivityManager networks = getSystemService(ConnectivityManager.class);
        for (Network network : networks.getAllNetworks()) {
            NetworkCapabilities type = networks.getNetworkCapabilities(network);
            if (type != null && type.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !type.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) network.bindSocket(udp);
        }
        return udp;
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
            if (pcm != null) player.post(() -> track.write(pcm, 0, pcm.length));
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
