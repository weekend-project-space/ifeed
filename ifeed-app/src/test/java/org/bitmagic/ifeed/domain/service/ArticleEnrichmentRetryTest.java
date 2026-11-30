package org.bitmagic.ifeed.domain.service;

import org.bitmagic.ifeed.application.embedding.ArticleEnhancedService;
import org.bitmagic.ifeed.config.PromptProvider;
import org.bitmagic.ifeed.config.properties.AiProviderProperties;
import org.bitmagic.ifeed.domain.model.Article;
import org.bitmagic.ifeed.domain.model.ArticleEnrichment;
import org.bitmagic.ifeed.domain.model.Feed;
import org.bitmagic.ifeed.domain.repository.ArticleEmbeddingRepository;
import org.bitmagic.ifeed.domain.repository.ArticleEnrichmentRepository;
import org.bitmagic.ifeed.domain.repository.ArticleRepository;
import org.bitmagic.ifeed.domain.repository.FeedRepository;
import org.bitmagic.ifeed.exception.ApiException;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneAnswer;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneModel;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneResponse;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneUsage;
import org.bitmagic.ifeed.infrastructure.score.ContentQualityEvaluator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ArticleEnrichmentRetryTest {
    private final ChatClient chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
    private final SystemOneModel systemOne = mock(SystemOneModel.class);
    private final ContentQualityEvaluator quality = mock(ContentQualityEvaluator.class, RETURNS_DEEP_STUBS);
    private final ArticleEnrichmentRepository enrichments = mock(ArticleEnrichmentRepository.class);
    private final ArticleEmbeddingRepository vectors = mock(ArticleEmbeddingRepository.class);
    private final ArticleRepository articles = mock(ArticleRepository.class);
    private final FeedRepository feeds = mock(FeedRepository.class);
    private final AtomicReference<ArticleEnrichment> stored = new AtomicReference<>();
    private final Feed feed = Feed.builder().id(3).category("tech").title("Feed").build();
    private final Article article = Article.builder().id(1L).title("Article").content("Article content")
            .feed(feed).embeddingGenerated(false).build();
    private ArticleEnhancedService enhanced;

    @BeforeEach
    void setUp() {
        var prompts = mock(PromptProvider.class);
        when(prompts.getPrompt("summary-prompt")).thenReturn("summary: {title}");
        when(prompts.getPrompt("mind-map-prompt")).thenReturn("mind-map: {title}");
        when(prompts.getPromptGroup("rating-prompt")).thenReturn(Map.of("TECH", "quality"));
        when(feeds.findById(3)).thenReturn(Optional.of(feed));
        when(quality.evaluate(any(), anyString(), anyString()).totalScore()).thenReturn(0.85);
        when(systemOne.call(any())).thenReturn(qualityResponse());
        when(chatClient.prompt().user("summary: Article").call().content()).thenReturn("Generated summary");
        when(chatClient.prompt().user("mind-map: Article").call().content()).thenReturn("# Generated map");
        when(enrichments.findById(1L)).thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(enrichments.save(any(ArticleEnrichment.class))).thenAnswer(invocation -> {
            stored.set(invocation.getArgument(0));
            return stored.get();
        });

        var service = new ArticleEnrichmentService(chatClient, systemOne, prompts, enrichments, feeds);
        ReflectionTestUtils.setField(service, "qualityEvaluator", quality);
        var properties = new AiProviderProperties();
        properties.setEnabled(true);
        enhanced = new ArticleEnhancedService(vectors, enrichments, feeds, articles, properties, service);
        clearInvocations(chatClient, systemOne);
    }

    @Test
    void highestContentGradeIsPersistedAsAnExistingRating() {
        when(quality.evaluate(any(), anyString(), anyString()).totalScore()).thenReturn(0.95);

        var result = enhanced.enrichSync(article);

        assertThat(result.getRating()).isEqualTo(ArticleEnrichment.Rating.A);
        assertThat(result.getAiSummary()).isEqualTo("Generated summary");
        assertThat(result.getMindMap()).isEqualTo("# Generated map");
    }

    @Test
    void summaryOutageDoesNotPersistFailureOrMarkEmbeddingCompleteAndNextAttemptSucceeds() {
        when(chatClient.prompt().user("summary: Article").call().content())
                .thenThrow(new IllegalStateException("temporary outage")).thenReturn("Recovered summary");

        assertGenerationFailed(() -> enhanced.enhanced(article));
        assertNothingSaved();

        enhanced.enhanced(article);

        assertThat(stored.get().getAiSummary()).isEqualTo("Recovered summary");
        assertThat(article.getEmbeddingGenerated()).isTrue();
        verify(articles).save(article);
    }

    @Test
    void mindMapOutageDoesNotSaveAPartialResultAndExplicitRetrySucceeds() {
        when(chatClient.prompt().user("mind-map: Article").call().content())
                .thenThrow(new IllegalStateException("temporary outage")).thenReturn("# Recovered map");

        assertGenerationFailed(() -> enhanced.enrichSync(article));
        assertNothingSaved();

        var result = enhanced.enrichSync(article);

        assertThat(result.getAiSummary()).isEqualTo("Generated summary");
        assertThat(result.getMindMap()).isEqualTo("# Recovered map");
        verify(enrichments).save(result);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" \n\t", "AI 总结生成失败"})
    void missingOrFailedSummaryOutputIsNotPersisted(String output) {
        when(chatClient.prompt().user("summary: Article").call().content()).thenReturn(output);

        assertGenerationFailed(() -> enhanced.enrichSync(article));

        assertNothingSaved();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" \n\t", "思维导图生成失败"})
    void missingOrFailedMindMapOutputIsNotPersisted(String output) {
        when(chatClient.prompt().user("mind-map: Article").call().content()).thenReturn(output);

        assertGenerationFailed(() -> enhanced.enrichSync(article));

        assertNothingSaved();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"思维导图生成失败"})
    void backgroundTaskRepairsOnlyTheMissingMindMapAndPreservesTheSummary(String map) {
        var existing = saved(ArticleEnrichment.Rating.A, "Existing summary", map);

        enhanced.enhanced(article);

        assertThat(stored.get()).isSameAs(existing);
        assertThat(existing.getAiSummary()).isEqualTo("Existing summary");
        assertThat(existing.getMindMap()).isEqualTo("# Generated map");
        verify(chatClient.prompt().user("summary: Article").call(), never()).content();
        assertThat(article.getEmbeddingGenerated()).isTrue();
    }

    @Test
    void historicalSummaryFailureCanBeReplacedWithoutRegeneratingAValidMap() {
        var existing = saved(ArticleEnrichment.Rating.A, "AI 总结生成失败", "# Existing map");

        enhanced.enhanced(article);

        assertThat(existing.getAiSummary()).isEqualTo("Generated summary");
        assertThat(existing.getMindMap()).isEqualTo("# Existing map");
        verify(chatClient.prompt().user("mind-map: Article").call(), never()).content();
    }

    @Test
    void historicalFailuresOnLowerRatingsCanBeRepairedByExplicitRetry() {
        var existing = saved(ArticleEnrichment.Rating.C, "AI 总结生成失败", "思维导图生成失败");
        when(quality.evaluate(any(), anyString(), anyString()).totalScore()).thenReturn(0.65);

        enhanced.enrichSync(article);

        assertThat(existing.getRating()).isEqualTo(ArticleEnrichment.Rating.C);
        assertThat(existing.getAiSummary()).isEqualTo("Generated summary");
        assertThat(existing.getMindMap()).isEqualTo("# Generated map");
        verifyNoInteractions(systemOne);
    }

    @Test
    void existingValidSummaryIsUnchangedWhenMindMapRetryFails() {
        var existing = saved(ArticleEnrichment.Rating.A, "Existing summary", "思维导图生成失败");
        when(chatClient.prompt().user("mind-map: Article").call().content())
                .thenThrow(new IllegalStateException("temporary outage"));

        assertGenerationFailed(() -> enhanced.enhanced(article));

        assertThat(existing.getAiSummary()).isEqualTo("Existing summary");
        assertThat(existing.getMindMap()).isEqualTo("思维导图生成失败");
        assertNothingSaved();
    }

    @Test
    void completedBackgroundEnrichmentDoesNotCallTheModelsAgain() {
        var existing = saved(ArticleEnrichment.Rating.A, "Existing summary", "# Existing map");

        enhanced.enhanced(article);

        verifyNoInteractions(chatClient, systemOne);
        verify(enrichments).save(existing);
        assertThat(article.getEmbeddingGenerated()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = ArticleEnrichment.Rating.class, names = {"B", "C", "D"})
    void backgroundTaskDoesNotRequireGeneratedTextForLowerRatings(ArticleEnrichment.Rating rating) {
        saved(rating, null, null);

        enhanced.enhanced(article);

        verifyNoInteractions(chatClient, systemOne);
        assertThat(article.getEmbeddingGenerated()).isTrue();
    }

    @Test
    void scoringOutageDoesNotPermanentlyDowngradeAnArticleAndCanBeRetried() {
        when(systemOne.call(any())).thenThrow(new IllegalStateException("temporary outage"))
                .thenReturn(qualityResponse());

        assertGenerationFailed(() -> enhanced.enhanced(article));
        assertNothingSaved();
        verifyNoInteractions(chatClient);

        enhanced.enhanced(article);

        assertThat(stored.get().getRating()).isEqualTo(ArticleEnrichment.Rating.A);
        assertThat(article.getEmbeddingGenerated()).isTrue();
    }

    @Test
    void aiGenerationDoesNotHoldADatabaseTransactionOpen() {
        var transactionAtModelCall = new AtomicBoolean(true);
        when(chatClient.prompt().user("summary: Article").call().content()).thenAnswer(invocation -> {
            transactionAtModelCall.set(TransactionSynchronizationManager.isActualTransactionActive());
            return "Generated summary";
        });
        var proxyFactory = new ProxyFactory(enhanced);
        proxyFactory.addAdvice(new TransactionInterceptor(new TestTransactionManager(),
                new AnnotationTransactionAttributeSource()));
        ArticleEnhancedService proxiedService = (ArticleEnhancedService) proxyFactory.getProxy();

        proxiedService.enrichSync(article);

        assertThat(transactionAtModelCall.get()).isFalse();
    }

    private ArticleEnrichment saved(ArticleEnrichment.Rating rating, String summary, String map) {
        var enrichment = ArticleEnrichment.builder().id(1L).rating(rating).aiSummary(summary).mindMap(map).build();
        stored.set(enrichment);
        return enrichment;
    }

    private SystemOneResponse qualityResponse() {
        return new SystemOneResponse("test", Map.of("优质内容", new SystemOneAnswer.Noul(0.99)),
                new SystemOneUsage(1, 1));
    }

    private void assertGenerationFailed(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ApiException.class,
                exception -> assertThat(exception.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    private void assertNothingSaved() {
        verify(enrichments, never()).save(any());
        verify(articles, never()).save(any());
        verifyNoInteractions(vectors);
        assertThat(article.getEmbeddingGenerated()).isFalse();
    }

    private static class TestTransactionManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
