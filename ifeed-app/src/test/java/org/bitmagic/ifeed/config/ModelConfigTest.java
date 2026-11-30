package org.bitmagic.ifeed.config;

import org.bitmagic.ifeed.application.tracking.TopicTrackEmbeddingService;
import org.bitmagic.ifeed.config.properties.AiProviderProperties;
import org.bitmagic.ifeed.config.properties.TopicTrackingProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ModelConfigTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class, ModelConfig.class, TopicTrackEmbeddingService.class)
            .withBean("openAiEmbeddingModel", EmbeddingModel.class, () -> mock(EmbeddingModel.class))
            .withPropertyValues(
                    "app.ai.provider.embedding-mini.base-url=http://localhost:8082",
                    "app.ai.provider.embedding-mini.api-key=test-key",
                    "app.ai.provider.embedding-mini.model=test-embedding");

    @ParameterizedTest
    @ValueSource(strings = {"384", "768", "1024"})
    void stringDimensionsCreateTheRealModelAndTopicEmbeddingService(String dimensions) {
        runner.withPropertyValues("app.ai.provider.embedding-mini.options.dimensions=" + dimensions)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(TopicTrackEmbeddingService.class);
                    var model = context.getBean("embeddingModelMini", EmbeddingModel.class);
                    assertThat(model).isInstanceOf(OpenAiEmbeddingModel.class);
                    // Spring AI M6 has no options getter; inspect without making a network request.
                    var options = (OpenAiEmbeddingOptions) ReflectionTestUtils.getField(model, "defaultOptions");
                    assertThat(options).isNotNull();
                    assertThat(options.getDimensions()).isEqualTo(Integer.valueOf(dimensions));
                    assertThat(options.getModel()).isEqualTo("test-embedding");
                });
    }

    @Test
    void omittedOptionsKeepTheExisting384DimensionDefault() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var model = context.getBean("embeddingModelMini", EmbeddingModel.class);
            var options = (OpenAiEmbeddingOptions) ReflectionTestUtils.getField(model, "defaultOptions");
            assertThat(options).isNotNull();
            assertThat(options.getDimensions()).isEqualTo(384);
        });
    }

    @Test
    void literalYamlNumbersStillBindToTheSameTypedOptions() throws Exception {
        var source = new YamlPropertySourceLoader().load("numeric-yaml", new ByteArrayResource("""
                app:
                  ai:
                    provider:
                      embedding-mini:
                        options:
                          dimensions: 512
                """.getBytes(StandardCharsets.UTF_8))).getFirst();
        runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(source))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var model = context.getBean("embeddingModelMini", EmbeddingModel.class);
                    var options = (OpenAiEmbeddingOptions) ReflectionTestUtils.getField(model, "defaultOptions");
                    assertThat(options).isNotNull();
                    assertThat(options.getDimensions()).isEqualTo(512);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid", "384.5", "2147483648"})
    void invalidIntegerValuesFailWithTheConfigurationPropertyName(String dimensions) {
        runner.withPropertyValues("app.ai.provider.embedding-mini.options.dimensions=" + dimensions)
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining("app.ai.provider.embedding-mini.options.dimensions"));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void nonPositiveDimensionsFailWithAClearConfigurationError(int dimensions) {
        runner.withPropertyValues("app.ai.provider.embedding-mini.options.dimensions=" + dimensions)
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasRootCauseInstanceOf(IllegalArgumentException.class)
                        .hasStackTraceContaining("app.ai.provider.embedding-mini.options.dimensions must be positive"));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({AiProviderProperties.class, TopicTrackingProperties.class})
    static class PropertiesConfiguration { }
}
