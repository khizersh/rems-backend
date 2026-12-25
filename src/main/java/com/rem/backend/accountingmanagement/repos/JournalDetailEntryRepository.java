package com.rem.backend.accountingmanagement.repos;

import com.rem.backend.accountingmanagement.entity.JournalDetailEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface JournalDetailEntryRepository extends JpaRepository<JournalDetailEntry, Long> {
    List<JournalDetailEntry> findAllByJournalEntryId(long journalEntryId);
    List<JournalDetailEntry> findAllByChartOfAccountId(long chartOfAccountId);
    void deleteAllByJournalEntryId(long journalEntryId);

    @Query(value = """
            SELECT CAST(COALESCE(SUM(d.debit_amount - d.credit_amount), 0) AS DECIMAL(19,2))
            FROM journal_detail_entry d
            JOIN journal_entry j ON j.id = d.journal_entry_id
            WHERE j.organization_id = :organizationId
              AND j.project_id = :projectId
              AND j.status = 'POSTED'
              AND d.chart_of_account_id = :accountId
              AND (j.reference_type IS NULL OR j.reference_type NOT IN
                   ('UNIT_COST_OF_SALES', 'UNIT_COST_OF_SALES_REVERSAL'))
            """, nativeQuery = true)
    java.math.BigDecimal getCapitalizedProjectBalance(
            @Param("organizationId") long organizationId,
            @Param("projectId") long projectId,
            @Param("accountId") long accountId);
}
