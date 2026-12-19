package com.travel.agent.rag;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/** provider=auto / 显式指定的选择规则与 Spring 主 Bean 装配 */
class EmbeddingProviderSelectionTest {

    private static EmbeddingProperties props(EmbeddingProperties.Provider provider, String jinaKey, String openaiKey) {
        EmbeddingProperties props = new EmbeddingProperties();
        props.setProvider(provider);
        props.getJina().setApiKey(jinaKey);
        props.getOpenai().setApiKey(openaiKey);
        return props;
    }

    @Test
    void autoPrefersJinaThenOpenAiThenHash() {
        assertThat(props(EmbeddingProperties.Provider.AUTO, "jina-key", "openai-key").activeProvider())
                .isEqualTo(EmbeddingProperties.Provider.JINA);
        assertThat(props(EmbeddingProperties.Provider.AUTO, "jina-key", "").activeProvider())
                .isEqualTo(EmbeddingProperties.Provider.JINA);
        assertThat(props(EmbeddingProperties.Provider.AUTO, "", "openai-key").activeProvider())
                .isEqualTo(EmbeddingProperties.Provider.OPENAI);
        EmbeddingProperties none = props(EmbeddingProperties.Provider.AUTO, " ", null);
        assertThat(none.activeProvider()).isEqualTo(EmbeddingProperties.Provider.HASH);
        assertThat(none.activeModel()).isEqualTo("local-hash");
    }

    @Test
    void explicitProviderFallsBackToHashWhenItsKeyIsMissing() {
        assertThat(props(EmbeddingProperties.Provider.HASH, "jina-key", "openai-key").activeProvider())
                .isEqualTo(EmbeddingProperties.Provider.HASH);
        assertThat(props(EmbeddingProperties.Provider.JINA, "", "openai-key").activeProvider())
                .isEqualTo(EmbeddingProperties.Provider.HASH);
        assertThat(props(EmbeddingProperties.Provider.OPENAI, "jina-key", "").activeProvider())
                .isEqualTo(EmbeddingProperties.Provider.HASH);
        assertThat(props(EmbeddingProperties.Provider.OPENAI, "jina-key", "openai-key").activeProvider())
                .isEqualTo(EmbeddingProperties.Provider.OPENAI);
    }

    @Test
    void springPrimaryBeanFollowsConfiguration() {
        try (AnnotationConfigApplicationContext ctx = context(props(EmbeddingProperties.Provider.AUTO, "jina-key", ""))) {
            assertThat(ctx.getBean(EmbeddingService.class)).isSameAs(ctx.getBean(JinaEmbeddingService.class));
        }
        try (AnnotationConfigApplicationContext ctx = context(props(EmbeddingProperties.Provider.AUTO, "", "openai-key"))) {
            assertThat(ctx.getBean(EmbeddingService.class)).isSameAs(ctx.getBean(OpenAIEmbeddingService.class));
        }
        try (AnnotationConfigApplicationContext ctx = context(props(EmbeddingProperties.Provider.AUTO, "", ""))) {
            assertThat(ctx.getBean(EmbeddingService.class)).isSameAs(ctx.getBean(HashEmbeddingService.class));
        }
    }

    private static AnnotationConfigApplicationContext context(EmbeddingProperties props) {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.registerBean(EmbeddingProperties.class, () -> props);
        ctx.registerBean(HashEmbeddingService.class);
        ctx.registerBean(JinaEmbeddingService.class);
        ctx.registerBean(OpenAIEmbeddingService.class);
        ctx.registerBean(MeterRegistry.class, SimpleMeterRegistry::new);
        ctx.register(EmbeddingConfiguration.class);
        ctx.refresh();
        return ctx;
    }
}
