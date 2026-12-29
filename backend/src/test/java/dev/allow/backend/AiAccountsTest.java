package dev.allow.backend;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.allow.worker.Hashes;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;

/** Account storage, session identity and quota checks using only disposable files. */
class AiAccountsTest {
    private static final String ROOT = "/unrelated-installation";
    private static final String PASSWORD = "A synthetic password with spaces ";
    private final Time clock = new Time();
    @TempDir private Path temporary;
    private Path directory;
    private Path config;

    /** Starts just before a UTC day boundary without changing the host clock. */
    private static final class Time extends Clock {
        private Instant now = Instant.parse("2026-01-01T23:59:59Z");
        /** Returns the fixed test zone.
         * @return UTC
         */
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        /** Keeps the test clock in UTC.
         * @param zone unused test zone
         * @return original clock
         */
        @Override public Clock withZone(ZoneId zone) { return this; }
        /** Reads the deterministic wall time.
         * @return test instant
         */
        @Override public Instant instant() { return now; }
    }

    /** Creates separate private settings and data paths for a one-send account.
     * @throws IOException test storage failure
     */
    @BeforeEach void setup() throws IOException {
        Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rwx------"));
        directory = Files.createDirectory(temporary.resolve("accounts"));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        ObjectNode data = JsonNodeFactory.instance.objectNode().put("directory", directory.toString())
                .put("question", "What color is the sky?").put("dailyLimit", 1);
        data.putArray("answers").add("  Blue ").add("azure");
        config = Files.writeString(temporary.resolve("settings.json"), data.toString());
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rw-------"));
    }

    /** Reopens the actual account store on the controlled clock.
     * @return fresh session registry
     * @throws IOException untrusted or unavailable private storage
     */
    private AiAccounts open() throws IOException {
        return new AiAccounts(AiAccountSettings.load(config, Path.of(ROOT)), clock, false);
    }

    /** Supplies a synthetic registration or sign-in body.
     * @param name chosen username
     * @param answer registration answer or null for sign-in
     * @return exact credential fields
     */
    private ObjectNode credentials(String name, String answer) {
        ObjectNode value = JsonNodeFactory.instance.objectNode().put("username", name).put("password", PASSWORD);
        return answer == null ? value : value.put("answer", answer);
    }

    /** Captures a credential check for a rejection assertion. */
    private record Attempt(AiAccounts accounts, ObjectNode input) implements Executable {
        /** Attempts exactly one registration or sign-in.
         * @throws IOException fixture failure
         */
        public void execute() throws IOException { accounts.authenticate(input, input.has("answer")); }
    }

    /** Checks exact public rejection categories without reflecting input values.
     * @param code expected denial
     * @param operation guarded operation
     */
    private void denied(String code, Executable operation) {
        assertEquals(code, assertThrows(AiFailure.class, operation).code());
    }

    /** Challenges and names are normalized while the password must match exactly.
     * @throws IOException fixture failure
     */
    @Test void authentication() throws IOException {
        try (AiAccounts accounts = open()) {
            denied("INVALID_REQUEST", new Attempt(accounts, credentials("../a", "blue")));
            denied("INVALID_REQUEST", new Attempt(accounts, credentials("Ada", "blue").put("password", "short")));
            denied("REGISTRATION_FAILED", new Attempt(accounts, credentials("Ada", "green")));
            denied("LOGIN_FAILED", new Attempt(accounts, credentials("Ada", null)));
            String first = accounts.authenticate(credentials("Ada", " bLUE  "), true);
            assertEquals("ada", accounts.issued(first).username());
            denied("REGISTRATION_FAILED", new Attempt(accounts, credentials("ADA", "azure").put("password", PASSWORD + "x")));
            denied("LOGIN_FAILED", new Attempt(accounts, credentials("ada", null).put("password", PASSWORD.strip())));
            String second = accounts.authenticate(credentials("aDA", null), false);
            assertNotEquals(first, second);
            assertEquals("ada", accounts.issued(second).username());
            assertFalse(accounts.view(null).toString().contains("azure"));
        }
    }

