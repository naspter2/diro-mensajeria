package co.diro.mensajeria;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

public class DispatchTest {
    private String saved;
    private Dispatch dispatch;

    @Before
    public void equipo() throws Exception {
        dispatch = new Dispatch(Dispatch.newTeam("CODIGO", "Jefe", "k"), text -> saved = text);
        assertNull(jefe("addCourier").apply("name", "Luis", "key", "k1", "password", "luis123"));
        assertNull(jefe("addCourier").apply("name", "Ana", "key", "k2", "password", "ana1234"));
    }

    private interface Act {
        String apply(Object... fields) throws Exception;
    }

    private Act as(String user, String type) {
        return fields -> {
            JSONObject action = new JSONObject().put("t", type);
            for (int i = 0; i < fields.length; i += 2) action.put((String) fields[i], fields[i + 1]);
            return dispatch.apply(user, action);
        };
    }

    private Act jefe(String type) {
        return as("Jefe", type);
    }

    private static JSONObject order(String courier) throws Exception {
        return new JSONObject().put("client", "Marta").put("phone", "300").put("address", "Calle 1").put("content", "Pizza")
                .put("value", 40000).put("fee", 5000).put("payment", "efectivo").put("bill", 50000).put("courier", courier);
    }

    private JSONObject first(String user, String list) throws Exception {
        return dispatch.stateFor(user).getJSONArray(list).getJSONObject(0);
    }

    private int count(String user, String list) throws Exception {
        return dispatch.stateFor(user).getJSONArray(list).length();
    }

    @Test
    public void unDomicilioHastaLaEntrega() throws Exception {
        assertNull(jefe("save").apply("order", order("Luis")));
        assertEquals(1, count("Luis", "orders"));
        assertEquals(0, count("Ana", "orders")); // solo lo ve a quien se le asignó
        assertNotNull(as("Ana", "answer").apply("id", 1, "accept", true));
        assertNotNull(as("Luis", "advance").apply("id", 1, "to", "recogido")); // primero debe aceptar

        assertNull(as("Luis", "answer").apply("id", 1, "accept", true));
        assertEquals("asignado", first("Jefe", "orders").getString("status"));
        assertNotNull(as("Luis", "answer").apply("id", 1, "accept", false));
        assertNull(as("Luis", "advance").apply("id", 1, "to", "recogido"));
        assertNotNull(as("Luis", "advance").apply("id", 1, "to", "recogido")); // doble toque
        assertNull(as("Luis", "advance").apply("id", 1, "to", "en_camino"));
        assertNull(as("Luis", "advance").apply("id", 1, "to", "entregado"));

        assertEquals(0, count("Luis", "orders"));
        assertFalse(first("Ana", "history").has("phone"));
        assertTrue(first("Jefe", "history").has("phone"));
        assertEquals("[1,5000,1,5000]", dispatch.stateFor("Luis").getJSONObject("accounts").getJSONArray("Luis").toString());
        assertFalse(dispatch.stateFor("Ana").getJSONObject("accounts").has("Luis"));
        assertNotNull(jefe("delete").apply("id", 1)); // lo entregado no se borra
        assertEquals(1, new Dispatch(saved, text -> { }).stateFor("Jefe").getJSONArray("history").length());
    }

    @Test
    public void rechazarLoDevuelveAlAdministrador() throws Exception {
        jefe("save").apply("order", order("Luis"));
        assertNull(as("Luis", "answer").apply("id", 1, "accept", false, "reason", "Muy lejos"));
        assertEquals(0, count("Luis", "orders"));
        JSONObject order = first("Jefe", "orders");
        assertEquals("rechazado Luis Muy lejos", order.getString("status") + " " + order.getString("rejectedBy") + " " + order.getString("reason"));
        assertNull(jefe("assign").apply("id", 1, "courier", "Ana"));
        assertEquals("enviado", first("Ana", "orders").getString("status"));
        assertFalse(first("Jefe", "orders").has("reason"));
        assertNull(jefe("removeCourier").apply("name", "Ana"));
        assertEquals("por_asignar", first("Jefe", "orders").getString("status"));
    }

