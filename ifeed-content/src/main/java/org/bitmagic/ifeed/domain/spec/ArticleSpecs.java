package org.bitmagic.ifeed.domain.spec;

import org.bitmagic.ifeed.domain.model.Article;
import org.springframework.data.jpa.domain.Specification;

/**
 * @author yangrd
 * @date 2025/10/23
 **/
public interface ArticleSpecs {

    static Specification<Article> noEmbeddingSpec() {
        return (root, query, criteriaBuilder) -> criteriaBuilder.isFalse(root.get("embeddingGenerated"));
    }

    static Specification<Article> noEmbeddingSpec(Long afterId) {
        return noEmbeddingSpec().and((root, query, criteriaBuilder) -> afterId == null
                ? criteriaBuilder.conjunction()
                : criteriaBuilder.greaterThan(root.get("id"), afterId));
    }
}
