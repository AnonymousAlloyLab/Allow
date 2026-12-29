package dev.allow.backend;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;

/** Shared storage checks for external AI grants and accounts. */
final class AiPrivateFiles {
    /** Prevents construction of the path policy. */
    private AiPrivateFiles() {}

    /** Requires private owned storage beneath trusted nonlinked ancestors.
     * @param directory owner-only external storage
     * @throws IOException unsafe storage
     */
    static void protectedDirectory(Path directory) throws IOException {
        attributes(directory, true);
        for (Path item = directory.getParent(); item != null; item = item.getParent()) {
            var a = Files.readAttributes(item, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            long uid = ((Number) Files.getAttribute(item, "unix:uid", LinkOption.NOFOLLOW_LINKS)).longValue();
            int mode = ((Number) Files.getAttribute(item, "unix:mode", LinkOption.NOFOLLOW_LINKS)).intValue();
            boolean stickyRoot = uid == 0 && (mode & 01000) != 0;
            if (!a.isDirectory() || (!a.owner().getName().equals(System.getProperty("user.name")) && uid != 0)
                    || ((mode & 0022) != 0 && !stickyRoot)) throw new IOException("Private AI storage directory rejected");
        }
    }

    /** Rejects linked, foreign or permissive marker and directory objects.
     * @param path inspected target
     * @param folder directory selection
     * @return verified attributes
     * @throws IOException unsafe target
     */
    static PosixFileAttributes attributes(Path path, boolean folder) throws IOException {
        var a = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (a.fileKey() == null || !a.owner().getName().equals(System.getProperty("user.name"))
                || (folder ? !a.isDirectory() : !a.isRegularFile())
                || !a.permissions().equals(PosixFilePermissions.fromString(folder ? "rwx------" : "rw-------"))) {
            throw new IOException("Private AI storage rejected");
        }
        return a;
    }
}
