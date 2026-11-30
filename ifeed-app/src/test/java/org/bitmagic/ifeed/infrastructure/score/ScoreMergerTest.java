package org.bitmagic.ifeed.infrastructure.score;

import org.bitmagic.ifeed.domain.model.ArticleEnrichment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class ScoreMergerTest {
    @ParameterizedTest
    @CsvSource({"S,S,A", "A,S,A", "S,A,A", "B,S,B", "C,S,B", "D,S,C", "F,S,D"})
    void acceptsHighestContentGradeAndReturnsAnExistingRating(String first, String second, String expected) {
        String result = ScoreMerger.merge(first, second);

        assertThat(result).isEqualTo(expected);
        assertThat(ArticleEnrichment.Rating.valueOf(result)).isNotNull();
    }

    @Test
    void highestEvaluatorScoreCanBeMergedAndUsedByOtherScoringConsumers() {
        String grade = ContentQualityEvaluator.getGrade(0.95);

        assertThat(grade).isEqualTo("S");
        assertThat(ScoreMerger.merge("A", grade)).isEqualTo("A");
        assertThat(ScoreMerger.gradeToScore(" s ")).isEqualTo(1.0);
        assertThat(ScoreMerger.mergeMultiple(new String[]{"S", "A"}, new double[]{0.3, 0.7}))
                .isEqualTo("A");
    }
}
