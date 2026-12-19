package com.scb.dshhub.domain.plugin.validation;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.domain.shared.validation.PackagePaths;
import com.scb.dshhub.domain.shared.validation.ValidationResult;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

/**
 * 插件包内容校验：ZIP 与 Git 共用同一套规则，预览、受理、物化三条路径共用同一份实现。
 *
 * <p>与技能侧 {@code SkillPackageValidator} 同构（同类规则、同层、同装配方式）：构造注入
 * 元数据解析器、返回 {@link ValidationResult}、<b>把所有独立问题一次算完再返回</b>，
 * 错误一律是面向人的英文短句（由调用方包进统一的 {@code error.plugin.publish.package.invalid}）。
 * 这里<b>不</b>产出错误码，也不把英文文案映射回错误码——错误码只属于接口协议，
 * 规则本身不参与协议判定。
 *
 * <p>DSH 专项检查（{@code dsh.bundle.patch}、补丁 YAML 结构、版本兼容性、入口文件）
 * 都放在这里，因为它们对「包能不能装上 DSH」是同一件事，分开写必然漂移。
 *
 * <p>解包层的红线（路径越界、符号链接、条目数与体积上限）不在这里：那些必须在读字节
 * 的过程中判定，见 {@code SafeTarballExtractor} 与 {@link PluginPublishProperties}。本类只看已经安全
 * 解开的文件清单，因此同一条规则不会被两处各写一遍。
 */
public class PluginPackageValidator {

    private static final String PACKAGE_JSON = "package.json";

    /** 解析器在「清单缺 {@code dsh.bundle} 声明」时用的消息码（只用于选短句，不回显）。 */
    private static final String BUNDLE_DECL_MISSING_CODE = "error.plugin.publish.bundle.notFound";

    /** 补丁条目允许的操作键；{@code disable} 不是 DSH 的写法，{@code disabled} 才是。 */
    private static final Set<String> PATCH_OPERATIONS =
            Set.of("insert", "override", "remove", "disabled");

    private static final Pattern PRERELEASE = Pattern.compile("[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*");

    private static final Pattern BUILD_METADATA = Pattern.compile("[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*");

    private static final int MAX_YAML_ALIASES = 20;
    private static final int MAX_YAML_NESTING_DEPTH = 30;
    private static final int MAX_YAML_CODE_POINTS = 1_000_000;

    private final PluginMetadataParser metadataParser;

    public PluginPackageValidator(PluginMetadataParser metadataParser) {
        this.metadataParser = metadataParser;
    }

    /**
     * 校验一个包：先算完与清单无关的结构问题，再解析清单，最后跑清单规则。
     *
     * <p>顺序照技能侧：条目级问题一次全部报出，不让作者改一个报一个。
     *
     * @param entries 已通过安全解包的包内文件清单
     */
    public ValidationResult validate(List<PackageEntry> entries) {
        return ValidationResult.of(inspect(entries, null).errors(), List.of());
    }

    /**
     * 校验一个包并顺带把清单交回调用方，不通过就 400。
     *
     * <p>预览只需要「这个包是什么」，让校验把解析好的元数据带回来，就不必为了拿六个字段
     * 再把 {@code package.json} 解析一遍。
     *
     * @return 校验通过的清单元数据
     * @throws DomainBadRequestException 包内容不合规
     */
    public PluginMetadata requireValid(List<PackageEntry> entries) {
        Inspection inspection = inspect(entries, null);
        if (!inspection.errors().isEmpty()) {
            throw invalid(inspection.errors());
        }
        return inspection.metadata();
    }

    /**
     * 同上，但可以显式跳过入口检查。
     *
     * <p>预览要用这一版：源码树里没有 {@code lib/index.js} 是<b>正常</b>的，它要靠服务端构建产出。
     * 预览若按产物口径拒掉，作者会在填完整个表单之后才发现「这个包不能预览」——
     * 而这个包本来是可以发的。
     *
     * @param checkEntry false 表示不因入口缺失而拒绝，其余规则（清单、敏感文件、大小）照常
     */
    public PluginMetadata requireValid(List<PackageEntry> entries, boolean checkEntry) {
        Inspection inspection = inspect(entries, null, checkEntry);
        if (!inspection.errors().isEmpty()) {
            throw invalid(inspection.errors());
        }
        return inspection.metadata();
    }

