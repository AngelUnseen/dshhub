package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.plugin.PluginNamespaceContext;
import org.springframework.stereotype.Component;

/**
 * 空间公开性投影的**唯一生产点**（设计裁决 D3）。
 *
 * <p>v1 的 {@code namespace} 表没有 {@code is_public} 列，T02 冻结的单文件迁移也不加列，
 * 而 {@code PRD §8.4} 的判定表又需要"空间是否公开"这一维。因此这里给一个**明确的临时口径**：
 *
 * <pre>{@code namespace.status == ACTIVE  ⇒  视为公开空间}</pre>
 *
 * <p>为什么单独抽一个组件而不是各服务里各写一遍：一旦"公开性"在两处实现，改口径就会漏一处，
 * 表现是"索引里没有该插件、详情页却能看"这类最难排查的不一致。产品对公开性的最终定义
 * 待裁决，届时**只改本类一处**即可，索引生成与详情页都不需要跟着动。
 *
 * <p>本类刻意不按空间名、slug 或路由猜公开性（例如"团队空间就一定私有"）——
 * 那是把命名习惯当契约。
 */
@Component
public class PluginNamespaceContexts {

    /**
     * 由空间聚合算出只读投影。
     *
     * @param namespace 空间聚合
     * @return 只读投影；{@code isPublic} 的口径见类注释
     */
    public PluginNamespaceContext contextOf(Namespace namespace) {
        return new PluginNamespaceContext(namespace.getId(), namespace.getSlug(),
                namespace.getStatus() == NamespaceStatus.ACTIVE);
    }
}
