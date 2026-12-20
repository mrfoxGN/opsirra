package com.opsirra.database.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.attribute.PosixFilePermission.*;

/** The mount and its parent are operator-owned and read-only to Core. */
public record Secrets(Path root) {
    public static boolean reference(String ref) {
        return ref != null && ref.matches("[A-Z][A-Z0-9_]{0,63}");
    }

    public Path file(String ref) throws IOException {
        if (!reference(ref) || !root.toRealPath().equals(root))
            throw new IOException("Invalid secret directory or reference");
        Path path = root.resolve(ref);
        var attributes = Files.readAttributes(path, PosixFileAttributes.class, NOFOLLOW_LINKS);
        var permissions = attributes.permissions();
        if (!attributes.isRegularFile() || permissions.contains(GROUP_WRITE) ||
                permissions.contains(OTHERS_WRITE) || permissions.contains(OTHERS_READ))
            throw new IOException("Invalid secret file");
        return path;
    }

    public String password(String ref) throws IOException {
        try (var stream = Files.newInputStream(file(ref), NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(1025);
            try {
                if (bytes.length > 1024) throw new IOException("Secret too large");
                var password = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes))
                        .toString().replaceFirst("\\r?\\n$", "");
                if (password.isBlank() || password.chars().anyMatch(Character::isISOControl))
                    throw new IOException("Invalid secret");
                return password;
            } finally {
                java.util.Arrays.fill(bytes, (byte) 0);
            }
        }
    }
}
