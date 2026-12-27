package free.rewind;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

/**
 * Host regression tests. Compile Vault.java and VaultTest.java with android.jar
 * on the class path. Run free.rewind.VaultTest with -Xmx24m to check streaming.
 * The only files touched are in a fresh temporary directory.
 */
public final class VaultTest {
    private static final int CHUNK = 256 * 1024, HEADER = 72, TAG = 16;
    private static final String PASS = "tên-2026";
    private final File dir;
    private final Vault vault;

    private VaultTest(File dir) {
        this.dir = dir;
        vault = new Vault(dir);
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("rewind-vault-test-").toFile();
        try {
            VaultTest test = new VaultTest(dir);
            test.passwords();
            test.files();
            test.streaming();
            test.races();
            test.noPartials();
            System.out.println("Vault tests passed");
        } finally {
            for (File file : dir.listFiles()) Files.delete(file.toPath());
            Files.delete(dir.toPath());
        }
    }

    private void passwords() throws Exception {
        check(!vault.configured() && !vault.unlocked());
        rejects(IllegalArgumentException.class, () -> vault.setup("1234567".toCharArray()));
        check(!vault.configured());
        char[] input = PASS.toCharArray();
        vault.setup(input);
        Arrays.fill(input, '\0');
        check(vault.configured() && vault.unlocked());
        vault.lock();
        check(!vault.unlocked());
        File config = path("vault.key");
        byte[] original = bytes(config);
        rejects(IllegalStateException.class, () -> vault.setup("replaced!".toCharArray()));
        check(Arrays.equals(bytes(config), original));
        check(!vault.unlock("bad guess".toCharArray()) && !vault.unlocked());
        byte[] damaged = original.clone();
        damaged[damaged.length - 1] ^= 1;
        write(config, damaged);
        check(!vault.unlock(PASS.toCharArray()) && !vault.unlocked());
        write(config, new byte[0]);
        check(vault.configured());
        rejects(IllegalStateException.class, () -> vault.setup(PASS.toCharArray()));
        rejects(IOException.class, () -> vault.unlock(PASS.toCharArray()));
        write(config, original);
        check(vault.unlock(PASS.toCharArray()));
    }

    private void files() throws Exception {
        File plain = path("original"), encrypted = path("sealed"), output = path("view");
        Random random = new Random(19);
        for (int n : new int[] {0, 1, CHUNK - 1, CHUNK, CHUNK + 1, CHUNK * 2 + 37}) {
            byte[] content = new byte[n];
            random.nextBytes(content);
            write(plain, content);
            vault.encrypt(plain, encrypted);
            check(Arrays.equals(bytes(plain), content));
            rejects(FileAlreadyExistsException.class, () -> vault.decrypt(encrypted, plain));
            rejects(FileAlreadyExistsException.class, () -> vault.encrypt(plain, encrypted));
            rejects(FileAlreadyExistsException.class, () -> vault.encrypt(plain, plain));
            check(Arrays.equals(bytes(plain), content));
            vault.decrypt(encrypted, output);
            check(Arrays.equals(bytes(output), content));
            Files.delete(output.toPath());
            Files.delete(encrypted.toPath());
        }
        vault.encrypt(plain, encrypted);
        File second = path("sealed-again");
        vault.encrypt(plain, second);
        byte[] sealed = bytes(encrypted);
        check(!Arrays.equals(sealed, bytes(second)));
        vault.lock();
        rejects(IllegalStateException.class, () -> vault.decrypt(encrypted, output));
        rejects(IllegalStateException.class, () -> vault.encrypt(plain, output));
        check(!output.exists());
        Vault reopened = new Vault(dir);
        check(!reopened.unlocked() && reopened.unlock(PASS.toCharArray()));
        reopened.decrypt(encrypted, output);
        check(Arrays.equals(bytes(plain), bytes(output)));
        Files.delete(output.toPath());
        reopened.lock();
        check(vault.unlock(PASS.toCharArray()));

        // Cover version, declared length, nonce, key envelope, segments and final tag.
        for (int offset : new int[] {3, 11, 12, 24, HEADER - 1, HEADER, HEADER + CHUNK, sealed.length - 1}) {
            byte[] damaged = sealed.clone();
            damaged[offset] ^= 1;
            rejectsMedia(damaged);
        }
        rejectsMedia(Arrays.copyOf(sealed, HEADER - 1));
        rejectsMedia(Arrays.copyOf(sealed, HEADER + CHUNK + TAG));
        rejectsMedia(Arrays.copyOf(sealed, sealed.length - 1));
        rejectsMedia(Arrays.copyOf(sealed, sealed.length + 1));
        byte[] reordered = sealed.clone();
        int block = CHUNK + TAG;
        System.arraycopy(sealed, HEADER, reordered, HEADER + block, block);
        System.arraycopy(sealed, HEADER + block, reordered, HEADER, block);
        rejectsMedia(reordered);
        byte[] mixed = sealed.clone();
        System.arraycopy(bytes(second), HEADER, mixed, HEADER, block);
        rejectsMedia(mixed);
        check(Arrays.equals(bytes(encrypted), sealed));
    }

