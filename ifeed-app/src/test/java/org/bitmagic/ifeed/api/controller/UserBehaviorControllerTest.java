package org.bitmagic.ifeed.api.controller;

import org.bitmagic.ifeed.api.request.CollectionRequest;
import org.bitmagic.ifeed.api.response.CollectionFolderResponse;
import org.bitmagic.ifeed.api.response.CollectionStateResponse;
import org.bitmagic.ifeed.api.response.LikeStateResponse;
import org.bitmagic.ifeed.security.UserPrincipal;
import org.bitmagic.ifeed.domain.model.User;
import org.bitmagic.ifeed.domain.service.UserCollectionFolderService;
import org.bitmagic.ifeed.domain.service.UserCollectionService;
import org.bitmagic.ifeed.domain.service.UserLikeService;
import org.bitmagic.ifeed.domain.service.UserHistoryService;
import org.bitmagic.ifeed.exception.BehaviorRequestExceptionHandler;
import org.bitmagic.ifeed.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.MethodParameter;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.http.MediaType;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.UUID;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class UserBehaviorControllerTest {

    @Mock
    private UserCollectionService collections;
    @Mock
    private UserCollectionFolderService folders;
    @Mock
    private UserLikeService likes;
    @Mock
    private UserHistoryService history;

    private MockMvc mvc;
    private final UUID articleUid = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        var user = new User();
        user.setId(7);
        var principal = new UserPrincipal(user);
        mvc = MockMvcBuilders.standaloneSetup(new UserCollectionController(collections),
                        new UserCollectionFolderController(folders), new UserLikeController(likes),
                        new UserHistoryController(history))
                .setControllerAdvice(new BehaviorRequestExceptionHandler(), new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new HandlerMethodArgumentResolver() {
                    @Override
                    public boolean supportsParameter(MethodParameter parameter) {
                        return parameter.getParameterType() == UserPrincipal.class;
                    }

                    @Override
                    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer container,
                                                  NativeWebRequest request, WebDataBinderFactory binderFactory) {
                        return principal;
                    }
                }, new PageableHandlerMethodArgumentResolver()).build();
    }

    @Test
    void noBodyCollectionRemainsCompatibleAndReturnsPublicIdentifiersOnly() throws Exception {
        when(collections.addToCollection(7, articleUid, null))
                .thenReturn(new CollectionStateResponse(articleUid, null, Instant.now()));

        mvc.perform(post("/api/user/collections/{articleId}", articleUid))
                .andExpect(status().isOk()).andExpect(jsonPath("$.articleId").value(articleUid.toString()))
                .andExpect(jsonPath("$.id").doesNotExist());
    }

    @Test
    void malformedFolderIsBadRequestAndExplicitNullReachesService() throws Exception {
        mvc.perform(post("/api/user/collections/{articleId}", articleUid)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"folderId\":\"\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(collections);

        mvc.perform(post("/api/user/collections/{articleId}", articleUid)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"folderId\":null}"))
                .andExpect(status().isOk());
        verify(collections).addToCollection(eq(7), eq(articleUid),
                argThat(request -> request.isFolderSpecified() && request.getFolderId() == null));
    }

    @Test
    void folderCreationUses201AndDoesNotExposeInternalId() throws Exception {
        var folderUid = UUID.randomUUID();
        when(folders.create(7, "Folder"))
                .thenReturn(new CollectionFolderResponse(folderUid, "Folder", Instant.now(), Instant.now()));

        mvc.perform(post("/api/user/collection-folders").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Folder\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.folderId").value(folderUid.toString()))
                .andExpect(jsonPath("$.id").doesNotExist());
    }

    @Test
    void invalidPaginationIsRejectedBeforeCallingService() throws Exception {
        for (var parameter : List.of(Map.entry("page", "-1"), Map.entry("page", "invalid"),
                Map.entry("page", "2147483648"), Map.entry("size", "0"), Map.entry("size", "101"),
                Map.entry("size", "invalid"), Map.entry("size", ""), Map.entry("sort", "name,wrong"),
                Map.entry("sort", "name,desc,extra"), Map.entry("sort", ",desc"))) {
            for (String endpoint : List.of("likes", "collections", "collection-folders", "history")) {
                mvc.perform(get("/api/user/" + endpoint).param(parameter.getKey(), parameter.getValue()))
                        .andExpect(status().isBadRequest());
            }
        }
        verifyNoInteractions(likes, collections, folders, history);
    }

    @Test
    void likesExposeOnlyAddDeleteAndPaginatedList() throws Exception {
        when(likes.add(7, articleUid)).thenReturn(new LikeStateResponse(articleUid, true, Instant.now()));
        when(likes.list(eq(7), any())).thenAnswer(invocation -> Page.empty(invocation.getArgument(1)));

        mvc.perform(post("/api/user/likes/{articleId}", articleUid))
                .andExpect(status().isOk()).andExpect(jsonPath("$.liked").value(true));
        mvc.perform(delete("/api/user/likes/{articleId}", articleUid)).andExpect(status().isOk());
        mvc.perform(get("/api/user/likes").param("page", "1").param("size", "5"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.number").value(1))
                .andExpect(jsonPath("$.size").value(5));
    }

    @Test
    void allBehaviorListsKeepTheirOriginalDefaultsAndSortFields() throws Exception {
        when(likes.list(eq(7), any())).thenAnswer(invocation -> Page.empty(invocation.getArgument(1)));
        when(collections.listCollections(eq(7), isNull(), any()))
                .thenAnswer(invocation -> Page.empty(invocation.getArgument(2)));
        when(folders.list(eq(7), any())).thenAnswer(invocation -> Page.empty(invocation.getArgument(1)));
        when(history.listHistory(eq(7), any())).thenAnswer(invocation -> Page.empty(invocation.getArgument(1)));
        for (String endpoint : List.of("likes", "collections", "collection-folders", "history")) {
            mvc.perform(get("/api/user/" + endpoint)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.number").value(0)).andExpect(jsonPath("$.size").value(20));
        }
        verify(likes).list(eq(7), argThat(page -> defaultPage(page, "likedAt")));
        verify(collections).listCollections(eq(7), isNull(), argThat(page -> defaultPage(page, "collectedAt")));
        verify(folders).list(eq(7), argThat(page -> defaultPage(page, "createdAt")));
        verify(history).listHistory(eq(7), argThat(page -> defaultPage(page, "readAt")));
    }

    @Test
    void folderListsKeepMultipleSortOrdersAndExplicitPagination() throws Exception {
        when(folders.list(eq(7), any())).thenAnswer(invocation -> Page.empty(invocation.getArgument(1)));
        mvc.perform(get("/api/user/collection-folders").param("page", "2").param("size", "5")
                        .param("sort", "name", "createdAt,desc"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.number").value(2))
                .andExpect(jsonPath("$.size").value(5));
        verify(folders).list(eq(7), argThat(page -> page.getPageNumber() == 2 && page.getPageSize() == 5
                && page.getSort().stream().count() == 2 && page.getSort().getOrderFor("name").isAscending()
                && page.getSort().getOrderFor("createdAt").isDescending()));
    }

    private boolean defaultPage(Pageable page, String field) {
        return page.getPageNumber() == 0 && page.getPageSize() == 20
                && page.getSort().getOrderFor(field) != null && page.getSort().getOrderFor(field).isDescending();
    }
}
