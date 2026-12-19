package com.scb.dshhub.domain.shared.validation;

import java.util.ArrayList;
import java.util.List;

/**
 * 插件包内条目路径的归一化实现。
 *
 * <p>放在 shared 是因为它只依赖路径语义、与插件格式无关；技能包仍沿用
 * {@code SkillPackagePolicy} 自己的实现，未接入本类，以免改变已上线的技能包契约。
 *
 * <p>归一化的两件事必须一起做：
 * <ul>
 *   <li><b>容忍打包工具的写法差异</b>：Windows 解压/压缩工具会写出反斜杠分隔、
 *       {@code ./} 前缀、折叠的 {@code //} 与结尾斜杠。这些不是恶意，直接拒绝会让
 *       「文件夹右键压缩」这种最常见的上传方式整包失败。</li>
 *   <li><b>拒绝真正越界的路径</b>：绝对路径、盘符或 scheme、NUL 字符、{@code ..} 段。</li>
 * </ul>
 *
 * <p>失败通过 {@link UnsafePathException} 抛出：{@link Unsafe} 是给协议用的粗分类
 * （调用方据此映射成自己的错误码），{@code getMessage()} 是给人看的一句英文。
 * 归一化本身不产出错误码——错误码属于接口协议，不属于路径规则。
 */
public final class PackagePaths {

    /** 越界路径的粗分类，只用于调用方映射错误码，不直接回显。 */
    public enum Unsafe {
        /** 空路径或只剩分隔符。 */
        EMPTY,
        /** 含 NUL 字符。 */
        NUL_BYTE,
        /** 以 {@code /} 开头的绝对路径。 */
        ABSOLUTE,
        /** 盘符（{@code C:}）或带 scheme 的路径。 */
        DRIVE_OR_SCHEME,
        /** 含 {@code ..} 段，会逃出包根目录。 */
        TRAVERSAL
    }

    /** 归一化失败：既带分类也带人话，调用方按需取用。 */
    public static final class UnsafePathException extends IllegalArgumentException {

        private final Unsafe reason;
        private final String rawPath;

        UnsafePathException(Unsafe reason, String rawPath, String message) {
            super(message);
            this.reason = reason;
            this.rawPath = rawPath;
        }

        public Unsafe reason() {
            return reason;
        }

        public String rawPath() {
            return rawPath;
        }
    }

    private PackagePaths() {
    }

    /**
     * 把包内条目名归一化成包根相对的 POSIX 路径。
     *
     * @param rawPath 归档条目名或清单里声明的相对路径
     * @return 不含前导 {@code /}、不含 {@code .} / {@code ..} 段、无反斜杠、无结尾斜杠的路径
     * @throws UnsafePathException 路径为空或越界
     */
    public static String normalize(String rawPath) {
        if (rawPath == null) {
            throw new UnsafePathException(Unsafe.EMPTY, null, "Package entry path is missing");
        }
        if (rawPath.indexOf('\0') >= 0) {
            throw new UnsafePathException(Unsafe.NUL_BYTE, rawPath,
                    "Package entry path contains a NUL byte");
        }
        // 反斜杠先按分隔符处理：Windows 打包工具写出的路径不是攻击，是习惯。
        String path = rawPath.replace('\\', '/').strip();
        if (path.isEmpty()) {
            throw new UnsafePathException(Unsafe.EMPTY, rawPath, "Package entry path is empty");
        }
        if (path.startsWith("/")) {
            throw new UnsafePathException(Unsafe.ABSOLUTE, rawPath,
                    "Package entry path must be relative: " + rawPath);
        }
        if (path.indexOf(':') >= 0) {
            throw new UnsafePathException(Unsafe.DRIVE_OR_SCHEME, rawPath,
                    "Package entry path contains an invalid drive or scheme prefix: " + rawPath);
        }
        StringBuilder collapsed = new StringBuilder(path.length());
        boolean previousSlash = false;
        for (int index = 0; index < path.length(); index++) {
            char value = path.charAt(index);
            if (value == '/') {
                if (!previousSlash) {
                    collapsed.append(value);
                }
                previousSlash = true;
            } else {
                collapsed.append(value);
                previousSlash = false;
            }
        }
        String cleaned = collapsed.toString();
        List<String> segments = new ArrayList<>();
        for (String segment : cleaned.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..")) {
                throw new UnsafePathException(Unsafe.TRAVERSAL, rawPath,
                        "Package entry path escapes package root: " + rawPath);
            }
            segments.add(segment);
        }
        if (segments.isEmpty()) {
            throw new UnsafePathException(Unsafe.EMPTY, rawPath, "Package entry path is empty");
        }
        return String.join("/", segments);
    }
}
