package dev.allow.backend;

import dev.allow.worker.Hashes;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** External one-use app markers; plaintext tokens are never retained or returned. */
@Component
final class AiGrants {
    private final Path directory;

    /** Validates explicitly provisioned storage without opening any credentials.
     * @param value explicit external directory
     * @param installation package root excluded from grants
     * @throws IOException invalid storage
     */
    AiGrants(@Value("${allow.ai.grants-directory:}") String value,
             @Value("${allow.corpus.root:}") String installation) throws IOException {
        directory = value.isBlank() ? null : Path.of(value);
        if (directory == null) return;
        if (!directory.isAbsolute() || !directory.normalize().equals(directory)
                || (!installation.isBlank() && directory.startsWith(Path.of(installation).toAbsolutePath().normalize()))) {
            throw new IOException("AI grant directory rejected");
        }
        AiPrivateFiles.protectedDirectory(directory);
    }

    /** Indicates whether public AI grants were explicitly provisioned.
     * @return configured storage selection
     */
    boolean enabled() { return directory != null; }

    /** Validates then atomically deletes a pending marker before granting authority.
     * @param token transient app token
     * @return Unix seconds deadline
     * @throws AiFailure invalid or consumed grant
     */
    synchronized long consume(String token) {
        if (directory == null || token == null || !token.matches("allow_ai_[A-Za-z0-9_-]{43}")) throw new AiFailure("FORBIDDEN");
        try {
            AiPrivateFiles.protectedDirectory(directory);
            Path marker = directory.resolve(Hashes.text(token));
            PosixFileAttributes before = AiPrivateFiles.attributes(marker, false);
            if (before.size() > 21 || ((Number) Files.getAttribute(marker, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1) {
                throw new IOException("AI grant rejected");
            }
            byte[] bytes;
            try (var input = Files.newInputStream(marker, LinkOption.NOFOLLOW_LINKS)) { bytes = input.readNBytes(22); }
            String value = new String(bytes, StandardCharsets.US_ASCII);
            if (!value.matches("[1-9][0-9]{0,18}\\n")) throw new IOException("AI grant rejected");
            long expiry = Long.parseLong(value.strip());
            if (expiry <= System.currentTimeMillis() / 1000 || expiry > Long.MAX_VALUE / 1000) throw new IOException("AI grant rejected");
            PosixFileAttributes after = AiPrivateFiles.attributes(marker, false);
            if (!java.util.Objects.equals(before.fileKey(), after.fileKey()) || before.size() != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())) throw new IOException("AI grant rejected");
            Files.delete(marker);
            return expiry;
        } catch (IOException | RuntimeException failure) { throw new AiFailure("FORBIDDEN"); }
    }
}
