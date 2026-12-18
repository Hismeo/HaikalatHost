package com.haikalat.host.transform.scan;

import com.haikalat.host.transform.match.Signature;
import com.haikalat.host.transform.report.Report;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/** Scan jar entries without loading classes. An incomplete scan cannot certify any callback. */
public final class ModScan {
    private final Set<String> wanted = new HashSet<>();
    private final Set<String> found = new HashSet<>();
    private final Set<String> duplicates = new HashSet<>();
    private int remaining = 128 * 1024 * 1024;

    public Set<String> scan(Path mods, String allow) {
        for (String requested : allow.split(",")) {
            String name = requested.trim().replace('/', '.');
            if (Signature.eligible(name)) wanted.add(name);
        }
        if (wanted.isEmpty() || !Files.isDirectory(mods)) return Set.of();
        try (var paths = Files.list(mods)) {
            for (var path : paths.filter(p -> p.toString().endsWith(".jar") && Files.isRegularFile(p)).toList()) {
                try (var jar = new ZipFile(path.toFile())) {
                    var entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        var entry = entries.nextElement();
                        if (entry.getName().endsWith(".jar")) {
                            try (var stream = jar.getInputStream(entry)) { nested(stream, 1); }
                        } else accept(entry.getName());
                    }
                }
            }
        } catch (IOException | RuntimeException error) {
            Report.note("Incomplete jar scan, using synchronous GL: " + error);
            return Set.of();
        }
        found.removeAll(duplicates);
        for (String name : wanted) if (!found.contains(name)) Report.note("Missing or ambiguous: " + name);
        return Set.copyOf(found);
    }

    private void nested(InputStream stream, int depth) throws IOException {
        if (depth > 4) throw new IOException("Too many nested jars");
        byte[] bytes = stream.readNBytes(remaining + 1);
        remaining -= bytes.length;
        if (remaining < 0 || bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K')
            throw new IOException("Oversized or malformed nested jar");
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (entry.getName().endsWith(".jar")) nested(zip, depth + 1);
                else {
                    accept(entry.getName());
                    while (zip.skip(8192) > 0) {
                        remaining -= 8192;
                        if (remaining < 0) throw new IOException("Nested scan exceeded budget");
                    }
                }
            }
        }
    }

    private void accept(String entry) {
        if (!entry.endsWith(".class")) return;
        String name = entry.substring(0, entry.length() - 6).replace('/', '.');
        if (wanted.contains(name) && !found.add(name)) duplicates.add(name);
    }
}
