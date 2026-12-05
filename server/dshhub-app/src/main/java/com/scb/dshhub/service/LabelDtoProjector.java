package com.scb.dshhub.service;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionService;
import com.scb.dshhub.domain.label.LabelTranslation;
import com.scb.dshhub.dto.LabelDto;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 标签关联 → {@link LabelDto} 的**唯一**投影实现。
 *
 * <p>为什么抽出来：技能、套件、插件三条标签链路都需要"按 labelId 批量取定义与翻译、
 * 本地化 displayName、按固定口径排序"这段逻辑。此前技能侧写在应用服务里、插件侧写在
 * {@code PluginLabelQueryRepository} 里、套件侧又是另一份，三份实现只要有一份漏掉
 * "定义缺失就丢弃"或"空列表短路"，表现就是某个页面的标签比另一个页面少一条。
 *
 * <p>排序口径由调用方传入，因为三种资源的历史口径确实不同，且**不能**在一次改动里统一：
 * <ul>
 *   <li>{@link #CATALOG_ORDER}：标签目录自身的展示顺序，插件详情、插件标签接口与市场列表共用；</li>
 *   <li>{@link #TYPE_SLUG_ORDER}：技能 / 套件标签接口沿用的历史口径。</li>
 * </ul>
 */
@Service
public class LabelDtoProjector {

    /** 目录口径：{@code sort_order, id}。同一插件的详情与本接口必须同序，故共用此常量。 */
    public static final Comparator<LabelDefinition> CATALOG_ORDER =
            Comparator.comparingInt(LabelDefinition::getSortOrder).thenComparing(LabelDefinition::getId);

    /** 技能侧口径：type 名称 + slug（先 RECOMMENDED 后 PRIVILEGED，与字典序一致）。 */
    public static final Comparator<LabelDefinition> TYPE_SLUG_ORDER =
            Comparator.comparing((LabelDefinition definition) -> definition.getType().name())
                    .thenComparing(LabelDefinition::getSlug);

    private final LabelDefinitionService labelDefinitionService;
    private final LabelLocalizationService labelLocalizationService;

    public LabelDtoProjector(LabelDefinitionService labelDefinitionService,
                             LabelLocalizationService labelLocalizationService) {
        this.labelDefinitionService = labelDefinitionService;
        this.labelLocalizationService = labelLocalizationService;
    }

    /**
     * 投影一批标签关联。
     *
     * @param labels 关联记录（技能 / 套件 / 插件各自的聚合）
     * @param labelIdOf 从关联记录取 labelId 的方式
     * @param order 输出顺序，取 {@link #CATALOG_ORDER} 或 {@link #TYPE_SLUG_ORDER}
     * @param <T> 关联记录类型
     * @return 定义缺失的关联被防御性丢弃；空输入短路，不发起任何查询
     */
    public <T> List<LabelDto> project(List<T> labels, Function<T, Long> labelIdOf,
                                      Comparator<LabelDefinition> order) {
        if (labels.isEmpty()) {
            return List.of();
        }
        List<Long> labelIds = labels.stream()
                .map(labelIdOf)
                .distinct()
                .toList();
        Map<Long, LabelDefinition> definitionsById = labelDefinitionService.listByIds(labelIds).stream()
                .collect(Collectors.toMap(LabelDefinition::getId, Function.identity()));
        Map<Long, List<LabelTranslation>> translationsByLabelId =
                labelDefinitionService.listTranslationsByLabelIds(labelIds);
        return labels.stream()
                .map(labelIdOf)
                .map(definitionsById::get)
                .filter(Objects::nonNull)
                .sorted(order)
                .map(definition -> new LabelDto(
                        definition.getSlug(),
                        definition.getType().name(),
                        labelLocalizationService.resolveDisplayName(definition.getSlug(),
                                translationsByLabelId.getOrDefault(definition.getId(), List.of()))))
                .toList();
    }
}
