package pointandlearn;

import java.nio.charset.StandardCharsets;

// caesar cipher from class but extended
// vigenere = shift changes every char, comes from password[i % len]
// all 256 byte values not just a-z so spaces/newlines/accents get encrypted too
// encrypt c = (p + k) mod 256, decrypt p = (c - k) mod 256
// not real security, repeating key breaks w/ frequency analysis. use AES irl
public final class Cipher {

    public static final int ALPHABET_SIZE = 256;

    private Cipher() {
    }

    // og caesar, only moves letters
    public static String caesar(String text, int shift) {
        int s = Math.floorMod(shift, 26);
        StringBuilder out = new StringBuilder(text.length());
        for (char ch : text.toCharArray()) {
            if (ch >= 'A' && ch <= 'Z') {
                out.append((char) ('A' + (ch - 'A' + s) % 26));
            } else if (ch >= 'a' && ch <= 'z') {
                out.append((char) ('a' + (ch - 'a' + s) % 26));
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    // vigenere encrypt bytes
    public static byte[] encrypt(byte[] plain, String password) {
        return shiftAll(plain, password, +1);
    }

    // decrypt, same thing backwards
    public static byte[] decrypt(byte[] cipher, String password) {
        return shiftAll(cipher, password, -1);
    }

    // string version
    public static byte[] encryptText(String text, String password) {
        return encrypt(text.getBytes(StandardCharsets.UTF_8), password);
    }

    // back to string
    public static String decryptText(byte[] cipher, String password) {
        return new String(decrypt(cipher, password), StandardCharsets.UTF_8);
    }

    private static byte[] shiftAll(byte[] input, String password, int direction) {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Password must not be empty");
        }
        byte[] key = password.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[input.length];
        for (int i = 0; i < input.length; i++) {
            int p = input[i] & 0xFF; // & 0xFF bc java bytes are signed
            int k = key[i % key.length] & 0xFF;
            out[i] = (byte) Math.floorMod(p + direction * k, ALPHABET_SIZE);
        }
        return out;
    }
}