    /**
     * 一条入口声明：清单里写了什么、来自哪个字段、归一化后的路径、包内是否真的有这个文件。
     *
     * <p>{@code path} 为 {@code null} 表示声明本身不合法（绝对路径、{@code ..} 之类）；
     * {@code present} 只描述文件在不在，不表示这条声明是否该被拒——判定留给调用方：
     * 受理前要拒（源码包），构建后要拒（构建没产出入口），而「该不该构建」只看缺不缺。
     */
    public record EntryDeclaration(String value, String declaredBy, String path, boolean present) {
    }

    /**
     * 列出包里所有入口声明及其实存情况，供构建判定复用。
     *
     * <p>与 {@link #validateEntry} 同一份解析：判定与校验若各写一套，必然在
     * {@code exports["."].default} 这类细节上漂移，表现成「判定说要构建、校验说入口存在」。
     */
    public List<EntryDeclaration> entryDeclarations(List<PackageEntry> entries, PluginMetadata metadata) {
        PackageEntry manifest = findManifest(entries);
        String baseDirectory = manifest == null ? "" : PackageEntries.directoryOf(manifest);
        List<EntryDeclaration> declarations = new ArrayList<>();
        for (DeclaredEntry declared : declaredEntries(metadata.frontmatter())) {
            String path = normalizeDeclaredPath(declared.value());
            boolean present = path != null && findDeclared(entries, baseDirectory, path).isPresent();
            declarations.add(new EntryDeclaration(declared.value(), declared.declaredBy(), path, present));
        }
        return declarations;
    }

    /**
     * 把解析器的失败翻成一句**英文人话**。
     *
     * <p>这句话会被包进 {@code error.plugin.publish.package.invalid} 的 {@code {0}} 直接
     * 回显给用户，所以只用异常的**参数**或本方法给出的短句，绝不拼 {@code messageCode}——
     * 那是内部键，拼进去等于把 {@code error.plugin.publish.bundle.notFound} 这类标识符
     * 摊到界面上。
     *
     * <p>{@code bundle.notFound} 单独给一句：它和「JSON 语法错」是两种不同的拒绝，
     * 塌成同一句会让作者以为是自己格式写坏了，而真正的原因是包根本不是 DSH 插件。
     */
    private static String manifestFailure(LocalizedDomainException invalid) {
        Object[] args = invalid.messageArgs();
        if (args.length > 0) {
            return "Invalid package.json: " + args[0];
        }
        if (BUNDLE_DECL_MISSING_CODE.equals(invalid.messageCode())) {
            return "package.json does not declare dsh.bundle, so DSH will not load it";
        }
        return "Invalid package.json";
    }

    /**
     * 校验一个包，复用调用方已经解析好的元数据。
     *
     * <p>受理与物化两条路径在取到包时就解析过一次 {@code package.json}，这里不再重复解析：
     * 同一份字节解析两次不仅浪费，还会让「校验用的清单」与「落库的清单」有机会不是同一个。
     */
    public ValidationResult validate(List<PackageEntry> entries, PluginMetadata metadata) {
        return ValidationResult.of(inspect(entries, metadata).errors(), List.of());
    }

    /**
     * 同上，但可以显式跳过入口检查。
     *
     * <p>只给「判定为要构建」的受理路径用：源码树本来就缺入口，此时按入口拒会把
     * 「该构建」误判成「包不合规」。构建成功后必须用默认路径（含入口检查）再校一次，
     * 否则「构建配错、产物仍缺入口」的包会一路走到扫描才失败。
     */
    public ValidationResult validate(List<PackageEntry> entries, PluginMetadata metadata, boolean checkEntry) {
        return ValidationResult.of(inspect(entries, metadata, checkEntry).errors(), List.of());
    }

    /**
     * 校验不通过即 400，错误摘要与预览接口同一句文案。
     *
     * @throws DomainBadRequestException 包内容不合规
     */
    public void requireValid(List<PackageEntry> entries, PluginMetadata metadata) {
        List<String> errors = inspect(entries, metadata).errors();
        if (!errors.isEmpty()) {
            throw invalid(errors);
        }
    }

    /**
     * 同上，可跳过入口检查。语义与 {@link #validate(List, PluginMetadata, boolean)} 相同：
     * 只在受理源码树时跳过，构建后必须走带入口检查的路径。
     */
    public void requireValid(List<PackageEntry> entries, PluginMetadata metadata, boolean checkEntry) {
        List<String> errors = inspect(entries, metadata, checkEntry).errors();
        if (!errors.isEmpty()) {
            throw invalid(errors);
        }
    }

