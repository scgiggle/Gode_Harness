package com.gode.domain.catalog.port;

import com.gode.domain.catalog.model.CatalogProblem.Detail;
import com.gode.domain.catalog.model.CatalogProblem.Snapshot;
import java.util.Optional;

public interface ProblemCatalogStore {
    Snapshot load();
    void replace(Snapshot snapshot);
    Optional<Detail> findDetail(String slug);
    void saveDetail(Detail detail);
}
