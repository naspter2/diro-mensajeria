package co.diro.mensajeria;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

public class MainActivity extends Activity {
    private static final int RADIO = 0, ORDERS = 1, HISTORY = 2, MAP = 3, TEAM = 4;
    private static final int MIN_PASSWORD = 6;
    private static final int UNLOCK = 2;

    private EditText name, password, code;
    private boolean asAdmin;
    private Button talk;
    private ViewGroup tabs;
    private WebView map;
    private final CardAdapter cards = new CardAdapter();
    private int tab = ORDERS;
    private boolean wasTalking;
    private boolean mapReady;
    private String shown = "";

    @SuppressLint({"ClickableViewAccessibility", "SetJavaScriptEnabled"}) // hay clic para lectores de pantalla; el mapa es local
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.main);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        name = findViewById(R.id.name);
        password = findViewById(R.id.password);
        code = findViewById(R.id.code);
        talk = findViewById(R.id.talk);
        tabs = findViewById(R.id.tabs);
        map = findViewById(R.id.map);

        try {
            asAdmin = RadioService.readTeam(this) != null; // el celular donde se creó el equipo entra como administrador
        } catch (IOException ignored) { // showLogin() avisa
            asAdmin = true;
        }
        code.setText(niceCode()); // el mensajero solo lo escribe la primera vez
        findViewById(R.id.switchRole).setOnClickListener(v -> {
            asAdmin = !asAdmin;
            showLogin();
        });
        showLogin();
        findViewById(R.id.enter).setOnClickListener(v -> logIn());
        findViewById(R.id.forgot).setOnClickListener(v -> resetPassword());
        findViewById(R.id.logout).setOnClickListener(v -> confirm("¿Cerrar la sesión?", isAdmin()
                ? "Los mensajeros no podrán recibir ni responder domicilios hasta que vuelvas a entrar. No se borra nada."
                : "Dejarás de recibir domicilios y de compartir tu ubicación.", "Salir", this::logOut));

        for (int i = 0; i < tabs.getChildCount(); i++) {
            int index = i;
            tabs.getChildAt(i).setOnClickListener(v -> {
                release();
                tab = index;
                shown = "";
                render();
            });
        }
        ((ListView) findViewById(R.id.list)).setAdapter(cards);

        map.getSettings().setJavaScriptEnabled(true);
        // OpenStreetMap exige que cada app se identifique.
        map.getSettings().setUserAgentString("DIROMensajeria/2.0 (+https://github.com/naspter2/diro-mensajeria)");
        map.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true; // el mapa no abre otras páginas
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                mapReady = true;
                render();
            }
        });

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
        if (RadioService.running == null && loggedIn() && hasMic()) startRadio();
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

    private boolean loggedIn() {
        return !RadioService.prefs(this).getString("role", "").isEmpty();
    }

    private boolean isAdmin() {
        return RadioService.prefs(this).getString("role", "").equals("admin");
    }

    private boolean hasMic() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    // ---------------------------------------------------------------- Entrada

    private void showLogin() {
        boolean newTeam = false;
        if (asAdmin) {
            try {
                newTeam = RadioService.readTeam(this) == null;
            } catch (IOException e) {
                toast("No se pudieron leer los datos del equipo");
            }
        }
        findViewById(R.id.codeRow).setVisibility(asAdmin ? View.GONE : View.VISIBLE);
        findViewById(R.id.forgot).setVisibility(asAdmin && !newTeam ? View.VISIBLE : View.GONE);
        ((TextView) findViewById(R.id.loginHelp)).setText(!asAdmin
                ? "Mientras tengas la sesión abierta, el administrador verá tu ubicación."
                : newTeam ? "Crea tu usuario. Este celular guardará los datos del equipo." : "Administrador");
        ((TextView) findViewById(R.id.enter)).setText(asAdmin && newTeam ? "Crear equipo" : "Ingresar al Sistema");
        ((TextView) findViewById(R.id.switchRole)).setText(asAdmin ? "Soy mensajero" : "Soy el administrador");
    }

    private void logIn() {
        boolean admin = asAdmin;
        String user = text(name);
        String secret = password.getText().toString();
        String typedCode = text(code).toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (user.isEmpty()) toast("Escribe tu usuario");
        else if (secret.length() < MIN_PASSWORD) toast("La contraseña tiene al menos " + MIN_PASSWORD + " caracteres");
        else if (!admin && typedCode.length() != Crypto.CODE_LENGTH) toast("El código del equipo tiene " + Crypto.CODE_LENGTH + " letras y números");
        else if (!admin && !Crypto.isCode(typedCode)) toast("Revisa el código: no lleva las letras O, I, L ni los números 0 y 1");
        else {
            View enter = findViewById(R.id.enter);
            enter.setEnabled(false);
            new Thread(() -> { // calcular las llaves tarda a propósito, para frenar a quien quiera adivinarlas
                String error = saveSession(admin, user, secret, typedCode);
                runOnUiThread(() -> {
                    enter.setEnabled(true);
                    if (error == null) askPermissions();
                    else toast(error);
                });
            }).start();
        }
    }

    private String saveSession(boolean admin, String user, String secret, String typedCode) {
        try {
            String team = admin ? RadioService.readTeam(this) : null;
            JSONObject saved = team == null ? null : new JSONObject(team);
            String teamCode = !admin ? typedCode : saved == null ? Crypto.randomCode() : saved.getString("code");
            String userKey = Crypto.userKey(user, secret, teamCode);
            if (saved != null) {
                if (!saved.getString("admin").equalsIgnoreCase(user) || !saved.getString("adminKey").equals(userKey)) {
                    return "Usuario o contraseña incorrectos";
                }
                user = saved.getString("admin");
            } else if (admin) {
                RadioService.writeTeam(this, Dispatch.newTeam(teamCode, user, userKey));
            }
            RadioService.prefs(this).edit().clear()
                    .putString("role", admin ? "admin" : "courier").putString("name", user).putString("code", teamCode)
                    .putString("userKey", userKey).putString("teamKey", Crypto.teamKey(teamCode)).apply();
            return null;
        } catch (IOException | JSONException e) {
            return "No se pudieron leer o guardar los datos del equipo";
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Quien puede desbloquear este celular ya tiene los datos en la mano: eso basta para poner otra contraseña. */
    private void resetPassword() {
        Intent unlock = getSystemService(KeyguardManager.class).createConfirmDeviceCredentialIntent(
                getString(R.string.app_name), "Confirma que este celular es tuyo para poner otra contraseña.");
        if (unlock == null) toast("Primero ponle PIN, patrón o contraseña a este celular en Ajustes > Seguridad y vuelve a intentarlo.");
        else startActivityForResult(unlock, UNLOCK);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == UNLOCK && result == RESULT_OK) askNewPassword();
    }

    private void askNewPassword() {
        try {
            JSONObject team = new JSONObject(RadioService.readTeam(this));
            String admin = team.getString("admin");
            LinearLayout fields = fields();
            EditText secret = field(fields, "Contraseña nueva, mínimo " + MIN_PASSWORD, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            form("Usuario: " + admin, fields, "Guardar", () -> {
                String typed = secret.getText().toString();
                if (typed.length() < MIN_PASSWORD) return "La contraseña tiene al menos " + MIN_PASSWORD + " caracteres";
                try {
                    String key = Crypto.userKey(admin, typed, team.getString("code"));
                    if (RadioService.running != null) { // con la sesión abierta, los datos vivos los tiene el servicio
                        String error = send(new JSONObject().put("t", "password").put("key", key));
                        if (error != null) return error;
                    } else {
                        RadioService.writeTeam(this, team.put("adminKey", key).toString());
                        name.setText(admin);
                    }
                    toast("Contraseña guardada");
                    return null;
                } catch (IOException e) {
                    return "No se pudo guardar";
                } catch (JSONException | GeneralSecurityException e) {
                    throw new IllegalStateException(e);
                }
            });
        } catch (IOException | JSONException e) {
            toast("No se pudieron leer los datos del equipo");
        }
    }

    private void askPermissions() {
        List<String> wanted = new ArrayList<>();
        Collections.addAll(wanted, Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS);
        if (!isAdmin()) Collections.addAll(wanted, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION);
        // Si ya están concedidos, Android responde de inmediato sin mostrar nada.
        requestPermissions(wanted.toArray(new String[0]), 1);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (!hasMic()) {
            logOut();
            toast("Sin permiso de micrófono no se puede hablar. Actívalo en los ajustes de la app.");
            return;
        }
        password.setText("");
        startRadio();
        if (getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) return;
        try { // sin esta excepción algunos celulares cierran la app con la pantalla apagada
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private void startRadio() {
        startForegroundService(new Intent(this, RadioService.class));
    }

    private void logOut() {
        stopService(new Intent(this, RadioService.class));
        RadioService.prefs(this).edit().remove("role").apply();
        showLogin();
        render();
    }

    // ---------------------------------------------------------------- Pantallas

    private void render() {
        RadioService radio = RadioService.running;
        boolean inside = radio != null && loggedIn();
        findViewById(R.id.login).setVisibility(inside ? View.GONE : View.VISIBLE);
        findViewById(R.id.home).setVisibility(inside ? View.VISIBLE : View.GONE);
        int paper = getColor(inside ? R.color.paper : R.color.login_paper);
        findViewById(R.id.root).setBackgroundColor(paper);
        getWindow().setStatusBarColor(paper); // desde Android 15 no tiene efecto: ahí ya se ve el fondo
        getWindow().setNavigationBarColor(paper);
        if (!inside) return;

        SharedPreferences prefs = RadioService.prefs(this);
        boolean admin = isAdmin();
        ((TextView) findViewById(R.id.who)).setText(prefs.getString("name", "") + (admin ? " · Administrador" : " · Mensajero"));
        TextView banner = findViewById(R.id.banner);
        String problem = radio.online ? radio.linkProblem() : radio.status;
        banner.setText(problem);
        banner.setVisibility(problem.isEmpty() ? View.GONE : View.VISIBLE);

        for (int i = 0; i < tabs.getChildCount(); i++) {
            Button button = (Button) tabs.getChildAt(i);
            button.setVisibility(i >= MAP && !admin ? View.GONE : View.VISIBLE);
            button.setSelected(i == tab);
            button.setTextColor(getColor(i == tab ? R.color.free : R.color.muted));
        }
        if (tab >= MAP && !admin) tab = ORDERS;
        findViewById(R.id.radioPage).setVisibility(tab == RADIO ? View.VISIBLE : View.GONE);
        findViewById(R.id.listPage).setVisibility(tab == ORDERS || tab == HISTORY || tab == TEAM ? View.VISIBLE : View.GONE);
        map.setVisibility(tab == MAP ? View.VISIBLE : View.GONE);

        renderRadio(radio);
        if (tab == MAP) renderMap(radio);
        else if (tab != RADIO) renderList(radio, admin);
    }

    private void renderRadio(RadioService radio) {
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

    private void renderMap(RadioService radio) {
        if (map.getUrl() == null) map.loadUrl("file:///android_asset/map.html");
        if (mapReady && radio.state != null) map.evaluateJavascript("show(" + radio.state.optJSONArray("couriers") + ")", null);
    }

    private void renderList(RadioService radio, boolean admin) {
        Button add = findViewById(R.id.add);
        add.setVisibility(admin && tab != HISTORY ? View.VISIBLE : View.GONE);
        add.setText(tab == TEAM ? "Nuevo mensajero" : "Nuevo domicilio");
        add.setOnClickListener(v -> {
            if (tab == TEAM) newCourier();
            else editOrder(new JSONObject());
        });

        List<Card> items = new ArrayList<>();
        String header = "";
        if (radio.state != null) {
            if (tab == TEAM) {
                header = "Código del equipo: " + niceCode();
                for (JSONObject courier : list(radio.state, "couriers")) items.add(courierCard(radio.state, courier));
                if (items.isEmpty()) header += "\n\nCrea el usuario de cada mensajero para poder asignarle domicilios.";
                items.add(adminCard());
            } else {
                for (JSONObject order : list(radio.state, tab == ORDERS ? "orders" : "history")) items.add(orderCard(order, admin, radio.linked));
                if (!admin) header = account(radio.state, RadioService.prefs(this).getString("name", ""));
                if (items.isEmpty()) header += (header.isEmpty() ? "" : "\n\n") + (tab == HISTORY ? "Aquí quedan los domicilios entregados."
                        : admin ? "No hay domicilios pendientes." : "No tienes domicilios asignados.");
            }
        }
        // Repintar solo si algo cambió: si no, una ubicación nueva cancelaría el toque sobre un botón.
        StringBuilder now = new StringBuilder(tab + header);
        for (Card card : items) now.append(card.label).append(card.title).append(card.body).append(card.buttons).append(card.actions.contains(null));
        if (now.toString().equals(shown)) return;
        shown = now.toString();
        cards.items = items;
        TextView headerView = findViewById(R.id.listHeader);
        headerView.setText(header);
        headerView.setVisibility(header.isEmpty() ? View.GONE : View.VISIBLE);
        cards.notifyDataSetChanged();
    }

    private static List<JSONObject> list(JSONObject state, String field) {
        List<JSONObject> items = new ArrayList<>();
        JSONArray array = state.optJSONArray(field);
        for (int i = 0; array != null && i < array.length(); i++) items.add(array.optJSONObject(i));
        return items;
    }

    // ---------------------------------------------------------------- Tarjetas

    private Card orderCard(JSONObject order, boolean admin, boolean linked) {
        String status = order.optString("status");
        String courier = order.optString("courier");
        int id = order.optInt("id");
        Card card = new Card();
        card.title = order.optString("address");
        card.color = R.color.free;
        String text;
        switch (status) {
            case Dispatch.UNASSIGNED:
                text = "Por asignar";
                card.color = R.color.listening;
                break;
            case Dispatch.REJECTED:
                text = "Rechazado – por asignar";
                card.color = R.color.talking;
                break;
            case Dispatch.OFFERED:
                text = admin ? "Esperando respuesta de " + courier : "Domicilio nuevo";
                card.color = R.color.listening;
                break;
            case Dispatch.ACCEPTED:
                text = admin ? "Asignado a " + courier : "Aceptado";
                break;
            case Dispatch.PICKED_UP:
                text = admin ? "Recogido por " + courier : "Recogido";
                break;
            case Dispatch.ON_THE_WAY:
                text = admin ? "En camino con " + courier : "En camino";
                break;
            default:
                text = "Entregado por " + courier;
        }
        card.label = "#" + id + " · " + text + " · " + when(order.optJSONObject("times").optLong(status));

        String phone = order.optString("phone");
        card.body = order.optString("client") + (phone.isEmpty() ? "" : " · " + phone)
                + "\n" + order.optString("content")
                + "\n" + payment(order.optLong("value"), order.optLong("fee"), order.optString("payment"), order.optLong("bill"))
                + "\nDomicilio: " + money(order.optLong("fee"));
        if (status.equals(Dispatch.REJECTED)) {
            String reason = order.optString("reason");
            card.body += "\n" + order.optString("rejectedBy") + " no aceptó" + (reason.isEmpty() ? "" : ": " + reason);
        }

        if (status.equals(Dispatch.DELIVERED)) return card;
        if (admin) {
            card.add(courier.isEmpty() ? "Asignar" : "Reasignar", true, () -> assign(id));
            card.add("Editar", true, () -> editOrder(order));
            card.add("Eliminar", true, () -> confirm("¿Eliminar este domicilio?", card.title, "Eliminar", () -> act("delete", "id", id)));
        } else if (status.equals(Dispatch.OFFERED)) {
            card.add("Aceptar", linked, () -> act("answer", "id", id, "accept", true));
            card.add("No aceptar", linked, () -> ask("¿Por qué no lo aceptas?", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
                    "No aceptar", reason -> act("answer", "id", id, "accept", false, "reason", reason)));
        } else {
            String next = Dispatch.STATUSES.get(Dispatch.STATUSES.indexOf(status) + 1);
            Runnable advance = () -> act("advance", "id", id, "to", next);
            if (next.equals(Dispatch.PICKED_UP)) card.add("Ya lo recogí", linked, advance);
            else if (next.equals(Dispatch.ON_THE_WAY)) card.add("Voy en camino", linked, advance);
            else card.add("Entregado", linked, () -> confirm("¿Ya lo entregaste?", "Pasa al historial y no se puede deshacer.", "Entregado", advance));
            card.add("Ver ruta", true, () -> open(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(card.title))), "No hay una app de mapas instalada"));
            if (!phone.isEmpty()) card.add("Llamar", true, () -> open(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)), "Este celular no puede llamar"));
        }
        return card;
    }

    private Card adminCard() {
        Card card = new Card();
        card.color = R.color.muted;
        card.label = "Administrador";
        card.title = RadioService.prefs(this).getString("name", "");
        card.body = "Los datos del equipo están en este celular.";
        card.add("Cambiar contraseña", true, this::resetPassword);
        return card;
    }

    private Card courierCard(JSONObject state, JSONObject courier) {
        String who = courier.optString("name");
        boolean online = courier.optBoolean("online");
        JSONObject place = courier.optJSONObject("place");
        Card card = new Card();
        card.color = online ? R.color.free : R.color.offline;
        card.label = (online ? "Conectado" : "Desconectado") + (place == null ? " · sin ubicación" : " · ubicación de " + when(place.optLong("at")));
        card.title = who;
        card.body = account(state, who);
        card.add("Ver clave", true, () -> showAccess(who, courier.optString("password")));
        card.add("Eliminar", true, () -> confirm("¿Eliminar a " + who + "?",
                "No podrá entrar y sus domicilios sin entregar quedan por asignar. Lo que ya entregó sigue en el historial.",
                "Eliminar", () -> act("removeCourier", "name", who)));
        return card;
    }

    private static String payment(long value, long fee, String how, long bill) {
        long total = value + fee;
        if (how.equals(Dispatch.TRANSFER)) return "Transferencia de " + money(total) + ": confirma que llegó";
        if (bill == 0) return "Cobra " + money(total) + " en efectivo, paga exacto";
        return "Cobra " + money(total) + " en efectivo · paga con " + money(bill) + " · lleva " + money(bill - total) + " de cambio";
    }

    private static String account(JSONObject state, String user) {
        JSONArray sums = null;
        JSONObject accounts = state.optJSONObject("accounts");
        JSONArray names = accounts == null ? null : accounts.names();
        for (int i = 0; names != null && i < names.length(); i++) { // el usuario pudo escribir su nombre en minúsculas
            if (names.optString(i).equalsIgnoreCase(user)) sums = accounts.optJSONArray(names.optString(i));
        }
        if (sums == null) return "";
        return "Hoy: " + sums.optLong(0) + " entregas · " + money(sums.optLong(1))
                + "\nTotal: " + sums.optLong(2) + " entregas · " + money(sums.optLong(3));
    }

    private static String money(long pesos) {
        return "$" + NumberFormat.getIntegerInstance(new Locale("es", "CO")).format(pesos);
    }

    private String when(long at) {
        return DateUtils.formatDateTime(this, at, DateUtils.isToday(at) ? DateUtils.FORMAT_SHOW_TIME
                : DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_ALL);
    }

    // ---------------------------------------------------------------- Lo que hace el administrador

    private void editOrder(JSONObject order) {
        View form = getLayoutInflater().inflate(R.layout.order_form, null);
        EditText client = form.findViewById(R.id.client), phone = form.findViewById(R.id.phone), address = form.findViewById(R.id.address);
        EditText content = form.findViewById(R.id.content), value = form.findViewById(R.id.value), fee = form.findViewById(R.id.fee), bill = form.findViewById(R.id.bill);
        RadioGroup payment = form.findViewById(R.id.payment);
        Spinner courier = form.findViewById(R.id.courier);
        TextView total = form.findViewById(R.id.total);
        boolean isNew = !order.has("id");

        List<String> names = courierNames();
        names.add(0, "Sin asignar");
        courier.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        if (!isNew) {
            client.setText(order.optString("client"));
            phone.setText(order.optString("phone"));
            address.setText(order.optString("address"));
            content.setText(order.optString("content"));
            value.setText(order.optString("value"));
            fee.setText(order.optString("fee"));
            if (order.optLong("bill") > 0) bill.setText(order.optString("bill"));
            if (order.optString("payment").equals(Dispatch.TRANSFER)) payment.check(R.id.transfer);
            courier.setSelection(Math.max(0, names.indexOf(order.optString("courier"))));
        }

        Runnable update = () -> {
            boolean cash = payment.getCheckedRadioButtonId() == R.id.cash;
            form.findViewById(R.id.billRow).setVisibility(cash ? View.VISIBLE : View.GONE);
            long sum = Math.max(0, number(value, 0)) + Math.max(0, number(fee, 0));
            long change = number(bill, 0) - sum;
            total.setText("Total a cobrar: " + money(sum) + (!cash || number(bill, 0) == 0 ? ""
                    : change < 0 ? "\nEl billete no alcanza" : "\nCambio que debe llevar: " + money(change)));
        };
        TextWatcher watcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                update.run();
            }
        };
        for (EditText field : new EditText[]{value, fee, bill}) field.addTextChangedListener(watcher);
        payment.setOnCheckedChangeListener((group, checked) -> update.run());
        update.run();

        form(isNew ? "Nuevo domicilio" : "Editar domicilio #" + order.optInt("id"), form, "Guardar", () -> {
            try {
                return send(new JSONObject().put("t", "save").put("order", new JSONObject()
                        .put("id", order.optInt("id")).put("client", text(client)).put("phone", text(phone))
                        .put("address", text(address)).put("content", text(content))
                        .put("value", number(value, -1)).put("fee", number(fee, -1)).put("bill", number(bill, 0))
                        .put("payment", payment.getCheckedRadioButtonId() == R.id.cash ? Dispatch.CASH : Dispatch.TRANSFER)
                        .put("courier", courier.getSelectedItemPosition() == 0 ? "" : (String) courier.getSelectedItem())));
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private void assign(int id) {
        List<String> names = courierNames();
        if (names.isEmpty()) {
            toast("Primero crea un mensajero en Equipo");
            return;
        }
        new AlertDialog.Builder(this).setTitle("¿A quién se lo asignas?")
                .setItems(names.toArray(new String[0]), (dialog, i) -> act("assign", "id", id, "courier", names.get(i)))
                .setNegativeButton("Cancelar", null).show();
    }

    private void newCourier() {
        LinearLayout fields = fields();
        EditText user = field(fields, "Usuario", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        EditText secret = field(fields, "Contraseña, mínimo " + MIN_PASSWORD, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        form("Nuevo mensajero", fields, "Crear", () -> {
            String who = text(user);
            String key = secret.getText().toString();
            if (who.length() > 30) return "El usuario tiene máximo 30 letras";
            if (key.length() < MIN_PASSWORD) return "La contraseña tiene al menos " + MIN_PASSWORD + " caracteres";
            String error;
            try {
                error = send(new JSONObject().put("t", "addCourier").put("name", who).put("password", key)
                        .put("key", Crypto.userKey(who, key, RadioService.prefs(this).getString("code", ""))));
            } catch (JSONException | GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
            if (error == null) showAccess(who, key);
            return error;
        });
    }

    private void showAccess(String who, String secret) {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Datos para entrar")
                .setNeutralButton("Cambiar clave", (d, w) -> changeCourierPassword(who)).setNegativeButton("Cerrar", null);
        if (secret.isEmpty()) { // mensajeros creados antes de la 2.0.2
            dialog.setMessage("La contraseña de " + who + " no quedó guardada en la versión anterior. Ponle una nueva para poder verla.");
        } else {
            String access = "DIRO Mensajeria\nUsuario: " + who + "\nContraseña: " + secret + "\nCódigo del equipo: " + niceCode();
            dialog.setMessage(access).setPositiveButton("Compartir", (d, w) -> startActivity(Intent.createChooser(
                    new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, access), null)));
        }
        dialog.show();
    }

    private void changeCourierPassword(String who) {
        LinearLayout fields = fields();
        EditText secret = field(fields, "Contraseña nueva, mínimo " + MIN_PASSWORD, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        form("Contraseña de " + who, fields, "Guardar", () -> {
            String typed = secret.getText().toString();
            if (typed.length() < MIN_PASSWORD) return "La contraseña tiene al menos " + MIN_PASSWORD + " caracteres";
            String error;
            try {
                error = send(new JSONObject().put("t", "courierPassword").put("name", who).put("password", typed)
                        .put("key", Crypto.userKey(who, typed, RadioService.prefs(this).getString("code", ""))));
            } catch (JSONException | GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
            if (error == null) showAccess(who, typed);
            return error;
        });
    }

    private List<String> courierNames() {
        List<String> names = new ArrayList<>();
        for (JSONObject courier : list(RadioService.running.state, "couriers")) names.add(courier.optString("name"));
        return names;
    }

    private String niceCode() {
        return RadioService.prefs(this).getString("code", "").replaceAll("(.{4})(?=.)", "$1-");
    }

    // ---------------------------------------------------------------- Ayudas

    private void act(Object... fields) {
        try {
            JSONObject action = new JSONObject().put("t", fields[0]);
            for (int i = 1; i < fields.length; i += 2) action.put((String) fields[i], fields[i + 1]);
            String error = send(action);
            if (error != null) toast(error);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String send(JSONObject action) {
        return RadioService.running == null ? "La sesión se cerró" : RadioService.running.act(action);
    }

    private interface Submit {
        /** Devuelve el error a mostrar, o null si ya se puede cerrar. */
        String run();
    }

    private void form(String title, View content, String action, Submit submit) {
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(content).setCancelable(false)
                .setPositiveButton(action, null).setNegativeButton("Cancelar", null).show();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE); // que el teclado no tape campos
        // Con el botón normal el formulario se cerraría aunque haya un error y se perdería lo escrito.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String error = submit.run();
            if (error == null) dialog.dismiss();
            else toast(error);
        });
    }

    private void ask(String title, int type, String action, Consumer<String> then) {
        LinearLayout fields = fields();
        EditText answer = field(fields, "Motivo", type);
        form(title, fields, action, () -> {
            if (text(answer).isEmpty()) return "Escribe el motivo";
            then.accept(text(answer));
            return null;
        });
    }

    private LinearLayout fields() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        int side = Math.round(24 * getResources().getDisplayMetrics().density);
        fields.setPadding(side, side / 2, side, 0);
        return fields;
    }

    private EditText field(LinearLayout parent, String hint, int type) {
        EditText field = new EditText(this);
        field.setHint(hint);
        field.setInputType(type);
        parent.addView(field, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return field;
    }

    private void confirm(String title, String message, String action, Runnable then) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton(action, (dialog, w) -> then.run()).setNegativeButton("Cancelar", null).show();
    }

    private void open(Intent intent, String error) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            toast(error);
        }
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private static String text(EditText field) {
        return field.getText().toString().trim();
    }

    private static long number(EditText field, long empty) {
        String text = text(field);
        return text.isEmpty() ? empty : Long.parseLong(text); // el campo solo admite hasta 9 dígitos
    }

    private static final class Card {
        String label, title, body;
        int color;
        final List<String> buttons = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>(); // null: botón visible pero sin conexión

        void add(String button, boolean enabled, Runnable action) {
            buttons.add(button);
            actions.add(enabled ? action : null);
        }
    }

    private final class CardAdapter extends BaseAdapter {
        List<Card> items = new ArrayList<>();

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int i) {
            return items.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public boolean isEnabled(int i) {
            return false; // se tocan los botones, no la tarjeta
        }

        @Override
        public View getView(int i, View recycled, ViewGroup parent) {
            View view = recycled != null ? recycled : getLayoutInflater().inflate(R.layout.card, parent, false);
            Card card = items.get(i);
            TextView label = view.findViewById(R.id.label);
            label.setText(card.label);
            label.setTextColor(getColor(card.color));
            ((TextView) view.findViewById(R.id.title)).setText(card.title);
            ((TextView) view.findViewById(R.id.body)).setText(card.body);
            ViewGroup buttons = view.findViewById(R.id.buttons);
            buttons.setVisibility(card.buttons.isEmpty() ? View.GONE : View.VISIBLE);
            for (int b = 0; b < buttons.getChildCount(); b++) {
                Button button = (Button) buttons.getChildAt(b);
                boolean used = b < card.buttons.size();
                button.setVisibility(used ? View.VISIBLE : View.GONE);
                if (!used) continue;
                Runnable action = card.actions.get(b);
                button.setText(card.buttons.get(b));
                button.setEnabled(action != null);
                button.setAlpha(action != null ? 1 : 0.4f);
                button.setOnClickListener(v -> action.run());
            }
            return view;
        }
    }
}