    private void rejectsMedia(byte[] damaged) throws Exception {
        File bad = path("damaged"), out = path("invalid-output");
        write(bad, damaged);
        rejects(Exception.class, () -> vault.decrypt(bad, out));
        check(!out.exists() && vault.unlocked());
        noPartials();
    }

    private void streaming() throws Exception {
        File plain = path("video"), cipher = path("movie"), output = path("play");
        byte[] block = new byte[65536];
        Random random = new Random(7);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (OutputStream stream = Files.newOutputStream(plain.toPath())) {
            for (int i = 0; i < 512; i++) {
                random.nextBytes(block);
                stream.write(block);
                digest.update(block);
            }
        }
        byte[] expected = digest.digest();
        vault.encrypt(plain, cipher);
        vault.decrypt(cipher, output);
        try (InputStream stream = Files.newInputStream(output.toPath())) {
            for (int n; (n = stream.read(block)) != -1;) digest.update(block, 0, n);
        }
        check(Arrays.equals(expected, digest.digest()));
    }

    private void races() throws Exception {
        // Competing publishers must never replace one another.
        File target = path("shared");
        CountDownLatch start = new CountDownLatch(1);
        java.util.concurrent.Callable<Boolean> job = () -> {
            start.await();
            try {
                vault.encrypt(path("original"), target);
                return true;
            } catch (FileAlreadyExistsException lost) {
                return false;
            }
        };
        FutureTask<Boolean> a = new FutureTask<>(job), b = new FutureTask<>(job);
        new Thread(a).start();
        new Thread(b).start();
        start.countDown();
        boolean first = a.get(), second = b.get();
        check(first != second);
        vault.decrypt(target, path("winner"));
        check(Arrays.equals(bytes(path("winner")), bytes(path("original"))));

        // Pause a worker after obtaining its session and before opening its source.
        CountDownLatch entered = new CountDownLatch(1), proceed = new CountDownLatch(1);
        File paused = new File(dir, "movie") {
            @Override public String getPath() {
                entered.countDown();
                try { proceed.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
                return super.getPath();
            }
        };
        FutureTask<Boolean> task = new FutureTask<>(() -> {
            rejects(IllegalStateException.class, () -> vault.decrypt(paused, path("cancelled")));
            return true;
        });
        new Thread(task).start();
        try {
            check(entered.await(10, java.util.concurrent.TimeUnit.SECONDS));
            vault.lock();
        } finally {
            proceed.countDown();
        }
        check(task.get() && !vault.unlocked() && !path("cancelled").exists());
    }

    private void noPartials() {
        for (File file : dir.listFiles()) check(!file.getName().endsWith(".part"));
    }

    private File path(String name) { return new File(dir, name); }
    private static byte[] bytes(File file) throws IOException { return Files.readAllBytes(file.toPath()); }
    private static void write(File file, byte[] content) throws IOException { Files.write(file.toPath(), content); }
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    private interface Action { void run() throws Exception; }

    private static void rejects(Class<? extends Exception> expected, Action action) throws Exception {
        try {
            action.run();
        } catch (Exception e) {
            if (expected.isInstance(e)) return;
            throw e;
        }
        throw new AssertionError("Expected " + expected.getSimpleName());
    }
}
