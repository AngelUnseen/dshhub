package com.scb.dshhub.domain.plugin.metadata;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 解析 {@code package.json}、执行结构校验并建模成 {@link PluginMetadata}。
 *
 * <p>与技能侧 {@code SkillMetadataParser} 同构：解析、校验、建模在一个类里完成，
 * 调用方拿到的记录必然已经通过校验。校验产生的错误码仍取自 T01 冻结集合
 * （{@code PluginMarketContract.SYNCHRONOUS_ERROR_CODES}），因此同步受理与异步物化
 * 两条路径看到的失败语义不变。
 *
 * <p>包名形态、精确 SemVer、{@code dsh.bundle} 声明是"清单合法性"的一部分，
 * 与键值抽取放在一起，避免调用方在两步之间漏掉一步。
 */
@Component
public class PluginMetadataParser {

    public static final String PACKAGE_JSON_MISSING = "PLUGIN_VALIDATION_PACKAGE_JSON_MISSING";
    public static final String PACKAGE_JSON_INVALID = "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID";
    public static final String BUNDLE_DECL_MISSING = "PLUGIN_VALIDATION_BUNDLE_DECL_MISSING";

    private static final Pattern EXACT_SEMVER = Pattern.compile(
            "^\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?$");
    private static final Pattern NPM_NAME = Pattern.compile(
            "^(?:@[a-z0-9][a-z0-9._-]*/)?[a-z0-9][a-z0-9._-]*$");

    private static final TypeReference<Map<String, Object>> PACKAGE_JSON_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 解析 {@code package.json} 字节并校验。
     *
     * @throws DomainBadRequestException 缺失 / 非法 / 未声明 {@code dsh.bundle}，错误码取自冻结集合
     */
    public PluginMetadata parse(byte[] raw) {
        if (raw == null || raw.length == 0) {
            throw new DomainBadRequestException(PACKAGE_JSON_MISSING);
        }
        Map<String, Object> values;
        try {
            values = objectMapper.readValue(new String(raw, StandardCharsets.UTF_8), PACKAGE_JSON_TYPE);
        } catch (IOException e) {
            throw new DomainBadRequestException(PACKAGE_JSON_INVALID);
        }
        if (values == null) {
            throw new DomainBadRequestException(PACKAGE_JSON_INVALID);
        }
        PluginMetadata metadata = parse(values);
        if (metadata.name() == null || !NPM_NAME.matcher(metadata.name()).matches()) {
            throw new DomainBadRequestException(PACKAGE_JSON_INVALID);
        }
        if (metadata.version() == null || !isExactSemver(metadata.version())) {
            throw new DomainBadRequestException(PACKAGE_JSON_INVALID);
        }
        if (!declaresBundle(values)) {
            throw new DomainBadRequestException(BUNDLE_DECL_MISSING);
        }
        return metadata;
    }

    /**
     * 纯映射：只抽键值，不做合法性判断。
     *
     * <p>供已经完成校验的调用方（以及需要构造非法样本的测试）使用。
     *
     * @param packageJson {@code package.json} 的根对象映射；{@code null} 视为空对象
     * @return 只含解析字段的元数据，覆盖值与 README 均由后续步骤补齐
     */
    public PluginMetadata parse(Map<String, Object> packageJson) {
        Map<String, Object> values = immutableCopy(packageJson);
        return new PluginMetadata(
                text(values, "name"),
                text(values, "description"),
                text(values, "version"),
                null,
                values);
    }

    /** 精确 SemVer（不接受 range、dist-tag、`^1.2.3`、`latest`）。 */
    public boolean isExactSemver(String version) {
        return version != null && EXACT_SEMVER.matcher(version).matches();
    }

    /** {@code dsh.bundle} 必须声明：字符串非空白、布尔为真、对象或数组任一形态都算声明。 */
    private boolean declaresBundle(Map<String, Object> values) {
        if (!(values.get("dsh") instanceof Map<?, ?> dsh)) {
            return false;
        }
        Object bundle = dsh.get("bundle");
        if (bundle == null) {
            return false;
        }
        if (bundle instanceof String text) {
            return !text.isBlank();
        }
        if (bundle instanceof Boolean flag) {
            return flag;
        }
        return bundle instanceof Map || bundle instanceof List;
    }

    /**
     * 保留插入顺序的不可变副本：{@code Map.copyOf} 会拒绝 {@code null} 值，
     * 而 {@code package.json} 里出现 {@code "repository": null} 完全合法。
     */
    private Map<String, Object> immutableCopy(Map<String, Object> packageJson) {
        if (packageJson == null || packageJson.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(packageJson));
    }

    private static String text(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (!(value instanceof String text) || text.strip().isEmpty()) {
            return null;
        }
        return text.strip();
    }
}
