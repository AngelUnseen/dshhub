package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import java.util.List;

/**
 * Git 仓库导出的对外形状：**判断能否取、把文件取出来**，就这两件事。
 *
 * <p>刻意只有两个方法：{@link #check(String)} 回答"仓库是否可达、默认分支是哪个 commit"，
 * {@link #export(String)} 在同一次检查之后把文件取出来。除这两个返回值以外，
 * 本包不外泄任何实现细节——不出现 {@code Path}、不出现临时目录、不出现 JGit/MINA sshd 类型，
 * 调用方拿不到"半成品"状态，也就不会有人在业务层再拼一遍 clone + walk。
 *
 * <p>实现方 {@link GitRepositoryExporter} 在 infra 内部自己完成 解析地址 → 预检 → 浅克隆到临时目录 →
 * 读出条目 → 清理，失败以 {@link GitErrors} 的本地化异常抛出（不是返回报告对象）。
 */
public interface GitRepositorySource {

    /**
     * 仓库可达性检查：ls-remote 级别，不克隆、不读文件。
     *
     * @param repositoryUrl 用户填写的原始地址（https / ssh / scp-like 均可）
     * @throws com.scb.dshhub.domain.shared.exception.LocalizedDomainException 地址不可解析、
     *         host 不在白名单、不可达、鉴权失败或仓库不存在
     */
    GitPreflightResult check(String repositoryUrl);

    /**
     * 导出仓库文件。
     *
     * @param repositoryUrl 用户填写的原始地址
     * @return 解析出的引用、规范化地址与文件清单（未归一化的原始条目）
     * @throws com.scb.dshhub.domain.shared.exception.LocalizedDomainException 同 {@link #check(String)}；
     *         以及导出期失败（clone 超时、含符号链接、含子模块、树超出上限）
     */
    Export export(String repositoryUrl);

    /**
     * 一次导出的结果。
     *
     * @param ref          默认分支与 HEAD commit
     * @param canonicalUrl 归一后的克隆地址（写进版本记录，不含凭据）
     * @param files        包内文件（原始条目名 + 字节，归一化由抽取器统一做）
     */
    record Export(GitResolvedRef ref, String canonicalUrl, List<PackageRawFile> files) {
    }
}
