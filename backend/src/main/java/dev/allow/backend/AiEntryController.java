package dev.allow.backend;

import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Serves the isolated public workspace activation entry. */
@RestController
final class AiEntryController {
    /** Serves the entry document from the backend classpath.
     * @return non-cached activation page
     */
    @GetMapping(value = "/activate-ai", produces = "text/html")
    ResponseEntity<ClassPathResource> page() { return resource("index.html", MediaType.TEXT_HTML); }

    /** Serves the page's external script under an exact public route.
     * @return non-cached JavaScript
     */
    @GetMapping(value = "/activate-ai.js", produces = "text/javascript")
    ResponseEntity<ClassPathResource> script() {
        return resource("entry.js", MediaType.parseMediaType("text/javascript"));
    }

    /** Resolves only the two controller-owned classpath resources.
     * @param name fixed resource name
     * @param type fixed response media type
     * @return resource with a no-store policy
     */
    private ResponseEntity<ClassPathResource> resource(String name, MediaType type) {
        return ResponseEntity.ok().contentType(type).header("Cache-Control", "no-store")
                .body(new ClassPathResource("ai-entry/" + name));
    }
}
