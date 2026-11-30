package org.bitmagic.ifeed.domain.service;

import org.bitmagic.ifeed.api.request.OpmlImportConfirmRequest;
import org.bitmagic.ifeed.domain.model.Feed;
import org.bitmagic.ifeed.domain.model.SourceType;
import org.bitmagic.ifeed.domain.model.User;
import org.bitmagic.ifeed.domain.model.value.UserSubscription;
import org.bitmagic.ifeed.domain.repository.FeedRepository;
import org.bitmagic.ifeed.domain.repository.UserSubscriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OpmlImportServiceTest {
    private final FeedRepository feeds = mock(FeedRepository.class);
    private final UserSubscriptionRepository subscriptions = mock(UserSubscriptionRepository.class);
    private final OpmlImportService service = new OpmlImportService(feeds, subscriptions);
    private final User user = User.builder().id(7).currentPlan(User.Plan.FREE).build();
    private final Feed feed = Feed.builder().id(3).url("https://example.com/rss").title("RSS").build();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(feeds.findAll(any(Specification.class))).thenReturn(List.of(feed));
    }

    @Test
    void reimportRestoresTheOriginalSubscriptionAndKeepsItsIdentityAndDate() {
        var previous = subscription(false);
        when(subscriptions.findByUserIdAndSourceTypeAndSourceIdIn(eq(7), eq(SourceType.FEED), anyCollection()))
                .thenReturn(List.of(previous));
        var result = service.confirm(user, request());
        assertThat(result.importedCount()).isEqualTo(1);
        assertThat(previous.isActive()).isTrue();
        assertThat(previous.getId()).isEqualTo(12);
        assertThat(previous.getSubscribedAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
        verify(subscriptions).saveAll(argThat(rows -> {
            var iterator = rows.iterator();
            return iterator.hasNext() && iterator.next() == previous && !iterator.hasNext();
        }));
    }

    @Test
    void activeSubscriptionsRemainUnchangedEvenWhenQuotaIsFull() {
        when(subscriptions.findByUserIdAndSourceTypeAndSourceIdIn(eq(7), eq(SourceType.FEED), anyCollection()))
                .thenReturn(List.of(subscription(true)));
        when(subscriptions.countByUserAndSourceTypeAndActiveTrue(user, SourceType.FEED)).thenReturn(60L);
        var result = service.confirm(user, request());
        assertThat(result.importedCount()).isZero();
        assertThat(result.skipped()).singleElement().satisfies(item -> assertThat(item.reason()).isEqualTo("ALREADY_SUBSCRIBED"));
        verify(subscriptions, never()).saveAll(any());
    }

    @Test
    void reactivationStillRespectsSubscriptionQuota() {
        var previous = subscription(false);
        when(subscriptions.findByUserIdAndSourceTypeAndSourceIdIn(eq(7), eq(SourceType.FEED), anyCollection()))
                .thenReturn(List.of(previous));
        when(subscriptions.countByUserAndSourceTypeAndActiveTrue(user, SourceType.FEED)).thenReturn(60L);
        var result = service.confirm(user, request());
        assertThat(result.importedCount()).isZero();
        assertThat(result.skipped()).singleElement().satisfies(item -> assertThat(item.reason()).isEqualTo("QUOTA_EXCEEDED"));
        assertThat(previous.isActive()).isFalse();
        verify(subscriptions, never()).saveAll(any());
    }

    @Test
    void feedsNeverSubscribedBeforeStillCreateANewSubscription() {
        var result = service.confirm(user, request());
        assertThat(result.importedCount()).isEqualTo(1);
        verify(subscriptions).saveAll(argThat(rows -> {
            var row = rows.iterator().next();
            return row.getId() == null && row.getUser() == user && row.getSourceId().equals(3) && row.isActive();
        }));
    }

    @Test
    @SuppressWarnings("unchecked")
    void fullQuotaDoesNotCreateMissingFeeds() {
        when(feeds.findAll(any(Specification.class))).thenReturn(List.of());
        when(subscriptions.countByUserAndSourceTypeAndActiveTrue(user, SourceType.FEED)).thenReturn(60L);

        var result = service.confirm(user, request("https://new.example/a", "https://new.example/b",
                "https://new.example/a"));

        assertThat(result.importedCount()).isZero();
        assertThat(result.skipped()).extracting(item -> item.feedUrl())
                .containsExactly("https://new.example/a", "https://new.example/b");
        assertThat(result.skipped()).allSatisfy(item -> assertThat(item.reason()).isEqualTo("QUOTA_EXCEEDED"));
        verify(feeds, never()).saveAllAndFlush(any());
        verify(subscriptions, never()).saveAll(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void partialQuotaOnlyCreatesFeedsThatWillBeSubscribedInSelectionOrder() {
        when(feeds.findAll(any(Specification.class))).thenReturn(List.of());
        when(subscriptions.countByUserAndSourceTypeAndActiveTrue(user, SourceType.FEED)).thenReturn(59L);
        List<Feed> created = captureCreatedFeeds();

        var result = service.confirm(user, request("https://new.example/b", "https://new.example/b",
                "https://new.example/a", "https://new.example/c"));

        assertThat(result.importedCount()).isEqualTo(1);
        assertThat(created).extracting(Feed::getUrl).containsExactly("https://new.example/b");
        assertThat(result.skipped()).extracting(item -> item.feedUrl())
                .containsExactly("https://new.example/a", "https://new.example/c");
        verify(subscriptions).saveAll(argThat(rows -> {
            var iterator = rows.iterator();
            return iterator.hasNext() && iterator.next().getSourceId().equals(created.getFirst().getId())
                    && !iterator.hasNext();
        }));
        var order = inOrder(subscriptions, feeds);
        order.verify(subscriptions).countByUserAndSourceTypeAndActiveTrue(user, SourceType.FEED);
        order.verify(feeds).saveAllAndFlush(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void mixedImportPreservesReactivationAndDoesNotCreateFeedsBeyondQuota() {
        Feed activeFeed = Feed.builder().id(4).url("https://active.example/rss").build();
        var active = UserSubscription.builder().id(13L).user(user).sourceType(SourceType.FEED)
                .sourceId(4).active(true).build();
        var inactive = subscription(false);
        when(feeds.findAll(any(Specification.class))).thenReturn(List.of(feed, activeFeed));
        when(subscriptions.findByUserIdAndSourceTypeAndSourceIdIn(eq(7), eq(SourceType.FEED), anyCollection()))
                .thenReturn(List.of(active, inactive));
        when(subscriptions.countByUserAndSourceTypeAndActiveTrue(user, SourceType.FEED)).thenReturn(58L);
        List<Feed> created = captureCreatedFeeds();

        var result = service.confirm(user, request(activeFeed.getUrl(), "https://new.example/a",
                feed.getUrl(), "https://new.example/b"));

        assertThat(result.importedCount()).isEqualTo(2);
        assertThat(created).extracting(Feed::getUrl).containsExactly("https://new.example/a");
        assertThat(inactive.isActive()).isTrue();
        assertThat(inactive.getId()).isEqualTo(12L);
        assertThat(inactive.getSubscribedAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
        assertThat(result.skipped()).extracting(item -> item.reason())
                .containsExactly("ALREADY_SUBSCRIBED", "QUOTA_EXCEEDED");
        verify(subscriptions).saveAll(argThat(rows -> {
            List<UserSubscription> saved = new ArrayList<>();
            rows.forEach(saved::add);
            return saved.size() == 2 && saved.get(1) == inactive;
        }));
    }

    @Test
    void existingActiveFeedIsReportedAsSubscribedEvenAfterQuotaHasBeenAllocated() {
        when(subscriptions.findByUserIdAndSourceTypeAndSourceIdIn(eq(7), eq(SourceType.FEED), anyCollection()))
                .thenReturn(List.of(subscription(true)));
        when(subscriptions.countByUserAndSourceTypeAndActiveTrue(user, SourceType.FEED)).thenReturn(59L);
        List<Feed> created = captureCreatedFeeds();

        var result = service.confirm(user, request("https://new.example/a", feed.getUrl(), "https://new.example/b"));

        assertThat(result.importedCount()).isEqualTo(1);
        assertThat(created).hasSize(1);
        assertThat(result.skipped()).extracting(item -> item.reason())
                .containsExactly("ALREADY_SUBSCRIBED", "QUOTA_EXCEEDED");
    }

    private List<Feed> captureCreatedFeeds() {
        List<Feed> created = new ArrayList<>();
        var nextId = new AtomicInteger(100);
        when(feeds.saveAllAndFlush(any())).thenAnswer(invocation -> {
            Iterable<Feed> rows = invocation.getArgument(0);
            rows.forEach(row -> {
                row.setId(nextId.getAndIncrement());
                created.add(row);
            });
            return created;
        });
        return created;
    }

    private OpmlImportConfirmRequest request(String... urls) {
        return new OpmlImportConfirmRequest(java.util.Arrays.stream(urls)
                .map(url -> new OpmlImportConfirmRequest.OpmlImportConfirmRequestItem(url, "RSS", null, null, true))
                .toList());
    }

    private UserSubscription subscription(boolean active) {
        return UserSubscription.builder().id(12L).user(user).sourceType(SourceType.FEED).sourceId(3)
                .active(active).subscribedAt(Instant.parse("2026-01-01T00:00:00Z")).build();
    }

    private OpmlImportConfirmRequest request() {
        var item = new OpmlImportConfirmRequest.OpmlImportConfirmRequestItem(feed.getUrl(), "RSS", null, null, true);
        return new OpmlImportConfirmRequest(List.of(item, item));
    }
}
