package com.iflytek.dshhub.repository;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.iflytek.dshhub.controller.portal.PluginController;
import com.iflytek.dshhub.domain.label.LabelDefinition;
import com.iflytek.dshhub.domain.label.LabelType;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginLabel;
import com.iflytek.dshhub.domain.plugin.PluginPublicUrlBuilder;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.plugin.PluginIndexService;
import com.iflytek.dshhub.service.plugin.PluginNamespaceContexts;
import com.iflytek.dshhub.service.plugin.PluginQueryService;
import java.time.Clock;
import java.util.List;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PluginMarketLabelFilterTest {

    @Test
    void filtersBySharedVisibleLabelBeforePaginationWithoutIncludingPrivatePlugins() throws Exception {
        Configuration hibernate = new Configuration()
                .addAnnotatedClass(Plugin.class)
                .addAnnotatedClass(PluginLabel.class)
                .addAnnotatedClass(LabelDefinition.class)
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:plugin-market-label-filter")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop");
        try (var factory = hibernate.buildSessionFactory(); var session = factory.openSession()) {
            var transaction = session.beginTransaction();
            var first = listedPlugin("first", PluginVisibility.PUBLIC);
            var matching = listedPlugin("matching", PluginVisibility.PUBLIC);
            var hidden = listedPlugin("private", PluginVisibility.PRIVATE);
            session.persist(first);
            session.persist(matching);
            session.persist(hidden);
            var visibleLabel = new LabelDefinition("colorful", LabelType.RECOMMENDED, true, 1, "owner");
            var hiddenLabel = new LabelDefinition("hidden", LabelType.RECOMMENDED, false, 2, "owner");
            session.persist(visibleLabel);
            session.persist(hiddenLabel);
            session.persist(new PluginLabel(matching.getId(), visibleLabel.getId(), "owner"));
            session.persist(new PluginLabel(hidden.getId(), visibleLabel.getId(), "owner"));
            session.persist(new PluginLabel(first.getId(), hiddenLabel.getId(), "owner"));
            transaction.commit();

            NamespaceRepository namespaces = mock(NamespaceRepository.class);
            Namespace namespace = mock(Namespace.class);
            when(namespace.getId()).thenReturn(1L);
            when(namespace.getSlug()).thenReturn("sample");
            when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
            when(namespaces.findByIdIn(anyList())).thenReturn(List.of(namespace));
            var query = mock(PluginQueryService.class);
            var pages = new PluginPageQueryRepository(session, namespaces,
                    mock(PluginVersionRepository.class), new PluginNamespaceContexts(), query);
            var responses = new ApiResponseFactory(new StaticMessageSource(),
                    Clock.systemUTC(), mock(RequestIdAccessor.class));
            var mvc = MockMvcBuilders.standaloneSetup(new PluginController(query,
                    mock(PluginIndexService.class), pages, new PluginPublicUrlBuilder("https://example.test", "/"),
                    responses)).build();

            mvc.perform(get("/api/v1/plugins").param("label", "colorful").param("size", "1"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.items[0].slug").value("matching"));
            mvc.perform(get("/api/v1/plugins").param("label", "hidden"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
            mvc.perform(get("/api/v1/plugins"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2));
        }
    }

    private static Plugin listedPlugin(String slug, PluginVisibility visibility) {
        Plugin plugin = new Plugin(1L, slug, "dsh-" + slug, "owner", visibility);
        plugin.markListed(1L);
        return plugin;
    }
}
