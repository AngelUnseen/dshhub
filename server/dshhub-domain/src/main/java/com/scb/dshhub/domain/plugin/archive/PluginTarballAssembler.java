package com.scb.dshhub.domain.plugin.archive;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import java.io.InputStream;
import java.util.List;

/**
 * 插件制品解包 / 装配端口（design §11 的端口-适配器边界）。
 *
 * <p>为什么需要这一层：tar.gz 的读写依赖 {@code org.apache.commons.compress}，而
 * {@code dshhub-infra/pom.xml} 明确规定该依赖 <b>must never leak into the domain API</b>。
 * 但「以已发布版本为模板改写版本号再装配」这条重建链路本身是纯领域规则（照抄技能侧
 * {@code SkillPublishService.rebuildEntriesForRerelease} 的同构能力），不该被归档库的
 * 选型绑在应用层。因此领域只声明「解包成文件清单 / 把文件清单装配成制品」两件事，
 * 具体归档格式由 infra 适配器决定。
 *
 * <p>契约约束（实现方必须满足，否则重建的可复现性失效）：
 * <ul>
 *   <li>{@link #assemble} 必须<b>确定性</b>：同一批文件（路径与字节都相同）无论调用多少次、
 *       在哪个进程，产出的字节与 {@code sha512} 必须完全一致；</li>
 *   <li>{@link #unpack} 的路径规范化、大小上限、符号链接与路径穿越拒绝口径由实现负责，
 *       越界一律整包拒绝（不跳过继续）；</li>
 *   <li>两个方向必须互为逆运算：{@code unpack(assemble(files))} 的文件清单与 {@code files} 等价。</li>
 * </ul>
 */
public interface PluginTarballAssembler {

    /**
     * 解包为文件清单（已通过安全校验）。
     *
     * @throws LocalizedDomainException 包不可解析、越界、超限
     */
    List<PackageArchiveFile> unpack(InputStream tarball, ArchiveLimits limits);

    /**
     * 把文件清单装配成可分发制品，并给出与字节同源的 {@code sha512}。
     */
    AssembledTarball assemble(List<PackageArchiveFile> files);
}
