package dev.allow.backend;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.allow.worker.Hashes;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/** Optional server-side AI account sessions, separate from workspace capabilities. */
@Component
final class AiAccounts implements AutoCloseable {
    private final AiAccountSettings settings;
    private final AiAccountStore store;
    private final Clock clock;
    private final boolean local;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, AiLogin> logins = new HashMap<>();
    private final ArrayDeque<Attempt> attempts = new ArrayDeque<>();

    /** Bounded throttle entries contain no password or answer. */
    private record Attempt(String username, long time) {}

    /** Enables accounts only as an explicit alternative to public pass redemption.
     * @param path private settings path
     * @param root application root
     * @param mode provider selection
     * @param access trusted workspace profile
     * @param grants alternative authorization method
     * @throws IOException unsafe settings or conflicting authority
     */
    @Autowired
    AiAccounts(@Value("${allow.ai.accounts-config:}") String path, @Value("${allow.corpus.root:}") String root,
               @Value("${allow.ai.mode:OFF}") String mode, AccessMode access, AiGrants grants) throws IOException {
        this(configure(path, root, mode, access, grants), Clock.systemUTC(), access.localWorkspaces());
    }

    /** Validates profile compatibility before opening login storage.
     * @param path private settings path
     * @param root application root
     * @param mode provider selection
     * @param access trusted profile
     * @param grants alternate authority
     * @return validated settings or null for the default disabled mode
     * @throws IOException invalid settings
     */
    private static AiAccountSettings configure(String path, String root, String mode, AccessMode access, AiGrants grants) throws IOException {
        if (path.isEmpty()) return null;
        if (!access.anonymous() || grants.enabled() || root.isBlank() || !java.util.Set.of("FIXTURE", "REMOTE_ASSISTED").contains(mode)) {
            throw new IOException("Incompatible AI account configuration");
        }
        try { return AiAccountSettings.load(Path.of(path), Path.of(root).toAbsolutePath().normalize()); }
        catch (IOException | RuntimeException invalid) { throw new IOException("Invalid AI account settings"); }
    }

    /** Opens a single-writer store with a testable UTC clock.
     * @param settings validated settings or null
     * @param clock UTC clock
     * @param local direct workstation mode
     * @throws IOException unavailable storage
     */
    AiAccounts(AiAccountSettings settings, Clock clock, boolean local) throws IOException {
        this.settings = settings;
        this.clock = clock;
        this.local = local;
        this.store = settings == null ? null : new AiAccountStore(settings);
    }

    /** Identifies an explicitly provisioned account installation.
     * @return true only when accounts are enabled
     */
    boolean enabled() { return settings != null; }

    /** Restricts the non-TLS development cookie to the explicit direct loopback profile.
     * @param request current trusted route
     * @return fixed deployment cookie name
     */
    private String name(HttpServletRequest request) {
        return local ? "allow-ai-local-" + request.getLocalPort() : "__Host-allow-ai";
    }

    /** Builds a host-only opaque cookie or expires the same cookie on logout.
     * @param request validated routing context
     * @param value secret token or empty for logout
     * @return Set-Cookie header
     */
    String cookie(HttpServletRequest request, String value) {
        return ResponseCookie.from(name(request), value).secure(!local).httpOnly(true).sameSite("Strict")
                .path(local ? "/api/ai/v1" : "/").maxAge(value.isEmpty() ? 0 : AiLogin.lifetime()).build().toString();
    }

    /** Reads a unique, well-formed session cookie without retaining its plaintext.
     * @param request current request
     * @return digest or null when absent
     * @throws AiFailure ambiguous credentials
     */
    private String digest(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        String digest = null;
        for (Cookie cookie : cookies) {
            if (!name(request).equals(cookie.getName())) continue;
            if (digest != null || !cookie.getValue().matches("[A-Za-z0-9_-]{43}")) throw new AiFailure("FORBIDDEN");
            digest = Hashes.text(cookie.getValue());
        }
        return digest;
    }

    /** Resolves a current login without prolonging it.
     * @param request current request
     * @return active identity or null
     */
    synchronized AiLogin lookup(HttpServletRequest request) {
        if (!enabled()) return null;
        AiLogin login = logins.get(digest(request));
        return login != null && login.live() ? login : null;
    }