    /** 一次巡检的结果：错误清单、清单文件本身、解析出的元数据（解析失败时为 {@code null}）。 */
    private record Inspection(List<String> errors, PackageEntry manifest, PluginMetadata metadata) {
    }

    /**
     * 唯一的校验流程：结构问题 → 清单解析 → 清单规则。三条路径都从这里走。
     *
     * @param metadata 调用方已解析好的元数据；{@code null} 表示由本方法解析清单
     */
    private Inspection inspect(List<PackageEntry> entries, PluginMetadata metadata) {
        return inspect(entries, metadata, true);
    }

    /**
     * 唯一的校验流程：结构问题 → 清单解析 → 清单规则。三条路径都从这里走。
     *
     * @param metadata   调用方已解析好的元数据；{@code null} 表示由本方法解析清单
     * @param checkEntry 是否执行入口文件检查；受理源码树时跳过，其余一律检查
     */
    private Inspection inspect(List<PackageEntry> entries, PluginMetadata metadata, boolean checkEntry) {
        List<String> errors = new ArrayList<>();
        PackageEntry manifest = findManifest(entries);
        validateEntries(entries, manifest, errors);
        PluginMetadata resolved = metadata;
        if (resolved == null) {
            if (manifest == null) {
                errors.add("Missing required file: package.json at root");
                return new Inspection(errors, null, null);
            }
            try {
                resolved = metadataParser.parse(manifest.content());
            } catch (LocalizedDomainException invalid) {
                errors.add(manifestFailure(invalid));
                return new Inspection(errors, manifest, null);
            }
        }
        validateManifestRules(entries, resolved, manifest, errors, checkEntry);
        return new Inspection(errors, manifest, resolved);
    }

    private static DomainBadRequestException invalid(List<String> errors) {
        return new DomainBadRequestException("error.plugin.publish.package.invalid",
                String.join(", ", errors));
    }

    /**
     * 与清单无关的结构问题。
     *
     * <p>两类都在技能侧同类里出现，且都能让 npm 装不上而不是「装上了跑不起来」，所以算错误：
     * <ul>
     *   <li>同一路径既是文件又是目录（{@code a} 与 {@code a/b} 同时存在）——解包时按顺序覆盖，
     *       不同平台结果不同。</li>
     *   <li>清单文件名不是精确的 {@code package.json}——包在大小写不敏感的文件系统上能读，
     *       装到 Linux 上就找不到。</li>
     * </ul>
     */
    private void validateEntries(List<PackageEntry> entries, PackageEntry manifest, List<String> errors) {
        Set<String> paths = new HashSet<>();
        for (PackageEntry entry : entries) {
            paths.add(entry.path());
        }
        for (PackageEntry entry : entries) {
            int slash = entry.path().indexOf('/');
            while (slash > 0) {
                if (paths.contains(entry.path().substring(0, slash))) {
                    errors.add("Package entry file/directory conflict: " + entry.path());
                    break;
                }
                slash = entry.path().indexOf('/', slash + 1);
            }
        }
        if (manifest != null && !PACKAGE_JSON.equals(fileNameOf(manifest.path()))) {
            errors.add("package.json must be spelled exactly 'package.json': " + manifest.path());
        }
    }

    /** 清单规则：补丁、版本兼容性、入口文件。三者互相独立，全部算完再返回。 */
    private void validateManifestRules(List<PackageEntry> entries, PluginMetadata metadata,
                                       PackageEntry manifest, List<String> errors, boolean checkEntry) {
        String baseDirectory = manifest == null ? "" : PackageEntries.directoryOf(manifest);
        validateBundlePatch(entries, metadata, baseDirectory, errors);
        validateEngines(metadata, errors);
        if (checkEntry) {
            validateEntry(entries, metadata, baseDirectory, errors);
        }
    }

