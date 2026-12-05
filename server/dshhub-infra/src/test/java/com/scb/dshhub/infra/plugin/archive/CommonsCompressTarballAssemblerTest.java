package com.scb.dshhub.infra.plugin.archive;

import static org.assertj.core.api.Assertions.assertThat;

import com.scb.dshhub.domain.plugin.archive.AssembledTarball;
import com.scb.dshhub.domain.plugin.archive.PackageArchiveFile;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 端口-适配器的两条契约：往返等价（{@code unpack(assemble(files)) == files}）与装配确定性
 * （顺序无关、重复调用同字节同摘要）。这两条不成立，重发的 sha512 就不可复现。
 */
class CommonsCompressTarballAssemblerTest {

    private final CommonsCompressTarballAssembler assembler = new CommonsCompressTarballAssembler(
            new TarGzPackageReader(), new NpmTarballNormalizer());
    private final ArchiveLimits limits = new ArchiveLimits(64, 1024L * 1024L, 512L * 1024L, 256, 10, 1024);

    @Test
    void roundTripsFilesThroughAssembleAndUnpack() {
        byte[] manifest = "{\"name\":\"demo\",\"version\":\"1.0.0\"}".getBytes(StandardCharsets.UTF_8);
        byte[] script = "export default 1;".getBytes(StandardCharsets.UTF_8);
        byte[] binary = {0, 1, 2, 3, (byte) 0xff};
        var files = List.of(
                new PackageArchiveFile("package.json", manifest),
                new PackageArchiveFile("lib/index.js", script),
                new PackageArchiveFile("assets/logo.wasm", binary));

        AssembledTarball assembled = assembler.assemble(files);
        List<PackageArchiveFile> unpacked = assembler.unpack(
                new ByteArrayInputStream(assembled.bytes()), limits);

        assertThat(unpacked).extracting(PackageArchiveFile::path)
                .containsExactly("assets/logo.wasm", "lib/index.js", "package.json");
        assertThat(unpacked).allSatisfy(file -> assertThat(file.bytes())
                .isEqualTo(files.stream()
                        .filter(origin -> origin.path().equals(file.path()))
                        .findFirst()
                        .orElseThrow()
                        .bytes()));
        assertThat(assembled.entryCount()).isEqualTo(3);
        assertThat(assembled.uncompressedBytes()).isEqualTo(manifest.length + script.length + binary.length);
    }

    @Test
    void producesIdenticalBytesRegardlessOfInputOrder() {
        var forward = List.of(
                new PackageArchiveFile("a.txt", "a".getBytes(StandardCharsets.UTF_8)),
                new PackageArchiveFile("b.txt", "b".getBytes(StandardCharsets.UTF_8)));
        var backward = List.of(forward.get(1), forward.get(0));

        AssembledTarball first = assembler.assemble(forward);
        AssembledTarball second = assembler.assemble(backward);

        assertThat(first.bytes()).isEqualTo(second.bytes());
        assertThat(first.sha512()).isEqualTo(second.sha512());
        assertThat(first.sha512()).matches("[0-9a-f]{128}");
    }

    @Test
    void isRepeatableAcrossCalls() {
        var files = List.of(new PackageArchiveFile("package.json",
                "{\"version\":\"1.0.0\"}".getBytes(StandardCharsets.UTF_8)));

        assertThat(assembler.assemble(files).sha512()).isEqualTo(assembler.assemble(files).sha512());
    }
}