    @Test
    public void cambiarLaContrasenaDelAdministradorNoTocaLoDemas() throws Exception {
        jefe("save").apply("order", order("Luis"));
        assertNotNull(as("Luis", "password").apply("id", 1, "key", "robada"));
        assertNull(jefe("password").apply("key", "nueva"));
        JSONObject team = new JSONObject(saved);
        assertEquals("nueva CODIGO", team.getString("adminKey") + " " + team.getString("code"));
        assertEquals(2, team.getJSONArray("couriers").length());
        assertEquals(1, count("Luis", "orders"));
    }

    @Test
    public void soloElAdministradorVeYCambiaLaClaveDelMensajero() throws Exception {
        jefe("save").apply("order", order("Luis"));
        assertEquals("luis123", dispatch.courier("luis").getString("password"));
        assertFalse(dispatch.stateFor("Luis").toString().contains("luis123"));
        assertFalse(dispatch.stateFor("Ana").toString().contains("luis123"));
        assertNotNull(as("Luis", "courierPassword").apply("id", 1, "name", "Luis", "key", "k9", "password", "otra123"));
        assertNull(jefe("courierPassword").apply("name", "Luis", "key", "k9", "password", "otra123"));
        assertEquals("k9 otra123", dispatch.courier("Luis").getString("key") + " " + dispatch.courier("Luis").getString("password"));
        assertEquals(1, count("Luis", "orders"));
    }

    @Test
    public void elHistorialSeBuscaPorMensajeroYFecha() throws Exception {
        for (String courier : new String[]{"Luis", "Ana", "Luis"}) jefe("save").apply("order", order(courier));
        for (int id = 1; id <= 3; id++) {
            String courier = id == 2 ? "Ana" : "Luis";
            as(courier, "answer").apply("id", id, "accept", true);
            for (String step : new String[]{"recogido", "en_camino", "entregado"}) as(courier, "advance").apply("id", id, "to", step);
        }
        JSONObject team = new JSONObject(saved); // el domicilio 1 se entregó el 5 de marzo de 2026
        long march = java.time.LocalDate.of(2026, 3, 5).atTime(23, 59).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        team.getJSONArray("orders").getJSONObject(0).getJSONObject("times").put("entregado", march);
        Dispatch loaded = new Dispatch(team.toString(), text -> { });
        assertEquals(3, loaded.history(null, null).size());
        assertEquals(1, loaded.history(null, null).get(2).getInt("id")); // el más viejo, de último
        assertEquals(2, loaded.history("Luis", null).size());
        assertEquals(1, loaded.history("Luis", java.time.LocalDate.of(2026, 3, 5)).size());
        assertEquals(0, loaded.history("Ana", java.time.LocalDate.of(2026, 3, 5)).size());
        assertEquals(0, loaded.history(null, java.time.LocalDate.of(2026, 3, 6)).size());
    }

    @Test
    public void validaDatosYPermisos() throws Exception {
        assertNotNull(jefe("save").apply("order", order("Luis").put("client", " ")));
        assertNotNull(jefe("save").apply("order", order("Luis").put("bill", 20000)));
        assertNotNull(jefe("save").apply("order", order("Luis").put("value", -1)));
        assertNotNull(jefe("save").apply("order", order("Nadie")));
        assertNull(jefe("save").apply("order", order("").put("payment", "transferencia").put("bill", 1)));
        assertEquals(0, first("Jefe", "orders").getInt("bill"));
        assertNotNull(jefe("addCourier").apply("name", "luis", "key", "x", "password", "p"));
        assertNotNull(jefe("addCourier").apply("name", "jefe", "key", "x", "password", "p"));
        assertNotNull(as("Luis", "save").apply("id", 1, "order", order("Luis")));
        assertNotNull(as("Luis", "delete").apply("id", 1));
        assertNotNull(as("Luis", "addCourier").apply("name", "Otro", "key", "x", "password", "p"));
        assertEquals(1, count("Jefe", "orders"));

        assertNull(jefe("save").apply("order", order("Luis").put("id", 1).put("client", "Rosa"))); // editar y asignar
        assertEquals("Rosa enviado", first("Luis", "orders").getString("client") + " " + first("Luis", "orders").getString("status"));
        assertEquals(1, count("Jefe", "orders"));
    }
}