    /** Equal passwords get different salts and verifiers. Sessions expire on restart while usage persists.
     * @throws IOException fixture failure
     */
    @Test void restartPreservesOnlyAccountsAndUsage() throws IOException {
        String token;
        AiLogin login;
        try (AiAccounts accounts = open()) {
            assertThrows(IOException.class, this::open);
            token = accounts.authenticate(credentials("Alice", "blue"), true);
            login = accounts.issued(token);
            login.reserve();
            AiLogin other = accounts.issued(accounts.authenticate(credentials("Bob", "blue"), true));
            var alice = AiAccountSettings.read(directory.resolve(Hashes.text("alice") + ".json"));
            var bob = AiAccountSettings.read(directory.resolve(Hashes.text("bob") + ".json"));
            assertNotEquals(alice.get("salt"), bob.get("salt"));
            assertNotEquals(alice.get("hash"), bob.get("hash"));
            assertTrue(alice.path("salt").asText().matches("[a-f0-9]{32}"));
            assertFalse(alice.toString().contains(PASSWORD));
            assertFalse(alice.toString().contains(token));
            assertEquals(1, accounts.view(other).path("remaining").intValue());
        }
        assertFalse(login.live());
        try (AiAccounts reopened = open()) {
            assertNull(reopened.issued(token));
            AiLogin fresh = reopened.issued(reopened.authenticate(credentials("ALICE", null), false));
            assertEquals(0, reopened.view(fresh).path("remaining").intValue());
            denied("DAILY_LIMIT", fresh::reserve);
        }
    }

    /** Usage resets at midnight UTC and the wall-clock deadline is exclusive.
     * @throws IOException fixture failure
     */
    @Test void quotaRolloverAndExpiry() throws IOException {
        try (AiAccounts accounts = open()) {
            String token = accounts.authenticate(credentials("Ada", "blue"), true);
            AiLogin login = accounts.issued(token);
            Instant expires = clock.now.plusSeconds(43200);
            assertEquals(expires.toString(), login.expiresAt());
            login.reserve();
            denied("DAILY_LIMIT", login::reserve);
            clock.now = clock.now.plusSeconds(1);
            assertEquals(1, accounts.view(login).path("remaining").intValue());
            login.reserve();
            clock.now = clock.now.minusSeconds(1);
            denied("UNAVAILABLE", login::reserve);
            clock.now = expires.minusMillis(1);
            assertTrue(login.live());
            denied("DAILY_LIMIT", login::reserve);
            clock.now = expires;
            assertFalse(login.live());
            assertTrue(accounts.view(login).path("username").isNull());
            denied("FORBIDDEN", login::reserve);
        }
    }

    /** Parallel sessions race for the same last send. */
    private record Claim(CyclicBarrier start, AiLogin login) implements Callable<String> {
        /** Waits for both threads to start before claiming.
         * @return successful reservation or the precise rejection code
         * @throws Exception broken or timed-out barrier
         */
        public String call() throws Exception {
            start.await(10, TimeUnit.SECONDS);
            try { login.reserve(); return "RESERVED"; }
            catch (AiFailure denied) { return denied.code(); }
        }
    }

