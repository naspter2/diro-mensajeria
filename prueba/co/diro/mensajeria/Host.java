package co.diro.mensajeria;

import java.net.*;
import java.nio.ByteBuffer;
import java.util.Scanner;
import org.json.JSONObject;

/** El otro celular de la prueba, corriendo en el computador. */
public class Host {
    public static void main(String[] a) throws Exception {
        String code = a[1];
        var team = Crypto.key(Crypto.teamKey(code));
        InetAddress local = InetAddress.getByName("127.0.0.1");
        if (a[0].equals("courier")) { // mensajero contra el administrador del emulador
            DispatchClient client = new DispatchClient(a[2], Crypto.key(Crypto.userKey(a[2], a[3], code)), team, Socket::new, new DispatchClient.Listener() {
                public void onLink(boolean linked, boolean denied) { System.out.println("LINK " + linked + " " + denied); }
                public void onMessage(JSONObject m) { System.out.println("MSG " + m); }
            });
            new Thread(() -> { while (true) { client.adminAt(local); try { Thread.sleep(1000); } catch (InterruptedException e) { return; } } }).start();
            Scanner in = new Scanner(System.in);
            while (in.hasNextLine()) client.send(new JSONObject(in.nextLine()));
        } else { // administrador para el mensajero del emulador
            Dispatch dispatch = new Dispatch(Dispatch.newTeam(code, "Jefe", "x"), t -> { });
            DispatchServer[] s = new DispatchServer[1];
            s[0] = new DispatchServer(dispatch, "Jefe", team, () -> { try { if (s[0] != null) System.out.println("STATE " + s[0].state()); } catch (Exception e) { } });
            s[0].act(new JSONObject().put("t", "addCourier").put("name", a[2]).put("password", a[3]).put("key", Crypto.userKey(a[2], a[3], code)));
            new Thread(() -> {
                try (DatagramSocket udp = new DatagramSocket()) {
                    byte[] name = "AJefe".getBytes();
                    byte[] hello = ByteBuffer.allocate(9 + name.length).put((byte) 'H').putLong(42).put(name).array();
                    while (true) {
                        byte[] p = Crypto.encrypt(team, hello);
                        udp.send(new DatagramPacket(p, p.length, local, 47476));
                        Thread.sleep(1000);
                    }
                } catch (Exception e) { e.printStackTrace(); }
            }).start();
            Scanner in = new Scanner(System.in);
            while (in.hasNextLine()) System.out.println("ACT " + s[0].act(new JSONObject(in.nextLine())));
        }
        System.exit(0);
    }
}
