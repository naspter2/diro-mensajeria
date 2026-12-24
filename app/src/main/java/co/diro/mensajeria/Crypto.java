package co.diro.mensajeria;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Llaves y cifrado. La del equipo protege la voz; la de cada usuario protege lo que solo él puede ver. */
final class Crypto {
    static final int CODE_LENGTH = 12;
    private static final String CODE_LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"; // sin las que se confunden: I L O 0 1
    private static final int NONCE_BYTES = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private Crypto() {
    }

    static String randomCode() {
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < CODE_LENGTH; i++) code.append(CODE_LETTERS.charAt(RANDOM.nextInt(CODE_LETTERS.length())));
        return code.toString();
    }

    static boolean isCode(String code) {
        for (char letter : code.toCharArray()) if (CODE_LETTERS.indexOf(letter) < 0) return false;
        return code.length() == CODE_LENGTH;
    }

    static String teamKey(String code) throws GeneralSecurityException {
        return derive(code, "diro equipo");
    }

    static String userKey(String user, String password, String code) throws GeneralSecurityException {
        return derive(password, "diro " + code + " " + user.toLowerCase(Locale.ROOT));
    }

    private static String derive(String secret, String salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(secret.toCharArray(), salt.getBytes(StandardCharsets.UTF_8), 100_000, 256);
        return Base64.getEncoder().encodeToString(
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
    }

    static SecretKeySpec key(String derived) {
        return new SecretKeySpec(Base64.getDecoder().decode(derived), "AES");
    }

    static byte[] encrypt(SecretKeySpec key, byte[] plain) throws GeneralSecurityException {
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        byte[] sealed = cipher.doFinal(plain);
        return ByteBuffer.allocate(NONCE_BYTES + sealed.length).put(nonce).put(sealed).array();
    }

    /** Devuelve null si se cifró con otra llave o está alterado. */
    static byte[] decrypt(SecretKeySpec key, byte[] sealed, int length) {
        if (length <= NONCE_BYTES) return null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, sealed, 0, NONCE_BYTES));
            return cipher.doFinal(sealed, NONCE_BYTES, length - NONCE_BYTES);
        } catch (GeneralSecurityException e) {
            return null;
        }
    }
}
