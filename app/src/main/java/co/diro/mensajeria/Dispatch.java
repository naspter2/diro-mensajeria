package co.diro.mensajeria;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Reglas y datos del equipo: usuarios, domicilios y cuentas. Es la única copia y vive en el celular del administrador.
 * shortcut: se reescribe todo el archivo en cada cambio, pasar a la base de datos externa en la versión con servidor.
 */
final class Dispatch {
    static final String REJECTED = "rechazado";
    static final String UNASSIGNED = "por_asignar";
    static final String OFFERED = "enviado";
    static final String ACCEPTED = "asignado";
    static final String PICKED_UP = "recogido";
    static final String ON_THE_WAY = "en_camino";
    static final String DELIVERED = "entregado";
    /** En el orden en que piden atención; de ACCEPTED en adelante son los pasos del mensajero. */
    static final List<String> STATUSES =
            Arrays.asList(REJECTED, UNASSIGNED, OFFERED, ACCEPTED, PICKED_UP, ON_THE_WAY, DELIVERED);
    static final String CASH = "efectivo";
    static final String TRANSFER = "transferencia";

    private static final int HISTORY = 200; // shortcut: el historial muestra los últimos 200, paginar en la versión con servidor
    private static final long MAX_MONEY = 1_000_000_000L;
    private static final int MAX_TEXT = 300;

    private final JSONObject data;
    private final Consumer<String> save;

    Dispatch(String saved, Consumer<String> save) throws JSONException {
        data = new JSONObject(saved);
        this.save = save;
    }

    static String newTeam(String code, String admin, String adminKey) throws JSONException {
        return new JSONObject().put("code", code).put("admin", admin).put("adminKey", adminKey).put("lastId", 0)
                .put("couriers", new JSONArray()).put("orders", new JSONArray()).toString();
    }

    /** Copia de los datos del mensajero (name, key, password), o null si no existe. */
    synchronized JSONObject courier(String name) throws JSONException {
        int i = courierIndex(name);
        if (i < 0) return null;
        return new JSONObject(data.getJSONArray("couriers").getJSONObject(i).toString());
    }

    /** Aplica lo que pide un usuario según su rol. Devuelve el motivo si no se puede, o null si quedó hecho. */
    synchronized String apply(String user, JSONObject action) {
        try {
            String error = user.equals(data.getString("admin")) ? applyAdmin(action) : applyCourier(user, action);
            if (error == null) save.accept(data.toString());
            return error;
        } catch (JSONException e) {
            return "Solicitud inválida";
        }
    }

    private String applyAdmin(JSONObject action) throws JSONException {
        switch (action.getString("t")) {
            case "save":
                return saveOrder(action.getJSONObject("order"));
            case "assign": {
                JSONObject order = openOrder(action.getInt("id"));
                String courier = action.getString("courier");
                if (order == null) return "Ese domicilio ya se entregó o se eliminó";
                if (!courier.isEmpty() && courierIndex(courier) < 0) return "Ese mensajero ya no existe";
                setCourier(order, courier);
                return null;
            }
            case "delete": {
                JSONObject order = openOrder(action.getInt("id"));
                if (order == null) return "Ese domicilio ya se entregó o se eliminó";
                JSONArray orders = data.getJSONArray("orders");
                for (int i = 0; i < orders.length(); i++) if (orders.get(i) == order) orders.remove(i);
                return null;
            }
            case "addCourier": {
                String name = text(action, "name");
                String key = action.getString("key");
                String password = action.getString("password"); // legible a propósito: el administrador debe poder recordársela
                if (name.isEmpty()) return "Escribe el nombre del mensajero";
                if (name.equalsIgnoreCase(data.getString("admin")) || courierIndex(name) >= 0) return "Ya existe un usuario con ese nombre";
                data.getJSONArray("couriers").put(new JSONObject().put("name", name).put("key", key).put("password", password));
                return null;
            }
            case "courierPassword": {
                int i = courierIndex(action.getString("name"));
                if (i < 0) return "Ese mensajero ya no existe";
                String key = action.getString("key");
                String password = action.getString("password");
                data.getJSONArray("couriers").getJSONObject(i).put("key", key).put("password", password);
                return null;
            }
            case "password":
                data.put("adminKey", action.getString("key"));
                return null;
            case "removeCourier": {
                int i = courierIndex(action.getString("name"));
                if (i < 0) return "Ese mensajero ya no existe";
                String name = ((JSONObject) data.getJSONArray("couriers").remove(i)).getString("name");
                for (JSONObject order : orders()) {
                    if (order.getString("courier").equals(name) && !isDelivered(order)) setCourier(order, "");
                }
                return null;
            }
            default:
                return "Acción desconocida";
        }
    }

