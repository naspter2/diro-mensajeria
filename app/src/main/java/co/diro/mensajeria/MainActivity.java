package co.diro.mensajeria;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final int MIN_KEY_LENGTH = 12; // el mismo mínimo que exige el servidor

    private EditText name, channel, key, server;
    private Button talk;
    private boolean wasTalking;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        name = findViewById(R.id.name);
        channel = findViewById(R.id.channel);
        key = findViewById(R.id.key);
        server = findViewById(R.id.server);
        talk = findViewById(R.id.talk);

        SharedPreferences prefs = RadioService.prefs(this);
        name.setText(prefs.getString("name", ""));
        channel.setText(prefs.getString("channel", "general"));
        key.setText(prefs.getString("key", ""));
        server.setText(prefs.getString("server", getString(R.string.default_server)));

        findViewById(R.id.connect).setOnClickListener(v -> connect());
        findViewById(R.id.disconnect).setOnClickListener(v -> stopService(new Intent(this, RadioService.class)));
        talk.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) press();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) release();
            return true;
        });
        // Solo llega con lectores de pantalla, donde no se puede mantener oprimido: un toque abre y otro cierra.
        talk.setOnClickListener(v -> {
            RadioService radio = RadioService.running;
            if (radio != null && radio.isTalking()) release();
            else press();
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        RadioService.onChange = this::render;
        render();
    }

    @Override
    protected void onStop() {
        super.onStop();
        RadioService.onChange = () -> {};
        release();
    }

    private void press() {
        if (RadioService.running != null) RadioService.running.press();
    }

    private void release() {
        if (RadioService.running != null) RadioService.running.release();
    }

    private void connect() {
        String error = null;
        if (text(name).isEmpty()) error = "Escribe tu nombre";
        else if (text(channel).isEmpty()) error = "Escribe el canal";
        else if (text(key).length() < MIN_KEY_LENGTH) error = "La clave tiene al menos " + MIN_KEY_LENGTH + " caracteres";
        else if (!text(server).isEmpty() && RadioService.serverUrl(text(server)) == null) error = "Revisa la dirección del servidor";
        if (error != null) {
            Toast.makeText(this, error, Toast.LENGTH_LONG).show();
            return;
        }
        RadioService.prefs(this).edit()
                .putString("name", text(name))
                .putString("channel", text(channel))
                .putString("key", text(key))
                .putString("server", text(server)).apply();
        // Si ya están concedidos, Android responde de inmediato sin mostrar nada.
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    private static String text(EditText field) {
        return field.getText().toString().trim();
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Sin permiso de micrófono no se puede hablar. Actívalo en los ajustes de la app.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        startForegroundService(new Intent(this, RadioService.class));
        if (getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) return;
        try { // sin esta excepción algunos celulares cierran la app con la pantalla apagada
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private void render() {
        RadioService radio = RadioService.running;
        findViewById(R.id.setup).setVisibility(radio == null ? View.VISIBLE : View.GONE);
        findViewById(R.id.radio).setVisibility(radio == null ? View.GONE : View.VISIBLE);
        if (radio == null) return;

        String state;
        String action = "Mantén oprimido para hablar";
        int color;
        if (!radio.online) {
            state = radio.status;
            action = "Sin conexión";
            color = R.color.offline;
        } else if (radio.isTalking()) {
            state = "Te están oyendo";
            action = "Suelta para terminar";
            color = R.color.talking;
        } else if (radio.speaker != null) {
            state = "Habla " + radio.speaker;
            action = "Espera tu turno";
            color = R.color.listening;
        } else {
            state = "Canal libre";
            color = R.color.free;
        }

        SharedPreferences prefs = RadioService.prefs(this);
        ((TextView) findViewById(R.id.channelName)).setText("Canal " + prefs.getString("channel", "")
                + (prefs.getString("server", "").isEmpty() ? " · solo WiFi" : ""));
        TextView stateView = findViewById(R.id.state);
        stateView.setText(state);
        stateView.setTextColor(getColor(color));
        ((TextView) findViewById(R.id.users)).setText(
                radio.online ? "En línea (" + radio.users.size() + "): " + String.join(", ", radio.users) : "");
        talk.setText(action);
        talk.setEnabled(radio.online);
        talk.setBackgroundTintList(ColorStateList.valueOf(getColor(color)));
        if (radio.isTalking() && !wasTalking) talk.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        wasTalking = radio.isTalking();
    }
}
