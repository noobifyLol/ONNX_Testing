package pointandlearn;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

// saved words in ArrayList, written to 1 encrypted file
// file = PLNB1 (not encrypted) + vigenere encrypted text
// text = 1 entry per line, last line = sha256 of everything above
// hash matches after decrypt -> pw was right
// hash at the END not a header at start bc known header leaks the key
public class VocabNotebook {

    private static final byte[] MAGIC = "PLNB1\n".getBytes(StandardCharsets.US_ASCII);

    // wrong pw
    public static class WrongPasswordException extends Exception {
        public WrongPasswordException() {
            super("Wrong password (or the notebook file is damaged)");
        }
    }

    private final Path file;
    private final ArrayList<VocabEntry> entries = new ArrayList<>();
    private String password;

    public VocabNotebook(Path file) {
        this.file = file;
    }

    public Path getFile() {
        return file;
    }

    public boolean fileExists() {
        return Files.exists(file);
    }

    public boolean isOpen() {
        return password != null;
    }

    // decrypt + load. no file = new empty notebook
    public void open(String password) throws IOException, WrongPasswordException {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Password must not be empty");
        }
        entries.clear();
        if (!fileExists()) {
            this.password = password;
            return;
        }
        byte[] data = Files.readAllBytes(file);
        if (data.length < MAGIC.length || !Arrays.equals(Arrays.copyOf(data, MAGIC.length), MAGIC)) {
            throw new IOException("Not a Point & Learn notebook: " + file);
        }
        String text = Cipher.decryptText(Arrays.copyOfRange(data, MAGIC.length, data.length), password);

        int lastNewline = text.lastIndexOf('\n');
        if (lastNewline < 0) {
            throw new WrongPasswordException();
        }
        String body = text.substring(0, lastNewline);
        String hash = text.substring(lastNewline + 1);
        if (!sha256(body).equals(hash)) {
            throw new WrongPasswordException();
        }

        ArrayList<VocabEntry> loaded = new ArrayList<>();
        for (String line : body.split("\n")) {
            if (!line.isBlank()) {
                loaded.add(VocabEntry.fromLine(line));
            }
        }
        entries.addAll(loaded);
        this.password = password;
    }

    // encrypt + write. temp file first so a crash cant leave half a file
    public void save() throws IOException {
        requireOpen();
        StringBuilder body = new StringBuilder();
        for (VocabEntry e : entries) {
            body.append(e.toLine()).append('\n');
        }
        // open() splits on last newline so this comes back exact
        String text = body + "\n" + sha256(body.toString());
        byte[] encrypted = Cipher.encryptText(text, password);

        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        byte[] out = new byte[MAGIC.length + encrypted.length];
        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        System.arraycopy(encrypted, 0, out, MAGIC.length, encrypted.length);
        Files.write(temp, out);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    // false if word already in there
    public boolean add(VocabEntry entry) {
        requireOpen();
        if (contains(entry.word())) {
            return false;
        }
        entries.add(entry);
        return true;
    }

    public boolean contains(String word) {
        for (VocabEntry e : entries) {
            if (e.word().equalsIgnoreCase(word)) {
                return true;
            }
        }
        return false;
    }

    public void remove(int index) {
        entries.remove(index);
    }

    public List<VocabEntry> getEntries() {
        return Collections.unmodifiableList(entries);
    }

    // re-encrypt w/ new pw
    public void changePassword(String newPassword) throws IOException {
        requireOpen();
        if (newPassword == null || newPassword.isEmpty()) {
            throw new IllegalArgumentException("Password must not be empty");
        }
        String old = password;
        password = newPassword;
        try {
            save();
        } catch (IOException e) {
            password = old;
            throw e;
        }
    }

    // plain csv for excel/sheets, NOT encrypted
    public void exportCsv(Path out) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            w.write("Word,Definition,Date");
            w.newLine();
            for (VocabEntry e : entries) {
                w.write(csv(e.word()) + "," + csv(e.definition()) + "," + e.date());
                w.newLine();
            }
        }
    }

    static String csv(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private void requireOpen() {
        if (password == null) {
            throw new IllegalStateException("Notebook is not open");
        }
    }

    static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
