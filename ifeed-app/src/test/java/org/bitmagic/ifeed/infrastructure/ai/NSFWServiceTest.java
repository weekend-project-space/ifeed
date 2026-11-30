package org.bitmagic.ifeed.infrastructure.ai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneModel;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneAnswer;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneRequest;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneResponse;
import org.bitmagic.ifeed.infrastructure.ai.systemone.SystemOneUsage;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NSFWServiceTest {

    private final NSFWService service = new NSFWService(null);

    @ParameterizedTest
    @CsvSource({"0.0, false", "0.49, false", "0.5, true", "0.94, true", "1.0, true"})
    void assessesActualTextWithSystemOne(double score, boolean expected) {
        SystemOneModel model = mock(SystemOneModel.class);
        when(model.call(any())).thenReturn(new SystemOneResponse("jev",
                Map.of("nsfw", new SystemOneAnswer.Noul(score)), new SystemOneUsage(12, 0)));

        assertEquals(expected, new NSFWService(model).isNSFW("  需要评估的文章标题  "));

        var request = ArgumentCaptor.forClass(SystemOneRequest.class);
        verify(model).call(request.capture());
        assertEquals("需要评估的文章标题", request.getValue().state());
        assertEquals(1, request.getValue().questions().size());
        assertTrue(request.getValue().questions().get("nsfw").instructions().contains("NSFW"));
    }

    @Test
    void blankInputDoesNotCallModelAndLongInputIsBounded() {
        SystemOneModel model = mock(SystemOneModel.class);
        NSFWService textService = new NSFWService(model);
        assertFalse(textService.isNSFW((String) null));
        assertFalse(textService.isNSFW("  "));
        verifyNoInteractions(model);
        when(model.call(any())).thenReturn(new SystemOneResponse("jev",
                Map.of("nsfw", new SystemOneAnswer.Noul(0.1)), new SystemOneUsage(12, 0)));

        assertFalse(textService.isNSFW("文".repeat(1000)));

        var request = ArgumentCaptor.forClass(SystemOneRequest.class);
        verify(model).call(request.capture());
        assertEquals(500, request.getValue().state().length());
    }

    @Test
    void modelFailurePropagatesInsteadOfTreatingContentAsSafe() {
        SystemOneModel model = mock(SystemOneModel.class);
        when(model.call(any())).thenThrow(new IllegalStateException("unavailable"));

        assertThrows(IllegalStateException.class, () -> new NSFWService(model).isNSFW("文章标题"));
    }

    @Test
    void recognizesConfiguredUrls() {
        List.of(
                "https://javdb.com/",
                "https://www.pornhub.com/",
                "https://www.t66y.com/",
                "https://91porn.com/",
                "https://www.141jav.com/",
                "https://www.141ppv.com/",
                "https://xsijishe.com/",
                "https://1fuli.info/",
                "https://fuliba2023.net/",
                "https://xxxclub.to/",
                "https://t.me/sexytoday",
                "https://t.me/xiaojiejiepindao",
                "https://rsshub.rssforever.com/javdb/"
        ).forEach(url -> assertTrue(service.isNSFW(List.of(url)), url));
    }

    @Test
    void recognizesWwwHostsAndNestedPaths() {
        assertTrue(service.isNSFW(List.of("https://www.javdb.com/post/1")));
        assertTrue(service.isNSFW(List.of("HTTPS://T.ME/SEXYTODAY/123")));
        assertTrue(service.isNSFW(List.of("https://rsshub.rssforever.com/javdb/actor/1")));
    }

    @Test
    void ignoresUnrelatedAndMalformedUrls() {
        assertFalse(service.isNSFW((List<String>) null));
        assertFalse(service.isNSFW(List.of()));
        assertFalse(service.isNSFW(List.of("https://example.com/", "not a url")));
        assertFalse(service.isNSFW(List.of("https://javdb.com.example.org/")));
        assertFalse(service.isNSFW(List.of("https://t.me/unrelated/sexytoday")));
        assertFalse(service.isNSFW(List.of("https://rsshub.rssforever.com/github/")));
    }
}