    /** Exactly one concurrent send is durably admitted across two sessions.
     * @throws Exception fixture or thread failure
     */
    @Test void lastSendIsAtomic() throws Exception {
        try (AiAccounts accounts = open()) {
            AiLogin first = accounts.issued(accounts.authenticate(credentials("Ada", "blue"), true));
            AiLogin second = accounts.issued(accounts.authenticate(credentials("ada", null), false));
            var workers = Executors.newFixedThreadPool(2);
            var start = new CyclicBarrier(2);
            try {
                var one = workers.submit(new Claim(start, first));
                var two = workers.submit(new Claim(start, second));
                assertEquals(Set.of("RESERVED", "DAILY_LIMIT"), Set.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS)));
                assertEquals(0, accounts.view(second).path("remaining").intValue());
            } finally { workers.shutdownNow(); }
        }
    }

    /** Failed checks count against the canonical username across the entire ten-minute window.
     * @throws IOException fixture failure
     */
    @Test void throttle() throws IOException {
        try (AiAccounts accounts = open()) {
            for (int index = 0; index < 8; index++) denied("LOGIN_FAILED", new Attempt(accounts, credentials("ada", null)));
            Attempt signup = new Attempt(accounts, credentials("ADA", "blue"));
            clock.now = clock.now.plusMillis(599999);
            denied("RATE_LIMITED", signup);
            clock.now = clock.now.plusMillis(1);
            signup.execute();
        }
    }

    /** Duplicate cookies cannot select a session and logout revokes every holder of the same login.
     * @throws IOException fixture failure
     */
    @Test void sessionIdentity() throws IOException {
        try (AiAccounts accounts = open()) {
            String token = accounts.authenticate(credentials("Ada", "blue"), true);
            AiLogin second = accounts.issued(accounts.authenticate(credentials("ada", null), false));
            var request = new MockHttpServletRequest();
            Cookie cookie = new Cookie("__Host-allow-ai", token);
            request.setCookies(cookie, cookie);
            denied("FORBIDDEN", new Authorize(accounts, request));
            request.setCookies(cookie);
            accounts.authorize(request);
            AiLogin held = AiLogin.from(request);
            assertSame(accounts.issued(token), held);
            assertSame(held, accounts.logout(request));
            assertNull(accounts.lookup(request));
            denied("FORBIDDEN", held::reserve);
            second.reserve();
        }
    }

    /** Attempts to install one session from the browser cookies. */
    private record Authorize(AiAccounts accounts, MockHttpServletRequest request) implements Executable {
        /** Validates the request cookies. */
        public void execute() { accounts.authorize(request); }
    }

    /** The development cookie is limited to the local AI route and its name includes the workstation port.
     * @throws IOException fixture failure
     */
    @Test void localCookie() throws IOException {
        try (var accounts = new AiAccounts(config.toString(), ROOT, "FIXTURE", new AccessMode("LOCAL_WORKSPACES"), new AiGrants("", ROOT))) {
            String token = accounts.authenticate(credentials("Ada", "azure"), true);
            var request = new MockHttpServletRequest();
            request.setLocalPort(54123);
            String header = accounts.cookie(request, token);
            assertTrue(header.startsWith("allow-ai-local-54123="));
            assertTrue(header.contains("Path=/api/ai/v1;") && header.contains("HttpOnly") && header.contains("SameSite=Strict"));
            assertFalse(header.contains("Secure") || header.contains("Domain="));
            request.setCookies(new Cookie("allow-ai-local-54123", token));
            assertSame(accounts.issued(token), accounts.lookup(request));
            request.setLocalPort(54124);
            assertNull(accounts.lookup(request));
        }
    }

    /** Exercises the installation profile constructor with no actual provider. */
    private record Start(Path path, String provider, String access, AiGrants grants) implements Executable {
        /** Opens and closes the proposed profile.
         * @throws IOException invalid profile or storage
         */
        public void execute() throws IOException {
            try (var accounts = new AiAccounts(path.toString(), ROOT, provider, new AccessMode(access), grants)) {
                assertTrue(accounts.enabled());
            }
        }
    }

    /** Accounts are opt-in and incompatible with private launch authority, disabled AI or pass grants.
     * @throws IOException fixture failure
     */
    @Test void profiles() throws IOException {
        AiGrants empty = new AiGrants("", ROOT);
        try (var disabled = new AiAccounts("", ROOT, "OFF", new AccessMode("PRIVATE"), empty)) {
            assertFalse(disabled.enabled());
            assertEquals("{\"enabled\":false}", disabled.view(null).toString());
        }
        assertThrows(IOException.class, new Start(config, "FIXTURE", "PRIVATE", empty));
        assertThrows(IOException.class, new Start(config, "OFF", "ANONYMOUS", empty));
        AiGrants passes = new AiGrants(temporary.toString(), ROOT);
        assertThrows(IOException.class, new Start(config, "FIXTURE", "ANONYMOUS", passes));
        new Start(config, "FIXTURE", "ANONYMOUS", empty).execute();
    }

    /** Private storage checks prevent linked, permissive or damaged files from resetting account usage.
     * @throws IOException fixture failure
     */
    @Test void storageBoundaries() throws IOException {
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rw-r-----"));
        assertThrows(IOException.class, this::open);
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rw-------"));
        Path link = Files.createLink(temporary.resolve("alias"), config);
        assertThrows(IOException.class, this::open);
        Files.delete(link);
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwxr-x---"));
        assertThrows(IOException.class, this::open);
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        try (AiAccounts accounts = open()) {
            AiLogin login = accounts.issued(accounts.authenticate(credentials("ada", "blue"), true));
            login.reserve();
            Path record = directory.resolve(Hashes.text("ada") + ".json");
            Path saved = Files.move(record, temporary.resolve("saved"));
            Files.createSymbolicLink(record, saved);
            denied("UNAVAILABLE", login::reserve);
            Files.delete(record);
            Files.move(saved, record);
            denied("DAILY_LIMIT", login::reserve);
            Files.writeString(record, "{}");
            denied("UNAVAILABLE", login::reserve);
        }
    }
}
