package com.scb.dshhub.service.dshaudit;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.util.concurrent.UncheckedExecutionException;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.zip.ZipFile;

/** Share immutable ZIPs, keeping evicted files alive until the last response closes. */
final class ArchiveDiskCache {
    private final Semaphore downloads = new Semaphore(2);
    private final Cache<String, Archive> cache = CacheBuilder.newBuilder()
            .maximumWeight(2048)
            .weigher((String key, Archive archive) -> archive.weight)
            .expireAfterAccess(DshArchiveReader.CACHE_TTL)
            .<String, Archive>removalListener(event -> event.getValue().release())
            .build();

    Archive acquire(String key, ObjectStorageService storage) throws IOException {
        try {
            while (true) {
                Archive archive = cache.get(key, () -> load(key, storage));
                if (archive.retain()) return archive;
            }
        } catch (ExecutionException | UncheckedExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            throw new IOException(e.getCause());
        }
    }

    private Archive load(String key, ObjectStorageService storage) throws IOException {
        if (!downloads.tryAcquire()) throw new IOException("Archive downloads busy");
        Path path = null;
        try (var remote = storage.getObject(key)) {
            path = Files.createTempFile("dsh-audit-", ".zip");
            try (var out = Files.newOutputStream(path)) {
                byte[] buffer = new byte[65536];
                long total = 0;
                for (int n; (n = remote.read(buffer)) != -1;) {
                    total += n;
                    if (total > 2048L << 20) throw new IOException("Archive too large");
                    out.write(buffer, 0, n);
                }
            }
            Archive result = new Archive(path);
            path = null;
            return result;
        } finally {
            downloads.release();
            if (path != null) Files.deleteIfExists(path);
        }
    }

    void invalidate(String key) { cache.invalidate(key); }
    void cleanUp() { cache.cleanUp(); }
    void close() { cache.invalidateAll(); }

    static final class Archive {
        final ZipFile zip;
        final Path path;
        final int weight;
        private int refs = 1;

        Archive(Path path) throws IOException {
            this.path = path;
            // Charge at least 64 MiB so at most 32 central directories stay open.
            weight = (int) Math.max(64, (Files.size(path) + 1048575) >> 20);
            zip = new ZipFile(path.toFile());
        }

        synchronized boolean retain() {
            if (refs == 0) return false;
            refs++;
            return true;
        }

        synchronized void release() {
            if (--refs != 0) return;
            try {
                zip.close();
                Files.deleteIfExists(path);
            } catch (IOException e) {
                org.slf4j.LoggerFactory.getLogger(ArchiveDiskCache.class).warn("Archive cleanup failed", e);
            }
        }
    }
}
