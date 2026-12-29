package dev.allow.backend;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Closed operator configuration, independent of email intake and one-use passes. */
record AiAccountSettings(Path directory, String question, Set<String> answers, int dailyLimit) {
    /** Prevents disclosure of the verification answers in diagnostics.
     * @return fixed nonsecret marker
     */
    @Override
    public String toString() { return "AiAccountSettings[REDACTED]"; }

    /** Loads a private bounded file and validates the independent storage directory.
     * @param path exact external settings path
     * @param root installed application root
     * @return validated settings
     * @throws IOException inaccessible or unsafe configuration
     */
    static AiAccountSettings load(Path path, Path root) throws IOException {
        external(path, root);
        AiPrivateFiles.protectedDirectory(path.getParent());
        JsonNode data = read(path);
        DocumentJson.fields(data, "directory", "question", "answers", "dailyLimit");
        Path directory = Path.of(text(data.path("directory"), 4096));
        external(directory, root);
        if (path.startsWith(directory)) throw new IOException("Separate account storage required");
        AiPrivateFiles.protectedDirectory(directory);
        JsonNode answers = data.path("answers");
        JsonNode limit = data.path("dailyLimit");
        if (!answers.isArray() || answers.isEmpty() || answers.size() > 32 || !limit.isInt() || limit.intValue() < 1) {
            throw new IOException("Invalid AI account policy");
        }
        Set<String> accepted = new HashSet<>();
        for (JsonNode answer : answers) accepted.add(normalize(text(answer, 256)));
        return new AiAccountSettings(directory, text(data.path("question"), 512), Set.copyOf(accepted), limit.intValue());
    }

    /** Requires a canonical path outside the installed application.
     * @param path configured private object
     * @param root canonical installation root
     * @throws IOException unsafe location
     */
    private static void external(Path path, Path root) throws IOException {
        if (!path.isAbsolute() || !path.normalize().equals(path) || path.startsWith(root) || path.getParent() == null) {
            throw new IOException("Invalid AI account path");
        }
    }

    /** Reads only a protected, regular, singly linked file with strict JSON.
     * @param path settings or account path
     * @return bounded validated JSON
     * @throws IOException unreadable or unsafe file
     */
    static JsonNode read(Path path) throws IOException {
        var attributes = AiPrivateFiles.attributes(path, false);
        if (attributes.size() > 16384 || ((Number) Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).intValue() != 1) {
            throw new IOException("Invalid AI account file");
        }
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(16385);
            if (bytes.length > 16384) throw new IOException("Invalid AI account file");
            return DocumentJson.decode(bytes);
        }
    }

    /** Validates a printable, nonempty operator string.
     * @param value strict JSON field
     * @param limit bound in UTF-16 code units
     * @return validated text
     * @throws IOException missing or malformed field
     */
    private static String text(JsonNode value, int limit) throws IOException {
        if (!value.isTextual() || value.textValue().isBlank() || value.textValue().length() > limit
                || value.textValue().chars().anyMatch(Character::isISOControl)) throw new IOException("Invalid AI account field");
        return value.textValue();
    }

    /** Matches the same whitespace and case policy during setup and registration.
     * @param value operator or applicant answer
     * @return comparison form
     */
    static String normalize(String value) { return value.strip().toLowerCase(Locale.ROOT); }
}
