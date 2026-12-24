package com.rem.backend.accountingmanagement.repos;

import com.rem.backend.accountingmanagement.entity.JournalEntry;
import com.rem.backend.enums.JournalEntryStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface JournalEntryRepository extends JpaRepository<JournalEntry, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from JournalEntry j where j.id = :id")
    Optional<JournalEntry> findByIdForUpdate(@Param("id") long id);
    boolean existsByReversedByJournalId(Long journalId);
    @Modifying
    @Query("update JournalEntry j set j.reversedByJournalId = :reversalId " +
            "where j.id = :id and j.organizationId = :organizationId " +
            "and j.status = com.rem.backend.enums.JournalEntryStatus.POSTED " +
            "and j.reversedByJournalId is null")
    int markReversedIfUnreversed(@Param("id") long id, @Param("reversalId") long reversalId,
                                 @Param("organizationId") long organizationId);
    List<JournalEntry> findAllByOrganizationId(long organizationId);
    List<JournalEntry> findAllByOrganizationIdAndStatus(long organizationId, JournalEntryStatus status);
    List<JournalEntry> findAllByOrganizationIdAndCreatedDateBetween(long organizationId, LocalDateTime startDate, LocalDateTime endDate);
    List<JournalEntry> findAllByOrganizationIdAndReferenceTypeAndAdditionalReferenceId(
            long organizationId, String referenceType, Long additionalReferenceId);
    boolean existsByOrganizationIdAndReferenceTypeAndAdditionalReferenceId(
            long organizationId, String referenceType, Long additionalReferenceId);
    List<JournalEntry> findAllByOrganizationIdAndExpenseId(long organizationId, Long expenseId);
    List<JournalEntry> findAllByOrganizationIdAndReferenceTypeAndDescriptionEndingWith(
            long organizationId, String referenceType, String description);
    List<JournalEntry> findAllByOrganizationIdAndBookingIdAndStatus(
            long organizationId, Long bookingId, JournalEntryStatus status);
    boolean existsByOrganizationIdAndBookingIdAndReferenceTypeAndStatus(
            long organizationId, Long bookingId, String referenceType, JournalEntryStatus status);
    boolean existsByOrganizationIdAndReferenceTypeAndAdditionalReferenceIdAndStatus(
            long organizationId, String referenceType, Long additionalReferenceId, JournalEntryStatus status);
}
