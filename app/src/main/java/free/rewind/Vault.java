package free.rewind;

import android.content.Context;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * App-private files only. Run password and file operations on a worker. The caller
 * owns the password arrays and must clear them, and owns all plaintext outputs.
 * A lock also invalidates work in progress, including a pending password check.
 */
final class Vault {
    // V1 fixes the KDF parameters, chunk size, and big-endian encoding.
    private static final int AUTH = 0x52574b01;   // RWK, version 1
    private static final int MEDIA = 0x52574d01;  // RWM, version 1
    private static final int ITERATIONS = 600_000;
    private static final int KEY = 32, SALT = 16, IV = 12, TAG = 16;
    private static final int CHUNK = 256 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final File auth;
    private byte[] master;
    private long generation;

    Vault(Context context) {
        this(context.getFilesDir());
    }

    Vault(File filesDir) {
        auth = new File(filesDir, "vault.key");
    }

    boolean configured() {
        // Even damaged configuration must not be silently replaced.
        return Files.exists(auth.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    synchronized boolean unlocked() {
        return master != null;
    }

    synchronized void lock() {
        ++generation;
        if (master != null) Arrays.fill(master, (byte) 0);
        master = null;
    }

    private synchronized long beginAttempt() {
        lock();
        return generation;
    }

    private synchronized void check(long ticket) {
        if (generation != ticket) throw new IllegalStateException("Private album locked");
    }

    private synchronized long session() {
        if (master == null) throw new IllegalStateException("Private album locked");
        return generation;
    }

    private synchronized SecretKeySpec masterKey(long ticket) {
        check(ticket);
        return new SecretKeySpec(master, "AES");
    }

    void setup(char[] password) throws Exception {
        if (configured()) throw new IllegalStateException("Private album already configured");
        if (password == null || Character.codePointCount(password, 0, password.length) < 8) {
            throw new IllegalArgumentException("Use at least 8 characters");
        }
        long ticket = beginAttempt();
        byte[] salt = random(SALT);
        byte[] header = ByteBuffer.allocate(4 + SALT).putInt(AUTH).put(salt).array();
        SecretKeySpec wrappingKey = derive(password, salt);
        File temp = stage(auth);
        byte[] secret = random(KEY);
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                writeKey(out, header, wrappingKey, secret);
                out.getFD().sync();
            }
            synchronized (this) {
                check(ticket);
                publish(temp, auth);
                master = secret;
                secret = null; // Ownership passes to the live session.
            }
        } finally {
            if (secret != null) Arrays.fill(secret, (byte) 0);
            Files.deleteIfExists(temp.toPath());
        }
    }

    boolean unlock(char[] password) throws Exception {
        long ticket = beginAttempt();
        if (password == null || password.length == 0 || !configured()) return false;
        byte[] secret = null;
        try {
            try (DataInputStream in = new DataInputStream(new FileInputStream(auth))) {
                byte[] header = read(in, 4 + SALT);
                if (ByteBuffer.wrap(header).getInt() != AUTH) throw invalid();
                byte[] salt = Arrays.copyOfRange(header, 4, header.length);
                secret = readKey(in, header, derive(password, salt));
                if (in.read() != -1) throw invalid();
            }
            synchronized (this) {
                check(ticket);
                master = secret;
                secret = null;
                return true;
            }
        } catch (BadPaddingException wrongPasswordOrInvalidTag) {
            return false;
        } finally {
            if (secret != null) Arrays.fill(secret, (byte) 0);
        }
    }

    void encrypt(File plain, File ciphertext) throws Exception {
        transform(plain, ciphertext, true);
    }

    void decrypt(File ciphertext, File plain) throws Exception {
        transform(ciphertext, plain, false);
    }

