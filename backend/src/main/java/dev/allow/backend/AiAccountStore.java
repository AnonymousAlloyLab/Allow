package dev.allow.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.allow.worker.Hashes;
import dev.allow.worker.JsonWire;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Single-writer private account files with atomic, durable usage reservations. */
final class AiAccountStore implements AutoCloseable {
    private static final int ITERATIONS = 600000;
    private final AiAccountSettings settings;
    private final FileChannel owner;
    private final SecureRandom random = new SecureRandom();

    /** Exclusively claims this store for one server until shutdown.
     * @param settings trusted external storage
     * @throws IOException untrusted or busy storage
     */
    AiAccountStore(AiAccountSettings settings) throws IOException {
        this.settings = settings;
        Path lock = settings.directory().resolve("accounts.lock");
        owner = FileChannel.open(lock, Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            AiPrivateFiles.attributes(lock, false);
            if (owner.tryLock() == null) throw new IOException("AI account store busy");
        } catch (IOException | RuntimeException failure) {
            owner.close();
            throw new IOException("Cannot claim AI account store");
        }
    }

    /** Creates a fresh account or checks its password, doing equal password work for unknown logins.
     * @param username validated canonical username
     * @param password unmodified password
     * @param answer registration answer, or null for sign-in
     * @param day current UTC day
     * @throws IOException unavailable storage or password service
     * @throws AiFailure rejected login or registration
     */
    synchronized void authenticate(String username, String password, String answer, long day) throws IOException {
        ObjectNode account;
        try { account = load(username); }
        catch (NoSuchFileException absent) { account = null; }
        byte[] salt = new byte[16];
        if (account == null) random.nextBytes(salt);
        else salt = HexFormat.of().parseHex(account.path("salt").textValue());
        byte[] derived = derive(password, salt);
        if (answer == null) {
            if (account == null || !MessageDigest.isEqual(derived, HexFormat.of().parseHex(account.path("hash").textValue()))) {
                throw new AiFailure("LOGIN_FAILED");
            }
            return;
        }
        if (account != null || !settings.answers().contains(AiAccountSettings.normalize(answer))) throw new AiFailure("REGISTRATION_FAILED");
        ObjectNode fresh = JsonNodeFactory.instance.objectNode().put("username", username)
                .put("scheme", "PBKDF2WithHmacSHA256").put("iterations", ITERATIONS)
                .put("salt", HexFormat.of().formatHex(salt)).put("hash", HexFormat.of().formatHex(derived))
                .put("day", day).put("used", 0);
        save(fresh);
    }

    /** Uses the platform password derivation implementation and clears temporary character buffers.
     * @param password exact submitted password
     * @param salt account-specific random salt
     * @return fixed-length password verifier
     * @throws IOException missing platform password algorithm
     */
    private byte[] derive(String password, byte[] salt) throws IOException {
        char[] characters = password.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(characters, salt, ITERATIONS, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch (GeneralSecurityException unavailable) { throw new IOException("Password service unavailable"); }
        finally { spec.clearPassword(); Arrays.fill(characters, '\0'); }
    }

    /** Reads or atomically reserves one send, counting failed or interrupted provider calls.
     * @param username canonical account identity
     * @param day UTC epoch day
     * @param reserve true only for the first valid consent of a specific attempt
     * @return remaining sends
     * @throws IOException missing, invalid or undurable account
     * @throws AiFailure daily allowance exhausted
     */
    synchronized int remaining(String username, long day, boolean reserve) throws IOException {
        ObjectNode account = load(username);
        long previous = account.path("day").longValue();
        if (previous > day) throw new IOException("Account clock moved backwards");
        int used = previous == day ? account.path("used").intValue() : 0;
        if (reserve) {
            if (used >= settings.dailyLimit()) throw new AiFailure("DAILY_LIMIT");
            save(account.put("day", day).put("used", ++used));
        }
        return Math.max(0, settings.dailyLimit() - used);
    }

    /** Rejects unknown formats, identities and corrupted counters without resetting usage.
     * @param username canonical username
     * @return verified private account record
     * @throws IOException untrusted or unavailable account
     */
    private ObjectNode load(String username) throws IOException {
        if (!owner.isOpen()) throw new IOException("Store closed");
        AiPrivateFiles.protectedDirectory(settings.directory());
        JsonNode data = AiAccountSettings.read(path(username));
        if (!data.isObject() || data.size() != 7 || !username.equals(data.path("username").textValue())
                || !"PBKDF2WithHmacSHA256".equals(data.path("scheme").textValue())
                || !data.path("iterations").isInt() || data.path("iterations").intValue() != ITERATIONS
                || !data.path("salt").asText().matches("[0-9a-f]{32}") || !data.path("salt").isTextual()
                || !data.path("hash").asText().matches("[0-9a-f]{64}") || !data.path("hash").isTextual()
                || !data.path("day").isIntegralNumber() || !data.path("day").canConvertToLong() || data.path("day").longValue() < 0
                || !data.path("used").isInt() || data.path("used").intValue() < 0) throw new IOException("Invalid account record");
        return (ObjectNode) data;
    }

    /** Uses only fixed ASCII digest names beneath the locked directory.
     * @param username canonical username
     * @return account path
     */
    private Path path(String username) { return settings.directory().resolve(Hashes.text(username) + ".json"); }

    /** Forces contents and the atomic rename before admitting any provider attempt.
     * @param data complete validated record
     * @throws IOException failed or indeterminate persistence
     */
    private void save(ObjectNode data) throws IOException {
        Path directory = settings.directory();
        AiPrivateFiles.protectedDirectory(directory);
        Path temp = Files.createTempFile(directory, ".account-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            try (var file = FileChannel.open(temp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer bytes = ByteBuffer.wrap(JsonWire.encode(data));
                while (bytes.hasRemaining()) file.write(bytes);
                file.force(true);
            }
            Files.move(temp, path(data.path("username").textValue()), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            try (var folder = FileChannel.open(directory, StandardOpenOption.READ)) { folder.force(true); }
        } finally { Files.deleteIfExists(temp); }
    }

    /** Releases the single-writer lock.
     * @throws IOException failed close
     */
    @Override
    public synchronized void close() throws IOException { owner.close(); }
}