    private String applyCourier(String user, JSONObject action) throws JSONException {
        String type = action.getString("t");
        JSONObject order = openOrder(action.getInt("id"));
        if (order == null || !order.getString("courier").equals(user)) return "Ese domicilio ya no está a tu nombre";
        String status = order.getString("status");
        if (type.equals("answer")) {
            boolean accept = action.getBoolean("accept");
            String reason = text(action, "reason");
            if (!status.equals(OFFERED)) return "Ya habías respondido ese domicilio";
            if (accept) {
                setStatus(order, ACCEPTED);
            } else {
                order.put("courier", "").put("rejectedBy", user).put("reason", reason);
                setStatus(order, REJECTED);
            }
            return null;
        }
        if (type.equals("advance")) { // trae el paso al que va: un doble toque no se salta ninguno
            int next = STATUSES.indexOf(status) + 1;
            if (next <= STATUSES.indexOf(ACCEPTED) || !STATUSES.get(next).equals(action.getString("to"))) return "Ese paso ya cambió";
            setStatus(order, STATUSES.get(next));
            return null;
        }
        return "Acción desconocida";
    }

    private String saveOrder(JSONObject in) throws JSONException {
        String client = text(in, "client");
        String address = text(in, "address");
        String content = text(in, "content");
        String payment = in.getString("payment");
        String courier = in.getString("courier");
        long value = in.optLong("value", -1);
        long fee = in.optLong("fee", -1);
        long bill = payment.equals(CASH) ? in.optLong("bill") : 0;
        int id = in.optInt("id");
        if (client.isEmpty()) return "Escribe el nombre del cliente";
        if (address.isEmpty()) return "Escribe la dirección";
        if (content.isEmpty()) return "Escribe qué contiene el domicilio";
        if (value < 0 || value > MAX_MONEY) return "Escribe el valor del pedido (0 si ya está pagado)";
        if (fee < 0 || fee > MAX_MONEY) return "Escribe el precio del domicilio";
        if (!payment.equals(CASH) && !payment.equals(TRANSFER)) return "Elige cómo paga";
        if (bill != 0 && (bill < value + fee || bill > MAX_MONEY)) return "El billete no alcanza para el total";
        if (!courier.isEmpty() && courierIndex(courier) < 0) return "Ese mensajero ya no existe";
        JSONObject order = openOrder(id);
        if (order == null) {
            if (id != 0) return "Ese domicilio ya se entregó o se eliminó";
            order = new JSONObject().put("id", data.getInt("lastId") + 1);
            data.put("lastId", order.getInt("id"));
            data.getJSONArray("orders").put(order);
            setCourier(order, "");
        }
        order.put("client", client).put("phone", text(in, "phone")).put("address", address).put("content", content)
                .put("value", value).put("fee", fee).put("payment", payment).put("bill", bill);
        if (!courier.equals(order.getString("courier"))) setCourier(order, courier);
        return null;
    }

    private void setCourier(JSONObject order, String courier) throws JSONException {
        order.put("courier", courier).put("times", new JSONObject());
        order.remove("rejectedBy");
        order.remove("reason");
        setStatus(order, courier.isEmpty() ? UNASSIGNED : OFFERED);
    }

    private static void setStatus(JSONObject order, String status) throws JSONException {
        order.put("status", status).getJSONObject("times").put(status, System.currentTimeMillis());
    }

