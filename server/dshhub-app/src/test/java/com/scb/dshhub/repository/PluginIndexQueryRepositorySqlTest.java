package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * S23 的反例：<b>索引查询里绝不允许出现 {@code visibility}</b>。
 *
 * <p>可见性只有一个判定入口 {@code PluginVisibilityPolicy}。一旦在查询里加
 * {@code p.visibility = 'PUBLIC'}，就会出现两处判定：改口径时必然漏一处，
 * 而漏掉的表现是"私有插件进了公共索引"这种无法回滚的事故。
 *
 * <p>这条断言用字符串检查而不是"跑一条 SQL"，因为要防的正是"有人顺手加了个条件"。
 */
class PluginIndexQueryRepositorySqlTest {

    @Test
    @DisplayName("索引候选项查询不含 visibility 字样")
    void indexableQueryNeverFiltersOnVisibility() {
        String jpql = PluginIndexQueryRepository.INDEXABLE_PLUGIN_JPQL.toLowerCase();

        assertThat(jpql).doesNotContain("visibility");
        assertThat(jpql).doesNotContain("is_public");
        assertThat(jpql).doesNotContain("ispublic");
    }

    @Test
    @DisplayName("收录前置条件的三条过滤仍在查询里（在用 / 未隐藏 / 有上架版本）")
    void indexableQueryKeepsTheStructuralConditions() {
        String jpql = PluginIndexQueryRepository.INDEXABLE_PLUGIN_JPQL;

        assertThat(jpql).contains("PluginStatus.ACTIVE");
        assertThat(jpql).doesNotContain("PluginStatus.ARCHIVED");
        assertThat(jpql).contains("p.hidden = false");
        assertThat(jpql).contains("p.latestVersionId is not null");
    }
}