    private void transform(File source, File target, boolean encrypt) throws Exception {
        long ticket = session();
        File temp = stage(target);
        byte[] fileKey = null;
        try {
            try (FileInputStream stream = new FileInputStream(source);
                 DataInputStream in = new DataInputStream(stream);
                 FileOutputStream out = new FileOutputStream(temp)) {
                byte[] header;
                if (encrypt) {
                    header = ByteBuffer.allocate(12).putInt(MEDIA).putLong(stream.getChannel().size()).array();
                    fileKey = random(KEY);
                    writeKey(out, header, masterKey(ticket), fileKey);
                } else {
                    header = read(in, 12);
                    if (ByteBuffer.wrap(header).getInt() != MEDIA) throw invalid();
                    fileKey = readKey(in, header, masterKey(ticket));
                }
                chunks(in, out, ticket, header, fileKey, encrypt);
                if (in.read() != -1) throw invalid();
                out.getFD().sync();
            }
            synchronized (this) {
                check(ticket);
                publish(temp, target);
            }
        } finally {
            if (fileKey != null) Arrays.fill(fileKey, (byte) 0);
            Files.deleteIfExists(temp.toPath());
        }
    }

    // Every encryption gets an independent random file key. The 96-bit counter
    // nonce is unique under that key. Authenticated length + position bind order
    // and the last segment. Even an empty input gets an authenticated segment.
    private void chunks(DataInputStream in, FileOutputStream out, long ticket,
                        byte[] header, byte[] fileKey, boolean encrypt) throws Exception {
        long remaining = ByteBuffer.wrap(header).getLong(4);
        if (remaining < 0) throw invalid();
        SecretKeySpec key = new SecretKeySpec(fileKey, "AES");
        byte[] input = new byte[(int) Math.min(CHUNK, remaining) + TAG];
        byte[] output = new byte[input.length];
        ByteBuffer iv = ByteBuffer.allocate(IV);
        long index = 0;
        try {
            do {
                check(ticket);
                int size = (int) Math.min(CHUNK, remaining);
                int count = size + (encrypt ? 0 : TAG);
                in.readFully(input, 0, count);
                iv.putLong(IV - 8, index++);
                Cipher cipher = gcm(encrypt, key, iv.array(), header);
                int written = cipher.doFinal(input, 0, count, output, 0);
                out.write(output, 0, written);
                remaining -= size;
            } while (remaining > 0);
        } finally {
            Arrays.fill(input, (byte) 0);
            Arrays.fill(output, (byte) 0);
        }
    }

    // Each key envelope is header | random nonce | encrypted key | GCM tag.
    // The only persisted password check is successful opening of the master key.
    private static void writeKey(FileOutputStream out, byte[] header, SecretKeySpec wrappingKey,
                                 byte[] secret) throws Exception {
        byte[] iv = random(IV);
        out.write(header);
        out.write(iv);
        out.write(gcm(true, wrappingKey, iv, header).doFinal(secret));
    }

    private static byte[] readKey(DataInputStream in, byte[] header,
                                  SecretKeySpec wrappingKey) throws Exception {
        return gcm(false, wrappingKey, read(in, IV), header).doFinal(read(in, KEY + TAG));
    }

    private static SecretKeySpec derive(char[] password, byte[] salt) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, ITERATIONS, KEY * 8);
        byte[] key = null;
        try {
            key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new SecretKeySpec(key, "AES");
        } finally {
            spec.clearPassword();
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }

    private static Cipher gcm(boolean encrypt, SecretKeySpec key, byte[] iv, byte[] header)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        cipher.updateAAD(header);
        return cipher;
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static byte[] read(DataInputStream in, int length) throws IOException {
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return bytes;
    }

    private static IOException invalid() {
        return new IOException("Invalid private album file");
    }

    private static File stage(File target) throws IOException {
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(target.getName());
        }
        return File.createTempFile(".rewind-", ".part", target.getAbsoluteFile().getParentFile());
    }

    // Serialize publication across instances in this single-process app. Both
    // names are in one internal directory, so Android uses a same-volume rename.
    private static synchronized void publish(File temp, File target) throws IOException {
        Files.move(temp.toPath(), target.toPath()); // No REPLACE_EXISTING.
    }
}
