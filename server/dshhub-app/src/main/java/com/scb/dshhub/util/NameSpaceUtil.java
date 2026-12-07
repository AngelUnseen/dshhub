package com.scb.dshhub.util;


/**
 * 命名空间工具类
 *
 * @author 彭敏轩
 * @date 2026/12/7
 */
public final class NameSpaceUtil {

    private NameSpaceUtil() {
    }

    /**
     * 规范化命名空间:去除命名空间前缀的 "@" 符号。
     * <p>
     * 规则说明:
     * <ul>
     *     <li>若 {@code namespace} 为 {@code null},直接返回 {@code null};</li>
     *     <li>若 {@code namespace} 以 "@" 开头,则去掉开头的 "@" 后返回剩余部分;</li>
     *     <li>否则原样返回 {@code namespace}。</li>
     * </ul>
     * 示例:{@code "@user" -> "user"},{@code "user" -> "user"},{@code null -> null}。
     *
     * @param namespace 待规范化的命名空间,允许为 {@code null}
     * @return 去除 "@" 前缀后的命名空间;入参为 {@code null} 时返回 {@code null}
     */
    public static String normalizeNamespace(String namespace) {
        if (namespace == null) {
            return null;
        }
        return namespace.startsWith("@") ? namespace.substring(1) : namespace;
    }

}
