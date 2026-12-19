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
 * <p>排序口径只有一条：{@link #TYPE_SLUG_ORDER}（type 名称 + slug），技能、套件、插件三种
 * 资源共用。此前插件侧单独走"目录口径"（{@code sort_order, id}），同一份标签在插件详情、
 * 插件标签接口与技能侧标签接口之间顺序不同；现已统一到技能侧口径，投影方法也不再接受
 * 排序参数——口径不可由调用方选择，避免再次分叉。
 *
 * <p>{@code sort_order} 仍然保留，但只服务于标签目录自身的展示（{@code /api/v1/labels}
 * 筛选清单、标签管理页排序）与插件索引的"主标签"选取，不再影响标签关联的投影顺序。
 */
@Service
public class LabelDtoProjector {

    /** 统一口径：type 名称 + slug（先 PRIVILEGED 后 RECOMMENDED，与字典序一致）。 */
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
     * @param <T> 关联记录类型
     * @return 定义缺失的关联被防御性丢弃；空输入短路，不发起任何查询
     */
    public <T> List<LabelDto> project(List<T> labels, Function<T, Long> labelIdOf) {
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
                .sorted(TYPE_SLUG_ORDER)
                .map(definition -> new LabelDto(
                        definition.getSlug(),
                        definition.getType().name(),
                        labelLocalizationService.resolveDisplayName(definition.getSlug(),
                                translationsByLabelId.getOrDefault(definition.getId(), List.of()))))
                .toList();
    }
}
