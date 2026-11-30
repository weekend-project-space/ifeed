package org.bitmagic.ifeed.application.article;

import org.bitmagic.ifeed.application.recommendation.RecommendationService;
import org.bitmagic.ifeed.domain.repository.UserArticleStateRepository;
import org.bitmagic.ifeed.domain.service.ArticleService;
import org.bitmagic.ifeed.domain.service.UserArticleStateService;
import org.bitmagic.ifeed.exception.ApiException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ArticleRecommendationQueryServiceTest {
    @ParameterizedTest
    @ValueSource(ints = {0, 51, 1_000_000, Integer.MAX_VALUE})
    void rejectsUnboundedRelatedArticleRequestsBeforeLoadingData(int topK) {
        var recommendations = mock(RecommendationService.class);
        var articles = mock(ArticleService.class);
        var service = new ArticleRecommendationQueryService(recommendations, articles,
                new UserArticleStateService(mock(UserArticleStateRepository.class)));

        assertThatThrownBy(() -> service.related(null, java.util.UUID.randomUUID(), topK))
                .isInstanceOfSatisfying(ApiException.class,
                        exception -> assertThat(exception.getStatus()).isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST));

        verifyNoInteractions(articles, recommendations);
    }

    @Test
    void allowsTheMaximumRelatedArticleCount() {
        var recommendations = mock(RecommendationService.class);
        var articles = mock(ArticleService.class);
        var states = mock(UserArticleStateRepository.class);
        var service = new ArticleRecommendationQueryService(recommendations, articles, new UserArticleStateService(states));
        var articleUid = java.util.UUID.randomUUID();
        when(articles.getArticle(articleUid)).thenReturn(org.bitmagic.ifeed.domain.model.Article.builder().id(23L).build());
        when(recommendations.recommend(any(), eq(50))).thenReturn(java.util.List.of());

        assertThat(service.related(7, articleUid, 50)).isEmpty();

        verify(recommendations).recommend(argThat(request -> request.userId() == 7
                && request.scene().equals("details") && request.filters().get("itemId").equals(23L)), eq(50));
        verifyNoInteractions(states);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {7})
    void forwardsPageableAndKeepsUserIdentityAndResponseMetadata(Integer userId) {
        var recommendations = mock(RecommendationService.class);
        var states = mock(UserArticleStateRepository.class);
        var service = new ArticleRecommendationQueryService(recommendations, mock(ArticleService.class),
                new UserArticleStateService(states));
        var pageable = PageRequest.of(2, 5);
        when(recommendations.recommend(any(), eq(2), eq(5))).thenReturn(Page.empty(pageable));

        var result = service.recommendations(userId, pageable);

        int expectedUserId = userId == null ? 0 : userId;
        verify(recommendations).recommend(argThat(request -> request.userId() == expectedUserId), eq(2), eq(5));
        assertThat(result.getNumber()).isEqualTo(2);
        assertThat(result.getSize()).isEqualTo(5);
        assertThat(result.getContent()).isEmpty();
        verifyNoInteractions(states);
    }
}