    /** {@code dsh.bundle.patch}：声明一个路径或一串有序路径，且声明的文件必须真实存在。 */
    private void validateBundlePatch(List<PackageEntry> entries, PluginMetadata metadata,
                                     String baseDirectory, List<String> errors) {
        Object dsh = metadata.frontmatter().get("dsh");
        Object bundle = dsh instanceof Map<?, ?> map ? map.get("bundle") : null;
        Object patch = bundle instanceof Map<?, ?> map ? map.get("patch") : null;
        List<String> declared = new ArrayList<>();
        if (patch instanceof String path) {
            declared.add(path);
        } else if (patch instanceof List<?> list && !list.isEmpty()) {
            for (Object value : list) {
                if (value instanceof String path) {
                    declared.add(path);
                } else {
                    errors.add("dsh.bundle.patch must contain only file paths");
                }
            }
        } else {
            errors.add("dsh.bundle.patch must name a patch file or a nonempty list of files");
            return;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : declared) {
            String path = normalizeDeclaredPath(raw);
            if (path == null) {
                errors.add("Invalid bundle patch path: " + raw);
                continue;
            }
            if (!seen.add(path)) {
                // 同一文件声明两次不是致命错误，但会让"有序加载"变成一句空话，值得拒绝。
                errors.add("Duplicate bundle patch file: " + path);
                continue;
            }
            PackageEntry file = findDeclared(entries, baseDirectory, path).orElse(null);
            if (file == null) {
                errors.add("Missing bundle patch file: " + raw);
                continue;
            }
            validatePatchOperations(file.path(), file.content(), entries, errors);
        }
    }

    /**
     * 补丁文件的实际操作结构：顶层是有序操作列表，每个条目恰好一个操作键。
     *
     * <p>只沿「操作 → 被插入的模块」这条固定深度的路径走，不递归遍历 {@code config}：
     * 配置里出现同名 {@code name} 字段是完全正常的，把整棵树当成引用图会误杀普通配置。
     * 需要遍历序列/映射的地方都带 visited 集，YAML 自引用别名不会让执行栈失控。
     */
    private void validatePatchOperations(String path, byte[] content, List<PackageEntry> entries,
                                         List<String> errors) {
        Node root;
        try {
            root = composeYaml(content);
        } catch (RuntimeException invalid) {
            errors.add("Invalid bundle patch YAML: " + path);
            return;
        }
        if (!(root instanceof SequenceNode sequence) || sequence.getValue().isEmpty()) {
            errors.add("Bundle patch must be a nonempty YAML list: " + path);
            return;
        }
        int index = 0;
        for (Node item : sequence.getValue()) {
            index++;
            if (!(item instanceof MappingNode mapping) || mapping.getValue().size() != 1) {
                errors.add("Bundle patch entry " + index + " must contain exactly one operation: " + path);
                continue;
            }
            NodeTuple operation = mapping.getValue().get(0);
            String name = scalarText(operation.getKeyNode());
            if (name == null || !PATCH_OPERATIONS.contains(name)) {
                errors.add("Unsupported bundle patch operation '" + name + "': " + path);
                continue;
            }
            switch (name) {
                case "insert" -> validateInsertEntry(index, operation.getValueNode(), path, entries, errors);
                case "override" -> validateIdentifiedEntry(index, operation.getValueNode(), name, path, errors);
                default -> validateIdentifiers(index, operation.getValueNode(), name, path, errors);
            }
        }
    }

    /** {@code insert}：非空模块列表，每项都要有 {@code id} 与 {@code name}。 */
    private void validateInsertEntry(int index, Node value, String path, List<PackageEntry> entries,
                                     List<String> errors) {
        if (!(value instanceof SequenceNode modules) || modules.getValue().isEmpty()) {
            errors.add("Bundle patch entry " + index + " (insert) must be a nonempty module list: " + path);
            return;
        }
        int position = 0;
        for (Node module : modules.getValue()) {
            position++;
            if (!(module instanceof MappingNode mapping)) {
                errors.add("Bundle patch insert item " + position + " must be a mapping: " + path);
                continue;
            }
            String id = mappingText(mapping, "id");
            if (id == null || id.isBlank()) {
                errors.add("Bundle patch insert item " + position + " is missing id: " + path);
            }
            String name = mappingText(mapping, "name");
            if (name == null || name.isBlank()) {
                errors.add("Bundle patch insert item " + position + " is missing name: " + path);
                continue;
            }
            // 只有以 ./ 或 ../ 开头的模块名是包内文件引用；裸包名由 loader 从 node_modules 解析。
            if (isLocalReference(name)) {
                requireLocalFile(name, path, entries, errors);
            }
        }
    }