    /** Lo que ese usuario puede ver: el administrador todo; el mensajero sus domicilios, su cuenta y el historial. */
    synchronized JSONObject stateFor(String user) throws JSONException {
        boolean admin = user.equals(data.getString("admin"));
        long today = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        List<JSONObject> open = new ArrayList<>();
        List<JSONObject> delivered = new ArrayList<>();
        Map<String, long[]> accounts = new TreeMap<>(); // entregas de hoy, ganado hoy, entregas y ganado en total
        JSONArray couriers = data.getJSONArray("couriers");
        for (int i = 0; admin && i < couriers.length(); i++) accounts.put(couriers.getJSONObject(i).getString("name"), new long[4]);
        if (!admin) accounts.put(user, new long[4]);

        for (JSONObject order : orders()) {
            String courier = order.getString("courier");
            if (!isDelivered(order)) {
                if (admin || courier.equals(user)) open.add(order);
                continue;
            }
            delivered.add(order);
            long[] account = accounts.get(courier);
            if (account == null) continue;
            if (deliveredAt(order) >= today) {
                account[0]++;
                account[1] += order.getLong("fee");
            }
            account[2]++;
            account[3] += order.getLong("fee");
        }
        open.sort((a, b) -> {
            int byStatus = STATUSES.indexOf(a.optString("status")) - STATUSES.indexOf(b.optString("status"));
            return byStatus != 0 ? byStatus : b.optInt("id") - a.optInt("id");
        });
        delivered.sort((a, b) -> Long.compare(deliveredAt(b), deliveredAt(a)));

        JSONObject accountsJson = new JSONObject();
        for (Map.Entry<String, long[]> account : accounts.entrySet()) {
            JSONArray sums = new JSONArray();
            for (long sum : account.getValue()) sums.put(sum);
            accountsJson.put(account.getKey(), sums);
        }
        JSONArray history = new JSONArray();
        for (JSONObject order : delivered.subList(0, Math.min(HISTORY, delivered.size()))) {
            JSONObject copy = new JSONObject(order.toString());
            if (!admin) copy.remove("phone"); // el historial lo ven todos; el teléfono del cliente ya no hace falta
            history.put(copy);
        }
        // Se devuelve una copia: quien la pinta no debe poder cambiar los datos.
        return new JSONObject(new JSONObject().put("t", "state").put("orders", new JSONArray(open))
                .put("history", history).put("accounts", accountsJson).toString());
    }

    /** Buscador del historial, de lo más nuevo a lo más viejo. Con courier o day en null no filtra por eso. */
    synchronized List<JSONObject> history(String courier, LocalDate day) throws JSONException {
        List<JSONObject> found = new ArrayList<>();
        for (JSONObject order : orders()) {
            if (!isDelivered(order) || courier != null && !courier.equals(order.getString("courier"))) continue;
            if (day == null || day.equals(day(deliveredAt(order)))) found.add(new JSONObject(order.toString()));
        }
        found.sort((a, b) -> Long.compare(deliveredAt(b), deliveredAt(a)));
        return day != null || found.size() <= HISTORY ? found : found.subList(0, HISTORY); // un día se muestra completo
    }

    static LocalDate day(long at) {
        return Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate();
    }

    static long deliveredAt(JSONObject order) {
        return order.optJSONObject("times").optLong(DELIVERED);
    }

    private static boolean isDelivered(JSONObject order) throws JSONException {
        return order.getString("status").equals(DELIVERED);
    }

    private static String text(JSONObject in, String field) {
        String text = in.optString(field).trim();
        return text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text;
    }

    private List<JSONObject> orders() throws JSONException {
        JSONArray array = data.getJSONArray("orders");
        List<JSONObject> orders = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) orders.add(array.getJSONObject(i));
        return orders;
    }

    private JSONObject openOrder(int id) throws JSONException {
        for (JSONObject order : orders()) if (order.getInt("id") == id && !isDelivered(order)) return order;
        return null;
    }

    private int courierIndex(String name) throws JSONException {
        JSONArray couriers = data.getJSONArray("couriers");
        for (int i = 0; i < couriers.length(); i++) {
            if (couriers.getJSONObject(i).getString("name").equalsIgnoreCase(name.trim())) return i;
        }
        return -1;
    }
}
