package org.bitmagic.ifeed.application.embedding;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.bitmagic.ifeed.application.radar.RadarSnapshotBuildService;
import org.bitmagic.ifeed.domain.model.Article;
import org.bitmagic.ifeed.domain.repository.ArticleRepository;
import org.bitmagic.ifeed.domain.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EmbeddingSchedulerTest {
    private final ArticleRepository repository = mock(ArticleRepository.class);
    private final ArticleEnhancedService enhanced = mock(ArticleEnhancedService.class);
    private final EmbeddingScheduler scheduler = new EmbeddingScheduler(enhanced,
            mock(UserEmbeddingService.class), mock(UserRepository.class), repository,
            mock(CacheManager.class), mock(RadarSnapshotBuildService.class));
    private final List<Long> attempts = new ArrayList<>();
    private final List<Long> cursors = new ArrayList<>();
    private final Set<Long> failures = new HashSet<>();

    @Test
    void processesEveryArticleWhenThePendingResultSetShrinks() {
        var backlog = backlog(600);

        scheduler.documentEmbedding();

        assertThat(attempts).containsExactlyElementsOf(backlog.stream().map(Article::getId).toList());
        assertThat(backlog).allSatisfy(article -> assertThat(article.getEmbeddingGenerated()).isTrue());
        assertThat(cursors).containsExactly(null, 3000L, 6000L);
    }

    @Test
    void preservesTheWorkBudgetAndContinuesWithTheRestInTheNextRun() {
        var backlog = backlog(3500);

        scheduler.documentEmbedding();

        assertThat(attempts).hasSize(3000).doesNotHaveDuplicates();
        assertThat(backlog.stream().filter(article -> !article.getEmbeddingGenerated())).hasSize(500);
        assertThat(cursors).hasSize(10);

        scheduler.documentEmbedding();

        assertThat(attempts).hasSize(3500).doesNotHaveDuplicates();
        assertThat(backlog).allSatisfy(article -> assertThat(article.getEmbeddingGenerated()).isTrue());
    }

    @Test
    void failedArticlesDoNotBlockLaterBatchesAndAreRetriedNextRun() {
        var backlog = backlog(600);
        failures.addAll(Set.of(10L, 3000L, 6000L));

        scheduler.documentEmbedding();

        assertThat(attempts).hasSize(600).doesNotHaveDuplicates();
        assertThat(backlog.stream().filter(article -> !article.getEmbeddingGenerated()).map(Article::getId))
                .containsExactly(10L, 3000L, 6000L);
        assertThat(cursors).containsExactly(null, 3000L, 6000L);

        failures.clear();
        attempts.clear();
        cursors.clear();
        scheduler.documentEmbedding();

        assertThat(attempts).containsExactly(10L, 3000L, 6000L);
        assertThat(cursors).containsExactly((Long) null);
        assertThat(backlog).allSatisfy(article -> assertThat(article.getEmbeddingGenerated()).isTrue());
    }

    @Test
    void emptyBacklogStopsAfterTheFirstQuery() {
        backlog(0);

        scheduler.documentEmbedding();

        assertThat(cursors).containsExactly((Long) null);
        verifyNoInteractions(enhanced);
    }

    @Test
    void shortBatchStopsWithoutAnotherQuery() {
        backlog(25);

        scheduler.documentEmbedding();

        assertThat(attempts).hasSize(25);
        assertThat(cursors).containsExactly((Long) null);
    }

    @SuppressWarnings("unchecked")
    private List<Article> backlog(int count) {
        // 非连续 ID，避免把游标错误实现成已处理数量。
        List<Article> backlog = LongStream.rangeClosed(1, count)
                .mapToObj(id -> Article.builder().id(id * 10).embeddingGenerated(false).build()).toList();
        when(repository.findAll(any(Specification.class), any(Pageable.class))).thenAnswer(invocation -> {
            Specification<Article> specification = invocation.getArgument(0);
            Pageable pageable = invocation.getArgument(1);
            assertThat(pageable.getPageNumber()).isZero();
            assertThat(pageable.getSort()).isEqualTo(Sort.by("id").ascending());
            Long afterId = cursorFrom(specification);
            cursors.add(afterId);
            var pending = backlog.stream().filter(article -> !article.getEmbeddingGenerated())
                    .filter(article -> afterId == null || article.getId() > afterId).toList();
            var batch = pending.stream().skip(pageable.getOffset()).limit(pageable.getPageSize()).toList();
            return new PageImpl<>(batch, pageable, pending.size());
        });
        doAnswer(invocation -> {
            Article article = invocation.getArgument(0);
            attempts.add(article.getId());
            if (failures.contains(article.getId())) {
                throw new IllegalStateException("temporary outage");
            }
            article.setEmbeddingGenerated(true);
            return null;
        }).when(enhanced).enhanced(any(Article.class));
        return backlog;
    }

    @SuppressWarnings("unchecked")
    private Long cursorFrom(Specification<Article> specification) {
        Root<Article> root = mock(Root.class);
        Path<Long> id = mock(Path.class);
        Path<Boolean> generated = mock(Path.class);
        CriteriaBuilder builder = mock(CriteriaBuilder.class);
        Predicate predicate = mock(Predicate.class);
        var cursor = new AtomicReference<Long>();
        when(root.<Long>get("id")).thenReturn(id);
        when(root.<Boolean>get("embeddingGenerated")).thenReturn(generated);
        when(builder.isFalse(generated)).thenReturn(predicate);
        when(builder.conjunction()).thenReturn(predicate);
        when(builder.and(any(Predicate.class), any(Predicate.class))).thenReturn(predicate);
        when(builder.greaterThan(eq(id), anyLong())).thenAnswer(invocation -> {
            cursor.set(invocation.getArgument(1));
            return predicate;
        });

        specification.toPredicate(root, mock(CriteriaQuery.class), builder);

        verify(builder).isFalse(generated);
        return cursor.get();
    }
}
