package org.bitmagic.ifeed.domain.service;

import com.rometools.opml.feed.opml.Opml;
import com.rometools.opml.feed.opml.Outline;
import com.rometools.rome.io.WireFeedInput;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.bitmagic.ifeed.api.request.OpmlImportConfirmRequest;
import org.bitmagic.ifeed.api.response.*;
import org.bitmagic.ifeed.config.Const;
import org.bitmagic.ifeed.domain.model.Feed;
import org.bitmagic.ifeed.domain.model.SourceType;
import org.bitmagic.ifeed.domain.model.User;
import org.bitmagic.ifeed.domain.model.value.UserSubscription;
import org.bitmagic.ifeed.domain.repository.FeedRepository;
import org.bitmagic.ifeed.domain.repository.UserSubscriptionRepository;
import org.bitmagic.ifeed.domain.spec.FeedSpecs;
import org.bitmagic.ifeed.domain.spec.UserSubscriptionSpecs;
import org.bitmagic.ifeed.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class OpmlImportService {

    private static final String FAVICON_TEMPLATE = Const.FAVICON_TEMPLATE;

    private final FeedRepository feedRepository;
    private final UserSubscriptionRepository userSubscriptionRepository;

    /* ====================== 预览 ====================== */
    public OpmlPreviewResponse generatePreview(User user, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "OPML file is required");
        }

        List<Outline> outlines = parseOPMLWithRome(file);
        if (outlines.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "No subscriptions found in OPML file");
        }

        // 1. 去重 + 收集所有 feedUrl
        Set<String> seen = new HashSet<>();
        List<Outline> unique = new ArrayList<>();
        Set<String> warnings = new LinkedHashSet<>();

        for (Outline o : outlines) {
            String feedUrl = o.getXmlUrl();
            if (!StringUtils.hasText(feedUrl)) {
                warnings.add("Skipped outline without feedUrl" +
                        (StringUtils.hasText(o.getTitle()) ? ": " + o.getTitle() : ""));
                continue;
            }
            feedUrl = feedUrl.trim();
            if (!seen.add(feedUrl)) {
                warnings.add("Duplicate feed skipped: " + feedUrl);
                continue;
            }
            unique.add(o);
        }

        if (unique.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "No valid subscriptions found in OPML file");
        }

        // 2. 批量查询已存在的 Feed
        Set<String> feedUrls = unique.stream().map(o -> o.getXmlUrl().trim())
                .collect(Collectors.toSet());
        Map<String, Feed> feedMap = feedRepository.findAll(FeedSpecs.urlIn(feedUrls)).stream()
                .collect(Collectors.toMap(Feed::getUrl, f -> f));

        // 3. 批量查询用户已订阅的 FeedId
        Set<Integer> existingFeedIds = feedMap.values().stream()
                .map(Feed::getId).collect(Collectors.toSet());
        Set<Integer> subscribedFeedIds = userSubscriptionRepository.findAll(
                        UserSubscriptionSpecs.userAndSourceTypeAndSourceIdsActive(user.getId(), SourceType.FEED,
                                existingFeedIds))
                .stream().map(UserSubscription::getSourceId).collect(Collectors.toSet());

        long usedQuota = userSubscriptionRepository.countByUserAndSourceTypeAndActiveTrue(user, SourceType.FEED);
        int remainingQuota = (int) Math.max(0, user.getCurrentPlan().getMaxSubscriptions() - usedQuota);

        List<OpmlPreviewFeedResponse> feeds = unique.stream()
                .map(o -> toPreviewFeed(o, feedMap.get(o.getXmlUrl().trim()), subscribedFeedIds.contains(
                        feedMap.containsKey(o.getXmlUrl().trim()) ? feedMap.get(o.getXmlUrl().trim()).getId() : null)))
                .toList();

        return new OpmlPreviewResponse(feeds,
                warnings.isEmpty() ? List.of() : List.copyOf(warnings),
                remainingQuota);
    }

    /* ====================== 确认导入 ====================== */
    @Transactional
    public OpmlImportConfirmResponse confirm(User user, OpmlImportConfirmRequest request) {
        if (request == null || request.feeds() == null || request.feeds().isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Feed list cannot be empty");
        }

        // 1. 收集所有待导入的 feedUrl（去重 + 过滤）
        Set<String> selectedUrls = request.feeds().stream()
                .filter(item -> item != null && Boolean.TRUE.equals(item.selected()))
                .map(item -> normalize(item.feedUrl()))
                .filter(StringUtils::hasText)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        if (selectedUrls.isEmpty()) {
            return new OpmlImportConfirmResponse(0, List.of(), "No valid feeds to import.");
        }

        // 2. 批量查已存在的 Feed
        Map<String, Feed> feedMap = feedRepository.findAll(FeedSpecs.urlIn(selectedUrls)).stream()
                .collect(Collectors.toMap(Feed::getUrl, f -> f));

        // 3. 批量查用户已订阅的 FeedId
        Set<Integer> existingFeedIds = feedMap.values().stream()
                .map(Feed::getId)
                .collect(Collectors.toSet());

        Map<Integer, UserSubscription> existingSubscriptions = existingFeedIds.isEmpty() ? Map.of()
                : userSubscriptionRepository.findByUserIdAndSourceTypeAndSourceIdIn(
                        user.getId(), SourceType.FEED, existingFeedIds).stream()
                .collect(Collectors.toMap(UserSubscription::getSourceId, subscription -> subscription));

        // 4. 先按选中顺序分配额度，已订阅的源不占用新增额度。
        long usedQuota = userSubscriptionRepository.countByUserAndSourceTypeAndActiveTrue(user, SourceType.FEED);
        int remainingQuota = (int) Math.max(0, user.getCurrentPlan().getMaxSubscriptions() - usedQuota);
        List<String> importUrls = new ArrayList<>();
        Map<String, SkipReason> skipReasons = new HashMap<>();
        for (String url : selectedUrls) {
            Feed feed = feedMap.get(url);
            UserSubscription existing = feed == null ? null : existingSubscriptions.get(feed.getId());
            if (existing != null && existing.isActive()) {
                skipReasons.put(url, SkipReason.ALREADY_SUBSCRIBED);
            } else if (remainingQuota <= 0) {
                skipReasons.put(url, SkipReason.QUOTA_EXCEEDED);
            } else {
                importUrls.add(url);
                remainingQuota--;
            }
        }

        // 5. 只为本次能订阅的 URL 创建缺失的 Feed。
        List<Feed> newFeeds = new ArrayList<>();
        Map<String, OpmlImportConfirmRequest.OpmlImportConfirmRequestItem> itemMap = request.feeds().stream()
                .filter(item -> item != null && Boolean.TRUE.equals(item.selected()))
                .collect(Collectors.toMap(
                        item -> normalize(item.feedUrl()),
                        item -> item,
                        (a, b) -> a // 去重
                ));

        for (String url : importUrls) {
            if (feedMap.containsKey(url))
                continue;

            OpmlImportConfirmRequest.OpmlImportConfirmRequestItem item = itemMap.get(url);
            String siteUrl = fallbackSiteUrl(item.siteUrl(), url);
            String title = resolveFeedTitle(item.title(), siteUrl, url);

            Feed feed = Feed.builder()
                    .url(url)
                    .siteUrl(siteUrl)
                    .title(title)
                    .icon(FAVICON_TEMPLATE.formatted(extractHost(siteUrl)))
                    .build();

            newFeeds.add(feed);
            feedMap.put(url, feed); // 预占位
        }

        if (!newFeeds.isEmpty()) {
            feedRepository.saveAllAndFlush(newFeeds); // 刷新 ID
        }

        // 6. 创建订阅或恢复原来的订阅记录。
        List<UserSubscription> newSubs = new ArrayList<>();

        for (String url : importUrls) {
            Feed feed = feedMap.get(url);
            if (feed.getId() == null) {
                skipReasons.put(url, SkipReason.FAILED);
                continue;
            }

            UserSubscription existing = existingSubscriptions.get(feed.getId());
            UserSubscription sub = existing != null ? existing : UserSubscription.builder()
                    .user(user)
                    .sourceType(SourceType.FEED)
                    .sourceId(feed.getId())
                    .active(true)
                    .build();
            sub.setActive(true);

            newSubs.add(sub);
        }

        if (!newSubs.isEmpty()) {
            userSubscriptionRepository.saveAll(newSubs);
        }

        List<OpmlImportSkippedResponse> skipped = selectedUrls.stream()
                .filter(skipReasons::containsKey)
                .map(url -> new OpmlImportSkippedResponse(url, skipReasons.get(url).name()))
                .toList();
        return new OpmlImportConfirmResponse(newSubs.size(), skipped, "OPML import completed.");
    }

    /* ====================== ROME-OPML 解析 ====================== */
    private List<Outline> parseOPMLWithRome(MultipartFile file) {
        try (InputStream is = file.getInputStream()) {
            WireFeedInput input = new WireFeedInput();
            Opml opml = (Opml) input.build(new InputStreamReader(is));
            if (opml == null || opml.getOutlines() == null) {
                return List.of();
            }
            return flattenOutlines(opml.getOutlines());
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid OPML file: " + e.getMessage(), e);
        }
    }

    /**
     * 递归扁平化所有 outline（支持任意层级嵌套）
     */
    private List<Outline> flattenOutlines(List<Outline> outlines) {
        return outlines.stream()
                .flatMap(out -> {
                    java.util.List<Outline> result = new ArrayList<>();
                    if (StringUtils.hasText(out.getXmlUrl())) {
                        result.add(out);
                    }
                    if (out.getChildren() != null && !out.getChildren().isEmpty()) {
                        result.addAll(flattenOutlines(out.getChildren()));
                    }
                    return result.stream();
                })
                .toList();
    }

    /* ====================== 辅助方法 ====================== */
    private OpmlPreviewFeedResponse toPreviewFeed(Outline o, Feed feed, boolean alreadySubscribed) {
        String feedUrl = o.getXmlUrl().trim();
        String siteUrl = fallbackSiteUrl(o.getHtmlUrl(), feedUrl);
        String title = resolveFeedTitle(getTitle(o), siteUrl, feedUrl);
        String avatar = resolveAvatar(siteUrl, feedUrl);

        if (feed != null) {
            if (!StringUtils.hasText(siteUrl))
                siteUrl = feed.getSiteUrl();
            if (!StringUtils.hasText(title))
                title = feed.getTitle();
        }

        return new OpmlPreviewFeedResponse(feedUrl, title, siteUrl, avatar, alreadySubscribed, List.of());
    }

    private String getTitle(Outline o) {
        return Stream.of(o.getTitle(), o.getText())
                .filter(StringUtils::hasText)
                .map(String::trim)
                .findFirst()
                .orElse(null);
    }

    private String fallbackSiteUrl(String siteUrl, String feedUrl) {
        return StringUtils.hasText(siteUrl) ? siteUrl.trim() : feedUrl;
    }

    private String resolveFeedTitle(String requested, String siteUrl, String feedUrl) {
        if (StringUtils.hasText(requested))
            return requested.trim();
        String host = extractHost(siteUrl);
        if (StringUtils.hasText(host))
            return host;
        host = extractHost(feedUrl);
        return StringUtils.hasText(host) ? host : "未命名订阅";
    }

    private String resolveAvatar(String siteUrl, String feedUrl) {
        String host = extractHost(siteUrl);
        if (!StringUtils.hasText(host))
            host = extractHost(feedUrl);
        return StringUtils.hasText(host) ? FAVICON_TEMPLATE.formatted(host) : null;
    }

    private String extractHost(String url) {
        if (!StringUtils.hasText(url))
            return null;
        try {
            URI uri = new URI(url.trim());
            String host = uri.getHost();
            if (StringUtils.hasText(host))
                return host;
            String path = uri.getPath();
            if (StringUtils.hasText(path))
                return path;
        } catch (Exception ignored) {
        }
        return url;
    }

    private String normalize(String s) {
        return StringUtils.hasText(s) ? s.trim() : null;
    }

    private enum SkipReason {
        ALREADY_SUBSCRIBED, INVALID_FEED, DUPLICATE, FAILED, QUOTA_EXCEEDED
    }
}
