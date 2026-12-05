package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.plugin.archive.AssembledTarball;
import com.scb.dshhub.domain.plugin.archive.PackageArchiveFile;
import com.scb.dshhub.domain.plugin.archive.PluginTarballAssembler;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * {@link PluginTarballAssembler} 的 tar.gz 适配器。
 *
 * <p>刻意做成极薄的转接层：真正的读取与确定性打包仍在 {@link TarGzPackageReader} 与
 * {@link NpmTarballNormalizer}（它们同时服务于提交受理、物化与审核浏览，改动面太大），
 * 这里只负责「infra 的 {@code PackageArchive} ↔ 领域的 {@code PackageArchiveFile}」翻译。
 *
 * <p>于是归档库的耦合点收敛成一句话：换格式只需要再写一个本接口的实现，
 * 领域层与重建链路一行都不用动。
 */
@Component
public class CommonsCompressTarballAssembler implements PluginTarballAssembler {

    private final TarGzPackageReader reader;
    private final NpmTarballNormalizer normalizer;

    public CommonsCompressTarballAssembler(TarGzPackageReader reader, NpmTarballNormalizer normalizer) {
        this.reader = reader;
        this.normalizer = normalizer;
    }

    @Override
    public List<PackageArchiveFile> unpack(InputStream tarball, ArchiveLimits limits) {
        PackageArchive archive = reader.read(tarball, limits);
        List<PackageArchiveFile> files = new ArrayList<>(archive.fileCount());
        for (PackageArchive.File file : archive.files()) {
            files.add(new PackageArchiveFile(file.path(), file.bytes()));
        }
        return List.copyOf(files);
    }

    @Override
    public AssembledTarball assemble(List<PackageArchiveFile> files) {
        List<PackageArchive.File> translated = new ArrayList<>(files.size());
        for (PackageArchiveFile file : files) {
            translated.add(new PackageArchive.File(file.path(), file.bytes()));
        }
        NpmTarballNormalizer.NormalizedTarball normalized = normalizer.normalize(new PackageArchive(translated));
        return new AssembledTarball(normalized.bytes(), normalized.sha512(),
                normalized.entryCount(), normalized.uncompressedBytes());
    }
}
