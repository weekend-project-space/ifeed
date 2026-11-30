package org.bitmagic.ifeed.domain.service;

import org.bitmagic.ifeed.application.recommendation.reranker.ReRankerService;
import org.bitmagic.ifeed.config.PromptProvider;
import org.bitmagic.ifeed.domain.repository.ArticleEnrichmentRepository;
import org.bitmagic.ifeed.domain.repository.ArticleRepository;
import org.bitmagic.ifeed.domain.repository.FeedRepository;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneModel;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.ClassUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ArticleEnrichmentWiringTest {
    @Test
    void enrichmentAndRecommendationRankingStartWithoutTheRetiredModel() {
        new ApplicationContextRunner()
                .withBean(ChatClient.class, () -> mock(ChatClient.class))
                .withBean(SystemOneModel.class, () -> mock(SystemOneModel.class))
                .withBean(ArticleEnrichmentRepository.class, () -> mock(ArticleEnrichmentRepository.class))
                .withBean(FeedRepository.class, () -> mock(FeedRepository.class))
                .withBean(ArticleRepository.class, () -> mock(ArticleRepository.class))
                .withBean(PromptProvider.class, () -> {
                    var prompts = mock(PromptProvider.class);
                    when(prompts.getPrompt("summary-prompt")).thenReturn("summary prompt");
                    when(prompts.getPrompt("mind-map-prompt")).thenReturn("mind map prompt");
                    when(prompts.getPromptGroup("rating-prompt")).thenReturn(Map.of("TECH", "quality prompt"));
                    return prompts;
                })
                .withUserConfiguration(ArticleEnrichmentService.class, ReRankerService.class)
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(ArticleEnrichmentService.class)
                            .hasSingleBean(ReRankerService.class).hasSingleBean(SystemOneModel.class);
                    assertThat(ClassUtils.isPresent(
                            "org.bitmagic.ifeed.infrastructure.ai.rerank.bge.BgeRerankerModel",
                            context.getClassLoader())).isFalse();
                });
    }
}