    /** Installs validated account authority for the controller and final publication fence.
     * @param request workspace-authenticated request
     * @throws AiFailure missing or expired account
     */
    void authorize(HttpServletRequest request) {
        if (!enabled()) return;
        AiLogin login = lookup(request);
        if (login == null) throw new AiFailure("FORBIDDEN");
        request.setAttribute(AiLogin.class.getName(), login);
    }

    /** Bounds expensive credential checks across all workspaces without trusting forwarded client addresses.
     * @param username canonical normalized account name
     * @throws AiFailure too many recent attempts
     */
    private void throttle(String username) {
        long now = clock.millis();
        while (!attempts.isEmpty() && now - attempts.getFirst().time() >= 600000) attempts.removeFirst();
        int matches = 0;
        for (Attempt attempt : attempts) if (attempt.username().equals(username)) matches++;
        if (matches >= 8 || attempts.size() >= 30) throw new AiFailure("RATE_LIMITED");
        attempts.addLast(new Attempt(username, now));
    }

    /** Verifies strict credential input, creating an account only after a successful challenge.
     * @param data strict bounded JSON
     * @param register true for a new account
     * @return one-time cookie value
     * @throws IOException unavailable storage
     * @throws AiFailure invalid credentials or rate limit
     */
    synchronized String authenticate(JsonNode data, boolean register) throws IOException {
        if (register) DocumentJson.fields(data, "username", "password", "answer");
        else DocumentJson.fields(data, "username", "password");
        String username = data.path("username").textValue();
        String password = data.path("password").textValue();
        String answer = data.path("answer").textValue();
        if (username == null || !username.matches("[A-Za-z0-9][A-Za-z0-9._-]{2,31}") || password == null
                || password.codePointCount(0, password.length()) < 15 || password.codePointCount(0, password.length()) > 128
                || (register && (answer == null || answer.length() > 256))) throw new AiFailure("INVALID_REQUEST");
        username = username.toLowerCase(Locale.ROOT);
        throttle(username);
        var iterator = logins.values().iterator();
        while (iterator.hasNext()) if (!iterator.next().live()) iterator.remove();
        if (logins.size() >= 4096) throw new AiFailure("RATE_LIMITED");
        store.authenticate(username, password, answer, day());
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        logins.put(Hashes.text(token), new AiLogin(username, clock, this));
        return token;
    }

    /** Revokes only the presented login, including every job holding that identity.
     * @param request request bearing the prior cookie
     * @return retired identity, if any
     */
    synchronized AiLogin logout(HttpServletRequest request) {
        AiLogin login = logins.remove(digest(request));
        if (login != null) login.revoke();
        return login;
    }

    /** Provides the current UTC day for all account sessions.
     * @return epoch day
     */
    private long day() { return Math.floorDiv(clock.millis(), 86400000L); }

    /** Reserves one exact attempt while serializing against sign-out and other account claims.
     * @param login original job owner
     * @throws AiFailure no eligible session, unavailable storage or daily limit
     */
    synchronized void reserve(AiLogin login) {
        login.requireLive();
        try { store.remaining(login.username(), day(), true); }
        catch (IOException unavailable) { throw new AiFailure("UNAVAILABLE"); }
    }

    /** Exposes only public registration settings and the current account's usage.
     * @param login current server session or null
     * @return nonsecret account state
     * @throws IOException unavailable storage
     */
    synchronized ObjectNode view(AiLogin login) throws IOException {
        ObjectNode data = JsonNodeFactory.instance.objectNode().put("enabled", enabled());
        if (!enabled()) return data;
        data.put("question", settings.question()).put("dailyLimit", settings.dailyLimit());
        if (login == null || !login.live()) return data.putNull("username").putNull("expiresAt").put("remaining", 0);
        return data.put("username", login.username()).put("expiresAt", login.expiresAt())
                .put("remaining", store.remaining(login.username(), day(), false));
    }

    /** Returns a just-issued session for its nonsecret success receipt.
     * @param token server-created cookie
     * @return corresponding live session
     */
    synchronized AiLogin issued(String token) { return logins.get(Hashes.text(token)); }

    /** Retires every volatile session and releases the persistent account store.
     * @throws IOException lock release failure
     */
    @PreDestroy
    @Override
    public synchronized void close() throws IOException {
        for (AiLogin login : logins.values()) login.revoke();
        logins.clear();
        if (store != null) store.close();
    }
}
