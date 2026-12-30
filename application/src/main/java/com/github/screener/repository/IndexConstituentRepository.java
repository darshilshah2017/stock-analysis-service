package com.github.screener.repository;

import com.github.screener.entity.IndexConstituent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface IndexConstituentRepository
        extends JpaRepository<IndexConstituent, IndexConstituent.IndexConstituentId> {

    List<IndexConstituent> findByIdIndexIdAndValidToIsNull(Integer indexId);

    // Transaction-scoped advisory lock rather than FOR UPDATE on the index row, which would block
    // concurrent FK inserts (FOR KEY SHARE) into tables referencing the index. Released on commit/rollback.
    @Query(value = "SELECT true FROM pg_advisory_xact_lock(CAST(:indexId AS bigint))", nativeQuery = true)
    Boolean lockMembershipOfIndex(Integer indexId);
}