    /** {@code override}：定位一个已存在的条目（{@code id}），可带 {@code config}。 */
    private void validateIdentifiedEntry(int index, Node value, String operation, String path,
                                         List<String> errors) {
        boolean identified = switch (value) {
            case MappingNode mapping -> mappingText(mapping, "id") != null;
            case SequenceNode sequence -> sequence.getValue().stream()
                    .allMatch(item -> item instanceof MappingNode mapping && mappingText(mapping, "id") != null);
            default -> false;
        };
        if (!identified) {
            errors.add("Bundle patch entry " + index + " (" + operation + ") must identify a module by id: "
                    + path);
        }
    }

    /** {@code remove} / {@code disabled}：条目 id，或一组条目 id。 */
    private void validateIdentifiers(int index, Node value, String operation, String path,
                                     List<String> errors) {
        if (value instanceof ScalarNode scalar && !scalar.getValue().isBlank()) {
            return;
        }
        if (!(value instanceof SequenceNode sequence) || sequence.getValue().isEmpty()) {
            errors.add("Bundle patch entry " + index + " (" + operation + ") must be an id or a list of ids: "
                    + path);
            return;
        }
        // 自引用别名（`- &a [*a]`）不会让这里失控：visited 保证每个节点只被看一次。
        Set<Node> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Node item : sequence.getValue()) {
            if (!visited.add(item)) {
                continue;
            }
            if (!(item instanceof ScalarNode scalar) || scalar.getValue().isBlank()) {
                errors.add("Bundle patch entry " + index + " (" + operation + ") must contain only ids: "
                        + path);
                return;
            }
        }
    }

    /** DSH 版本兼容性：{@code engines.dsh} 优先，未声明时看与 DSH 相关的 peerDependencies。 */
    private void validateEngines(PluginMetadata metadata, List<String> errors) {
        String engines = metadata.enginesDsh();
        if (engines != null) {
            if (!validRange(engines)) {
                errors.add("Invalid engines.dsh SemVer range: " + engines);
            }
            return;
        }
        Object peers = metadata.frontmatter().get("peerDependencies");
        if (!(peers instanceof Map<?, ?> dependencies)) {
            return;
        }
        for (Map.Entry<?, ?> peer : dependencies.entrySet()) {
            if (!(peer.getKey() instanceof String name) || !isDshPeer(name)) {
                continue;
            }
            if (!(peer.getValue() instanceof String range) || !validRange(range)) {
                errors.add("Invalid DSH peer dependency SemVer range: " + name);
            }
        }
    }

    /** 一条「清单声明的入口」：给人看的来源标签 + 原始声明值。 */
    private record DeclaredEntry(String declaredBy, String value) {
    }

    /**
     * 入口文件：清单声明的入口必须落在包里。
     *
     * <p>三类声明都要查：{@code exports["."]}（含 {@code default} 条件）——Node 解析根子路径
     * 时优先看它，扫描器的主入口检查也走这条链；{@code main}——没有 {@code exports} 时的传统入口；
     * {@code dsh.main}——DSH 自己的清单字段。
     *
     * <p>真正要拦的场景是「把源码树当包传上来」：{@code exports} 指着 {@code ./lib/index.js}，
     * 而包里只有 {@code src/}。受理放过、扫描才发现，用户得等一个恢复窗口才知道原因，
     * 所以必须在受理就拒绝，并在错误里直接写出「先构建、传构建产物」。
     */
    private void validateEntry(List<PackageEntry> entries, PluginMetadata metadata,
                               String baseDirectory, List<String> errors) {
        Set<String> reported = new HashSet<>();
        for (DeclaredEntry declared : declaredEntries(metadata.frontmatter())) {
            String path = normalizeDeclaredPath(declared.value());
            if (path == null) {
                errors.add("Invalid declared plugin entry: " + declared.value()
                        + " (declared by " + declared.declaredBy() + ")");
                continue;
            }
            // 同一个文件被 exports 与 main 同时声明是常态，缺一次就够作者改的。
            if (!reported.add(path)) {
                continue;
            }
            if (findDeclared(entries, baseDirectory, path).isEmpty()) {
                errors.add("Missing declared plugin entry: " + declared.value()
                        + " (declared by " + declared.declaredBy()
                        + "); build the package before publishing and upload the built output");
            }
        }
    }

    /**
     * 收集清单里的入口声明。
     *
     * <p>{@code exports} 只认根子路径 {@code "."}：{@code ./client}、{@code ./types} 这类
     * 子路径是给打包器和类型解析用的，缺了不影响 DSH 加载，不该拿来拒包。
     * 条件分支同理，只认运行时的 {@code default}，不猜 {@code import} / {@code require} / {@code browser}。
     */
    private static List<DeclaredEntry> declaredEntries(Map<String, Object> packageJson) {
        List<DeclaredEntry> declared = new ArrayList<>();
        addExportEntry(declared, packageJson.get("exports"));
        addTextEntry(declared, "main", packageJson.get("main"));
        Object dsh = packageJson.get("dsh");
        if (dsh instanceof Map<?, ?> map) {
            addTextEntry(declared, "dsh.main", map.get("main"));
        }
        return declared;
    }

    private static void addExportEntry(List<DeclaredEntry> declared, Object exports) {
        if (exports instanceof String path) {
            addTextEntry(declared, "exports", path);
            return;
        }
        if (!(exports instanceof Map<?, ?> map)) {
            return;
        }
        Object root = map.get(".");
        if (root instanceof String path) {
            addTextEntry(declared, "exports[\".\"]", path);
            return;
        }
        if (root instanceof Map<?, ?> conditions) {
            addTextEntry(declared, "exports[\".\"].default", conditions.get("default"));
        }
    }

    private static void addTextEntry(List<DeclaredEntry> declared, String label, Object value) {
        if (value instanceof String text && !text.isBlank()) {
            declared.add(new DeclaredEntry(label, text));
        }
    }

    /**
     * 按「清单所在目录 → 包根」两级查找声明路径。
     *
     * <p>两级是必要的：清单里的路径按 npm 约定相对清单自身所在目录，而历史包里有把路径
     * 写成相对归档根的。先按清单目录找，找不到再按包根找，两种写法都不会被误判成缺失。
     */
    private static Optional<PackageEntry> findDeclared(List<PackageEntry> entries, String baseDirectory,
                                                       String path) {
        if (!baseDirectory.isEmpty()) {
            Optional<PackageEntry> scoped = PackageEntries.find(entries, baseDirectory + path);
            if (scoped.isPresent()) {
                return scoped;
            }
        }
        return PackageEntries.find(entries, path);
    }

    private static String fileNameOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    /**
     * 定位清单：先按约定找 {@code package.json}（允许一层顶层目录），再兜底找只差大小写的写法。
     *
     * <p>兜底只认包根那一个：包根只有 {@code Package.json} 时，如果直接回
     * 「Missing required file」，作者会以为自己忘了放清单，而真正的问题是大小写。
     * 子目录里的 {@code dist/package.json} 是子包清单，不能拿来顶替包根清单。
     */
    private static PackageEntry findManifest(List<PackageEntry> entries) {
        Optional<PackageEntry> exact = PackageEntries.findRootFile(entries, PACKAGE_JSON);
        if (exact.isPresent()) {
            return exact.get();
        }
        for (PackageEntry entry : entries) {
            if (entry.path().indexOf('/') < 0 && PACKAGE_JSON.equalsIgnoreCase(entry.path())) {
                return entry;
            }
        }
        return null;
    }

    /**
     * 补丁文本 → 节点树，<b>不</b>构造任何对象。
     *
     * <p>标签全部放行：cordis 补丁里会出现 {@code bundledSkillDir: !!js ...} 这类表达式标签，
     * 具体写法由宿主运行时定义，这里列不全也没必要列全——列不全的后果是把合法包判成
     * {@code Invalid bundle patch YAML}，作者照着报错也改不动。
     *
     * <p>放行是安全的，因为本类只 {@code compose} 不 {@code load}：标签只挂在节点上参与
     * 「操作 → 模块」的结构判定，不会触发任何构造器。真正防止解析期失控的是下面这几个上限。
     */
    private static Node composeYaml(byte[] content) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(MAX_YAML_ALIASES);
        options.setNestingDepthLimit(MAX_YAML_NESTING_DEPTH);
        options.setCodePointLimit(MAX_YAML_CODE_POINTS);
        options.setTagInspector(tag -> true);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        return yaml.compose(new StringReader(new String(content, StandardCharsets.UTF_8)));
    }

    private static String mappingText(MappingNode mapping, String key) {
        for (NodeTuple tuple : mapping.getValue()) {
            if (key.equals(scalarText(tuple.getKeyNode()))) {
                return scalarText(tuple.getValueNode());
            }
        }
        return null;
    }

    private static String scalarText(Node node) {
        return node instanceof ScalarNode scalar ? scalar.getValue() : null;
    }

    /**
     * 归档内相对路径的归一化：与条目路径共用同一份规则。
     *
     * @return 归一化后的路径；空串、绝对路径、盘符、反斜杠或含 {@code ..} 段时返回 {@code null}
     */
    private static String normalizeDeclaredPath(String raw) {
        try {
            return PackagePaths.normalize(raw);
        } catch (PackagePaths.UnsafePathException unsafe) {
            return null;
        }
    }

    private static boolean isLocalReference(String name) {
        return name.startsWith("./") || name.startsWith("../");
    }

    private static void requireLocalFile(String reference, String patchPath, List<PackageEntry> entries,
                                         List<String> errors) {
        Path base = Path.of(patchPath).getParent();
        Path target = (base == null ? Path.of(reference) : base.resolve(reference)).normalize();
        String normalized = target.toString().replace('\\', '/');
        if (normalized.startsWith("..") || !normalized.matches("^[A-Za-z0-9._\\-/]+$")
                || PackageEntries.find(entries, normalized).isEmpty()) {
            errors.add("Missing local plugin module referenced by patch: " + reference);
        }
    }

    private static boolean isDshPeer(String name) {
        String normalized = name.toLowerCase(Locale.ROOT);
        return normalized.equals("@deepseek-ai/dsh") || normalized.startsWith("@deepseek-ai/dsh-");
    }

    /**
     * SemVer range 校验：{@code ||} 分隔的备选，每个备选是空格分隔的比较式或连字符区间。
     *
     * <p>不接受 dist-tag（{@code latest}）、不接受四段版本、不接受控制字符；
     * 范围串整体不超过 200 字符，避免把正则当成解析器拖垮。
     */
    static boolean validRange(String range) {
        if (range == null) {
            return false;
        }
        String trimmed = range.strip();
        if (trimmed.isEmpty() || trimmed.length() > 200
                || trimmed.chars().anyMatch(Character::isISOControl)) {
            return false;
        }
        for (String alternative : trimmed.split("\\|\\|", -1)) {
            if (!validAlternative(alternative.strip())) {
                return false;
            }
        }
        return true;
    }

    private static boolean validAlternative(String alternative) {
        if (alternative.isEmpty()) {
            return false;
        }
        String[] hyphen = alternative.split("\\s+-\\s+");
        if (hyphen.length == 2) {
            return validPartial(hyphen[0]) && validPartial(hyphen[1]);
        }
        if (hyphen.length > 2) {
            return false;
        }
        for (String comparator : alternative.split("\\s+")) {
            if (!validComparator(comparator)) {
                return false;
            }
        }
        return true;
    }

    private static boolean validComparator(String comparator) {
        String rest = comparator;
        for (String operator : List.of(">=", "<=", ">", "<", "=", "^", "~")) {
            if (rest.startsWith(operator)) {
                rest = rest.substring(operator.length());
                break;
            }
        }
        return validPartial(rest);
    }

    private static boolean validPartial(String raw) {
        if (raw == null) {
            return false;
        }
        String value = raw.strip();
        if (value.startsWith("v") || value.startsWith("V")) {
            value = value.substring(1);
        }
        if (value.isEmpty()) {
            return false;
        }
        if (value.equals("*") || value.equalsIgnoreCase("x")) {
            return true;
        }
        int build = value.indexOf('+');
        if (build >= 0) {
            if (!BUILD_METADATA.matcher(value.substring(build + 1)).matches()) {
                return false;
            }
            value = value.substring(0, build);
        }
        int prerelease = value.indexOf('-');
        if (prerelease >= 0) {
            if (!PRERELEASE.matcher(value.substring(prerelease + 1)).matches()) {
                return false;
            }
            value = value.substring(0, prerelease);
        }
        if (value.isEmpty()) {
            return false;
        }
        String[] segments = value.split("\\.", -1);
        if (segments.length > 3) {
            return false;
        }
        for (String segment : segments) {
            if (segment.equalsIgnoreCase("x") || segment.equals("*")) {
                continue;
            }
            if (!segment.matches("\\d{1,9}")) {
                return false;
            }
        }
        return true;
    }
}
