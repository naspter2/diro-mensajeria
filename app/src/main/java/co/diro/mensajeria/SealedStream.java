package co.diro.mensajeria;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

import javax.crypto.spec.SecretKeySpec;

/** Mensajes de texto cifrados sobre una conexión: primero el largo y luego el contenido. */
final class SealedStream implements Closeable {
    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private volatile SecretKeySpec key;

    SealedStream(Socket socket, SecretKeySpec key) throws IOException {
        this.socket = socket;
        this.key = key;
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        out = new DataOutputStream(socket.getOutputStream());
    }

    void use(SecretKeySpec key) {
        this.key = key;
    }

    String read(int maxBytes) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > maxBytes) throw new IOException("Mensaje demasiado grande");
        byte[] sealed = new byte[length];
        in.readFully(sealed);
        byte[] plain = Crypto.decrypt(key, sealed, length);
        if (plain == null) throw new IOException("Cifrado con otra llave");
        return new String(plain, StandardCharsets.UTF_8);
    }

    synchronized void write(String text) throws IOException {
        try {
            byte[] sealed = Crypto.encrypt(key, text.getBytes(StandardCharsets.UTF_8));
            out.writeInt(sealed.length);
            out.write(sealed);
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
