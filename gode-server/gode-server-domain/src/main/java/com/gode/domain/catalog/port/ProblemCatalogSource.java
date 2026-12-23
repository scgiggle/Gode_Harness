package com.gode.domain.catalog.port;

import com.gode.domain.catalog.model.CatalogProblem.Detail;
import com.gode.domain.catalog.model.CatalogProblem.Page;

public interface ProblemCatalogSource {
    Page fetchPage(int skip, int limit) throws Exception;
    Detail fetchDetail(String slug) throws Exception;
}
