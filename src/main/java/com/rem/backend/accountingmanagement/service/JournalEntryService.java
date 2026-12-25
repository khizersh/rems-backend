package com.rem.backend.accountingmanagement.service;

import com.rem.backend.accountingmanagement.repos.AccountGroupRepository;
import com.rem.backend.accountingmanagement.repos.ChartOfAccountRepository;
import com.rem.backend.accountingmanagement.repos.JournalDetailEntryRepository;
import com.rem.backend.accountingmanagement.repos.JournalEntryRepository;
import com.rem.backend.organizationmanagement.entity.OrganizationAccountDetail;
import com.rem.backend.organizationmanagement.enums.TransactionCategory;
import com.rem.backend.dto.orgAccount.TransferFundRequest;
import com.rem.backend.accountingmanagement.entity.AccountGroup;
import com.rem.backend.accountingmanagement.entity.ChartOfAccount;
import com.rem.backend.accountingmanagement.entity.JournalDetailEntry;
import com.rem.backend.accountingmanagement.entity.JournalEntry;
import com.rem.backend.bookingmanagement.entity.Booking;
import com.rem.backend.customermanagement.entity.CustomerAccount;
import com.rem.backend.customermanagement.entity.CustomerPayment;
import com.rem.backend.customermanagement.entity.CustomerPayable;
import com.rem.backend.purchasemanagement.entity.expense.Expense;
import com.rem.backend.organizationmanagement.entity.OrganizationAccount;
import com.rem.backend.projectmanagement.entity.Project;
import com.rem.backend.projectmanagement.entity.ProjectCost;
import com.rem.backend.projectmanagement.entity.ProjectCostPayment;
import com.rem.backend.projectmanagement.entity.UnitCostAllocation;
import com.rem.backend.projectmanagement.enums.ProjectCostPaymentType;
import com.rem.backend.purchasemanagement.repository.GrnItemsRepo;
import com.rem.backend.purchasemanagement.repository.GrnRepo;
import com.rem.backend.purchasemanagement.repository.PurchaseOrderItemRepo;
import com.rem.backend.vendormanagement.entity.VendorAccount;
import com.rem.backend.enums.*;
import com.rem.backend.payrollmanagement.entity.SalarySlip;
import com.rem.backend.propertymanagement.entity.PropertyPayment;
import com.rem.backend.propertymanagement.entity.PropertyPurchase;
import com.rem.backend.propertymanagement.repository.PropertyPurchaseRepo;
import com.rem.backend.purchasemanagement.entity.grn.Grn;
import com.rem.backend.purchasemanagement.entity.grn.GrnItems;
import com.rem.backend.purchasemanagement.entity.purchaseorder.PurchaseOrderItem;
import com.rem.backend.purchasemanagement.entity.vendorinvoice.VendorInvoice;
import com.rem.backend.purchasemanagement.entity.vendorinvoice.VendorInvoiceItem;
import com.rem.backend.purchasemanagement.entity.vendorpayment.VendorPaymentPO;
import com.rem.backend.accountingmanagement.utility.JournalUtilities;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.warehousemanagement.entity.ExpenseItem;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.*;

@Service
@AllArgsConstructor
@Slf4j
public class JournalEntryService {

    private final JournalEntryRepository journalEntryRepository;
    private final JournalDetailEntryRepository journalDetailEntryRepository;
    private final ChartOfAccountRepository chartOfAccountRepository;
    private final PropertyPurchaseRepo propertyPurchaseRepo;
    private final JournalUtilities journalUtilities;
    private final GrnRepo grnRepo;
    private final GrnItemsRepo grnItemsRepo;
    private final PurchaseOrderItemRepo purchaseOrderItemRepo;

    private JournalEntry saveJournalHeader(JournalEntry header) {
        JournalEntry saved = journalEntryRepository.save(header);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void beforeCommit(boolean readOnly) {
                if (saved.getStatus() == JournalEntryStatus.POSTED) {
                    validatePostedJournal(saved);
                }
            }
            });
        }
        return saved;
    }

    private void validatePostedJournal(JournalEntry journal) {
        if (journal.getOrganizationId() <= 0) {
            throw new IllegalStateException("Posted journal must belong to an organization");
        }
        List<JournalDetailEntry> details = journalDetailEntryRepository.findAllByJournalEntryId(journal.getId());
        if (details.size() < 2) {
            throw new IllegalStateException("Posted journal must contain at least two details: " + journal.getId());
        }
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        for (JournalDetailEntry detail : details) {
            double lineDebit = detail.getDebitAmount();
            double lineCredit = detail.getCreditAmount();
            if (!Double.isFinite(lineDebit) || !Double.isFinite(lineCredit)
                    || lineDebit < 0 || lineCredit < 0
                    || (lineDebit > 0) == (lineCredit > 0)) {
                throw new IllegalStateException("Invalid detail in journal " + journal.getId());
            }
            ChartOfAccount account = chartOfAccountRepository.findById(detail.getChartOfAccountId())
                    .orElseThrow(() -> new IllegalStateException(
                            "Journal account not found: " + detail.getChartOfAccountId()));
            AccountGroup group = account.getAccountGroup();
            if (account.getStatus() != AccountStatus.ACTIVE || account.getOrganization() == null
                    || account.getOrganization().getOrganizationId() != journal.getOrganizationId()
                    || group == null || group.getOrganization() == null
                    || group.getOrganization().getOrganizationId() != journal.getOrganizationId()
                    || group.getAccountCategory() == null
                    || group.getAccountCategory().getOrganization() == null
                    || group.getAccountCategory().getOrganization().getOrganizationId() != journal.getOrganizationId()
                    || group.getAccountCategory().getAccountType() == null) {
                throw new IllegalStateException("Journal account and hierarchy must be active and belong to the organization: "
                        + detail.getChartOfAccountId());
            }
            debit = debit.add(BigDecimal.valueOf(lineDebit));
            credit = credit.add(BigDecimal.valueOf(lineCredit));
        }
        if (debit.compareTo(credit) != 0) {
            throw new IllegalStateException("Journal is not balanced: " + journal.getId()
                    + ", debit " + debit + ", credit " + credit);
        }
    }

    @Transactional
    public void createJournalEntryForProjectCost(ProjectCost cost, String loggedInUser) {
        BigDecimal total = cost.getTotalAmount();
        BigDecimal paid = cost.getPaidAmount();
        BigDecimal pending = cost.getPendingAmount();
        ChartOfAccount construction = journalUtilities.constructionInventory(cost.getOrganizationId());
        ChartOfAccount payable = null;
        ChartOfAccount bank = null;

        if (paid.signum() > 0) {
            if (cost.getOrganizationAccountId() == null) {
                throw new IllegalArgumentException("Organization account is required for immediate payments.");
            }
            bank = findBankAccount(cost.getOrganizationAccountId(), cost.getOrganizationId());
        }
        if (pending.signum() > 0) {
            payable = journalUtilities.vendorPayable(cost.getOrganizationId());
        }

        JournalEntry header = projectCostJournalHeader(cost, "PROJECT_COST", cost.getId(),
                cost.getOrganizationAccountId(), loggedInUser, "Project cost: " + cost.getTitle());
        List<JournalDetailEntry> details = new ArrayList<>();
        addProjectCostDetail(details, header, construction.getId(), total, BigDecimal.ZERO,
                "Project cost capitalization");
        if (paid.signum() > 0) {
            addProjectCostDetail(details, header, bank.getId(), BigDecimal.ZERO, paid,
                    "Immediate project cost payment");
        }
        if (pending.signum() > 0) {
            addProjectCostDetail(details, header, payable.getId(), BigDecimal.ZERO, pending,
                    cost.getPaymentType() == ProjectCostPaymentType.PDC ? "Project cost PDC payable" : "Project cost payable");
        }
        saveProjectCostJournalDetails(header, details, total);
    }

    public void validateProjectCostBankAccount(long organizationAccountId, long organizationId) {
        findBankAccount(organizationAccountId, organizationId);
    }

    @Transactional
    public void createJournalEntryForProjectCostPayment(
            ProjectCost cost, ProjectCostPayment payment, String loggedInUser) {
        createProjectCostSettlementJournal(cost, payment, "PROJECT_COST_PAYMENT", loggedInUser);
    }

    @Transactional
    public void createJournalEntryForProjectCostPdcClearing(
            ProjectCost cost, ProjectCostPayment payment, String loggedInUser) {
        createProjectCostSettlementJournal(cost, payment, "PROJECT_COST_PDC_CLEARING", loggedInUser);
    }

    private void createProjectCostSettlementJournal(
            ProjectCost cost, ProjectCostPayment payment, String referenceType, String loggedInUser) {
        if (payment.getAmount() == null || payment.getAmount().signum() <= 0) {
            throw new IllegalArgumentException("Project cost payment amount must be greater than zero.");
        }
        ChartOfAccount payable = journalUtilities.vendorPayable(cost.getOrganizationId());
        ChartOfAccount bank = findBankAccount(payment.getOrganizationAccountId(), cost.getOrganizationId());
        JournalEntry header = projectCostJournalHeader(cost, referenceType, payment.getId(),
                payment.getOrganizationAccountId(), loggedInUser, "Project cost payment for cost #" + cost.getId());
        List<JournalDetailEntry> details = new ArrayList<>();
        addProjectCostDetail(details, header, payable.getId(), payment.getAmount(), BigDecimal.ZERO,
                "Settle project cost payable");
        addProjectCostDetail(details, header, bank.getId(), BigDecimal.ZERO, payment.getAmount(),
                "Project cost bank payment");
        saveProjectCostJournalDetails(header, details, payment.getAmount());
    }

    @Transactional
    public void reverseJournalEntryForProjectCost(ProjectCost cost, String loggedInUser) {
        List<JournalEntry> originals = journalEntryRepository
                .findAllByOrganizationIdAndReferenceTypeAndAdditionalReferenceId(
                        cost.getOrganizationId(), "PROJECT_COST", cost.getId());
        if (originals.isEmpty()) {
            throw new IllegalStateException("Original project cost journal was not found.");
        }
        if (!journalEntryRepository.findAllByOrganizationIdAndReferenceTypeAndAdditionalReferenceId(
                cost.getOrganizationId(), "PROJECT_COST_REVERSAL", cost.getId()).isEmpty()) {
            throw new IllegalStateException("Project cost journal has already been reversed.");
        }
        JournalEntry original = originals.get(0);
        reversePostedJournal(original.getId(), cost.getOrganizationId(), "PROJECT_COST_REVERSAL",
                "Reversal of project cost #" + cost.getId(), loggedInUser);
    }

    private JournalEntry projectCostJournalHeader(
            ProjectCost cost, String referenceType, Long referenceId, Long organizationAccountId,
            String loggedInUser, String description) {
        JournalEntry header = new JournalEntry();
        header.setOrganizationId(cost.getOrganizationId());
        header.setProjectId(cost.getProjectId());
        header.setVendorId(cost.getVendorId());
        header.setOrganizationAccountId(organizationAccountId);
        header.setReferenceType(referenceType);
        header.setAdditionalReferenceId(referenceId);
        header.setDescription(description);
        header.setCreatedDate(LocalDateTime.now());
        header.setStatus(JournalEntryStatus.POSTED);
        header.setCreatedBy(loggedInUser);
        return saveJournalHeader(header);
    }

    private void addProjectCostDetail(
            List<JournalDetailEntry> details, JournalEntry header, long accountId,
            BigDecimal debit, BigDecimal credit, String description) {
        if (debit.signum() == 0 && credit.signum() == 0) {
            return;
        }
        JournalDetailEntry detail = new JournalDetailEntry();
        detail.setJournalEntryId(header.getId());
        detail.setChartOfAccountId(accountId);
        detail.setDebitAmount(debit.doubleValue());
        detail.setCreditAmount(credit.doubleValue());
        detail.setDescription(description);
        details.add(detail);
    }

    private void saveProjectCostJournalDetails(
            JournalEntry header, List<JournalDetailEntry> details, BigDecimal expectedTotal) {
        BigDecimal debit = details.stream().map(d -> BigDecimal.valueOf(d.getDebitAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal credit = details.stream().map(d -> BigDecimal.valueOf(d.getCreditAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (debit.subtract(credit).abs().compareTo(new BigDecimal("0.01")) > 0
                || debit.subtract(expectedTotal).abs().compareTo(new BigDecimal("0.01")) > 0) {
            throw new IllegalStateException("Project cost journal is not balanced.");
        }
        for (JournalDetailEntry detail : details) {
            journalDetailEntryRepository.save(detail);
        }
    }


    @Transactional
    public void createJournalEntryForExpense(Expense expense, OrganizationAccount organizationAccount, String loggedInUser) {
        if (expense.getPaymentType() == PaymentType.CHEQUE) {
            createChequeExpenseJournal(expense, organizationAccount, loggedInUser);
            return;
        }
        createExpenseJournal(expense, organizationAccount, loggedInUser, "EXPENSE");
    }

    private void createChequeExpenseJournal(Expense expense, OrganizationAccount organizationAccount, String loggedInUser) {
        boolean cleared = expense.getPaymentStatus() == PaymentStatus.PAID;
        double amount = cleared ? expense.getAmountPaid() : expense.getTotalAmount();
        if (!Double.isFinite(amount) || amount <= 0) {
            throw new IllegalArgumentException("Invalid cheque expense amount");
        }
        ChartOfAccount debitAccount = cleared
                ? journalUtilities.vendorPayable(expense.getOrganizationId())
                : expenseDebitAccount(expense, loggedInUser);
        ChartOfAccount creditAccount = cleared
                ? findBankAccount(organizationAccount.getId(), expense.getOrganizationId())
                : journalUtilities.vendorPayable(expense.getOrganizationId());

        JournalEntry journalEntry = expenseJournalHeader(expense, organizationAccount, loggedInUser,
                cleared ? "EXPENSE_CHEQUE_PAYMENT" : "EXPENSE");
        journalEntry.setDescription(cleared ? "PDC Clearing: Vendor# = " + expense.getVendorName()
                : "Expense: " + expense.getExpenseTitle());
        journalEntry = saveJournalHeader(journalEntry);
        validateAndSave(List.of(
                buildEntry(journalEntry.getId(), debitAccount.getId(), amount, 0),
                buildEntry(journalEntry.getId(), creditAccount.getId(), 0, amount)), amount, amount);
    }

    private ChartOfAccount expenseDebitAccount(Expense expense, String loggedInUser) {
        ChartOfAccount account = expense.getExpenseType() == ExpenseType.CONSTRUCTION
                ? journalUtilities.constructionInventory(expense.getOrganizationId())
                : journalUtilities.findChartOfAccount(expense, loggedInUser);
        if (account == null) {
            throw new IllegalArgumentException("No valid expense account was found");
        }
        return account;
    }

    private JournalEntry expenseJournalHeader(Expense expense, OrganizationAccount organizationAccount,
                                               String loggedInUser, String referenceType) {
        JournalEntry entry = new JournalEntry();
        entry.setOrganizationId(expense.getOrganizationId());
        entry.setCreatedDate("EXPENSE_UPDATE".equals(referenceType) || expense.getCreatedDate() == null
                ? LocalDateTime.now() : expense.getCreatedDate());
        entry.setReferenceType(referenceType);
        entry.setExpenseId(expense.getId());
        entry.setOrganizationAccountId(organizationAccount.getId());
        entry.setVendorId(expense.getVendorAccountId());
        entry.setProjectId(expense.getProjectId());
        entry.setUnitId(expense.getUnitId());
        entry.setStatus(JournalEntryStatus.POSTED);
        entry.setCreatedBy(loggedInUser);
        return entry;
    }

    private void createExpenseJournal(Expense expense, OrganizationAccount organizationAccount,
                                      String loggedInUser, String referenceType) {
        double amountPaid = expense.getAmountPaid();
        double creditAmount = expense.getCreditAmount();
        double totalAmount = expense.getTotalAmount();
        if (!Double.isFinite(amountPaid) || !Double.isFinite(creditAmount)
                || !Double.isFinite(totalAmount) || totalAmount <= 0 || amountPaid < 0 || creditAmount < 0
                || Math.abs(amountPaid + creditAmount - totalAmount) > 0.01) {
            throw new IllegalArgumentException("Invalid expense amounts for journal entry");
        }

        ChartOfAccount expenseAccount = expenseDebitAccount(expense, loggedInUser);
        ChartOfAccount bankAccount = amountPaid > 0
                ? findBankAccount(organizationAccount.getId(), expense.getOrganizationId()) : null;
        ChartOfAccount payableAccount = creditAmount > 0
                ? journalUtilities.vendorPayable(expense.getOrganizationId()) : null;

        JournalEntry journalEntry = expenseJournalHeader(expense, organizationAccount, loggedInUser, referenceType);
        journalEntry.setDescription(("EXPENSE_UPDATE".equals(referenceType) ? "Updated expense: " : "Expense: ")
                + expense.getExpenseTitle());
        journalEntry = saveJournalHeader(journalEntry);

        List<JournalDetailEntry> entries = new ArrayList<>();
        entries.add(buildEntry(journalEntry.getId(), expenseAccount.getId(), totalAmount, 0));
        if (bankAccount != null) {
            entries.add(buildEntry(journalEntry.getId(), bankAccount.getId(), 0, amountPaid));
        }
        if (payableAccount != null) {
            entries.add(buildEntry(journalEntry.getId(), payableAccount.getId(), 0, creditAmount));
        }
        validateAndSave(entries, totalAmount, amountPaid + creditAmount);
    }

    @Transactional
    public void reverseJournalEntriesForExpenseUpdate(Expense expense, String loggedInUser) {
        List<JournalEntry> sourceEntries = journalEntryRepository
                .findAllByOrganizationIdAndExpenseId(expense.getOrganizationId(), expense.getId());

        Set<Long> reversedIds = new HashSet<>();
        for (JournalEntry entry : sourceEntries) {
            if ("EXPENSE_UPDATE_REVERSAL".equals(entry.getReferenceType())
                    && entry.getStatus() == JournalEntryStatus.POSTED
                    && entry.getAdditionalReferenceId() != null) {
                reversedIds.add(entry.getAdditionalReferenceId());
            }
        }
        List<JournalEntry> activeEntries = sourceEntries.stream()
                .filter(entry -> "EXPENSE".equals(entry.getReferenceType())
                        || "EXPENSE_CHEQUE_PAYMENT".equals(entry.getReferenceType())
                        || "EXPENSE_PAYMENT".equals(entry.getReferenceType())
                        || "EXPENSE_UPDATE".equals(entry.getReferenceType()))
                .filter(entry -> entry.getStatus() == JournalEntryStatus.POSTED)
                .filter(entry -> !reversedIds.contains(entry.getId()))
                .filter(entry -> entry.getReversedByJournalId() == null)
                .toList();

        for (JournalEntry source : activeEntries) {
            JournalEntry reversal = reversePostedJournal(source.getId(), expense.getOrganizationId(),
                    "EXPENSE_UPDATE_REVERSAL",
                    "Reversal of expense journal entry " + source.getId()
                            + " for expense ID: " + expense.getId(), loggedInUser);
            reversal.setAdditionalReferenceId(source.getId());
        }
    }

    @Transactional
    public void createJournalEntryForExpenseUpdate(
            Expense expense, OrganizationAccount organizationAccount, String loggedInUser) {
        createExpenseJournal(expense, organizationAccount, loggedInUser, "EXPENSE_UPDATE");
    }

    /**
     * Create journal entry for additional expense payment (ExpenseDetail)
     * This is when paying off vendor credit/debt
     * <p>
     * Double-entry bookkeeping:
     * Debit: Accounts Payable - Vendor (reducing liability)
     * Credit: Bank/Cash Account (reducing asset)
     */
    @Transactional
    public void createJournalEntryForExpenseDetail(Expense expense, OrganizationAccount organizationAccount,
                                                   double paymentAmount, String loggedInUser) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            // Create Journal Entry header
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(expense.getOrganizationId());
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("EXPENSE_PAYMENT");
            journalEntry.setExpenseId(expense.getId());
            journalEntry.setOrganizationAccountId(organizationAccount.getId());
            journalEntry.setDescription("Vendor Payment: " + expense.getExpenseTitle() +
                    " - Paying debt to " + expense.getVendorName());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            log.info("Created Journal Entry ID: {} for Expense Payment, Expense ID: {}",
                    journalEntry.getId(), expense.getId());

            // Find or create Chart of Account for Bank/Cash Account
            ChartOfAccount bankAccount = findBankAccount(organizationAccount.getId(), expense.getOrganizationId());

            // Find or create Accounts Payable account for vendor
            ChartOfAccount accountsPayableAccount = journalUtilities.vendorPayable(expense.getOrganizationId());

            // Debit: Accounts Payable (Vendor) - reducing the liability
            JournalDetailEntry debitEntry = new JournalDetailEntry();
            debitEntry.setJournalEntryId(journalEntry.getId());
            debitEntry.setChartOfAccountId(accountsPayableAccount.getId());
            debitEntry.setDebitAmount(paymentAmount);
            debitEntry.setCreditAmount(0.0);
            debitEntry.setDescription("Payment to: " + expense.getVendorName());
            detailEntries.add(debitEntry);
            totalDebit += paymentAmount;

            // Credit: Bank Account - reducing the asset
            JournalDetailEntry creditEntry = new JournalDetailEntry();
            creditEntry.setJournalEntryId(journalEntry.getId());
            creditEntry.setChartOfAccountId(bankAccount.getId());
            creditEntry.setDebitAmount(0.0);
            creditEntry.setCreditAmount(paymentAmount);
            creditEntry.setDescription("Payment from: " + organizationAccount.getName());
            detailEntries.add(creditEntry);
            totalCredit += paymentAmount;

            // Validate double-entry: Debit MUST equal Credit
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Journal Entry imbalance! Debit: " + totalDebit + ", Credit: " + totalCredit);
            }

            // Save all detail entries
            for (JournalDetailEntry entry : detailEntries) {
                journalDetailEntryRepository.save(entry);
                log.info("Saved Journal Detail Entry - COA: {}, Debit: {}, Credit: {}",
                        entry.getChartOfAccountId(), entry.getDebitAmount(), entry.getCreditAmount());
            }

            log.info("Journal Entry {} completed. Total Debit: {}, Total Credit: {}",
                    journalEntry.getId(), totalDebit, totalCredit);

        } catch (Exception e) {
            log.error("Failed to create journal entry for expense payment {}: {}", expense.getId(), e.getMessage(), e);
            throw new RuntimeException("Failed to create journal entry: " + e.getMessage(), e);
        }
    }

    @Transactional
    public void createVendorPaymentJournalEntry(VendorAccount vendorAccount,
                                                OrganizationAccount organizationAccount,
                                                double paymentAmount,
                                                String loggedInUser) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            // Create Journal Entry header
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(vendorAccount.getOrganizationId());
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("VENDOR_PAYMENT");
            journalEntry.setExpenseId(0L);
            journalEntry.setVendorId(vendorAccount.getId());
            journalEntry.setOrganizationAccountId(organizationAccount.getId());
            journalEntry.setDescription("Vendor Payment: " +
                    " - Paying " + vendorAccount.getName());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            log.info("Created Journal Entry ID: {} for Vendor Payment, Vendor ID: {}",
                    journalEntry.getId(), vendorAccount.getId());

            // Get Bank account
            ChartOfAccount bankAccount = findBankAccount(organizationAccount.getId(), vendorAccount.getOrganizationId());
            if (bankAccount == null) throw new RuntimeException("Bank account not found");

            // Get Vendor Payable (AP) account
            ChartOfAccount accountsPayableAccount = journalUtilities
                    .vendorPayable(vendorAccount.getOrganizationId());

            // Debit AP (reduce liability)
            JournalDetailEntry debitAP = new JournalDetailEntry();
            debitAP.setJournalEntryId(journalEntry.getId());
            debitAP.setChartOfAccountId(accountsPayableAccount.getId());
            debitAP.setDebitAmount(paymentAmount);
            debitAP.setCreditAmount(0.0);
            debitAP.setDescription("Payment to vendor: " + vendorAccount.getName());
            detailEntries.add(debitAP);
            totalDebit += paymentAmount;

            // Credit Bank (reduce asset)
            JournalDetailEntry creditBank = new JournalDetailEntry();
            creditBank.setJournalEntryId(journalEntry.getId());
            creditBank.setChartOfAccountId(bankAccount.getId());
            creditBank.setDebitAmount(0.0);
            creditBank.setCreditAmount(paymentAmount);
            creditBank.setDescription("Payment from: " + organizationAccount.getName());
            detailEntries.add(creditBank);
            totalCredit += paymentAmount;

            // Validate double-entry
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Journal Entry imbalance! Debit: " + totalDebit + ", Credit: " + totalCredit);
            }

            // Save entries
            for (JournalDetailEntry entry : detailEntries) {
                journalDetailEntryRepository.save(entry);
                log.info("Saved Journal Detail Entry - COA: {}, Debit: {}, Credit: {}",
                        entry.getChartOfAccountId(), entry.getDebitAmount(), entry.getCreditAmount());
            }

            log.info("Vendor Payment Journal Entry {} completed. Total Debit: {}, Total Credit: {}",
                    journalEntry.getId(), totalDebit, totalCredit);

        } catch (Exception e) {
            log.error("Failed to create vendor payment journal entry for vendor {}: {}", vendorAccount.getId(), e.getMessage(), e);
            throw new RuntimeException("Failed to create vendor payment journal entry: " + e.getMessage(), e);
        }
    }


    @Transactional
    public void createJournalEntryForBooking(Booking booking, String loggedInUser) {
        requireNoBookingJournal(booking, "BOOKING");
        try {

            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            // =========================
            // 1. JOURNAL HEADER
            // =========================
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(booking.getOrganizationId());
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("BOOKING");
            journalEntry.setBookingId(booking.getId());

            journalEntry.setOrganizationAccountId(0l);
            journalEntry.setCustomerId(booking.getCustomerId());
            journalEntry.setProjectId(booking.getProjectId());
            journalEntry.setUnitId(booking.getUnitId());

            journalEntry.setDescription(
                    "Booking created for Customer ID: " + booking.getCustomerId() +
                            " | Unit ID: " + booking.getUnitId() +
                            " | Project ID: " + booking.getProjectId()
            );

            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            log.info("Created Journal Entry ID: {} for Booking ID: {}",
                    journalEntry.getId(), booking.getId());

            // =========================
            // 2. COA FETCH
            // =========================

            ChartOfAccount customerReceivableAccount = journalUtilities.customerReceivable(booking.getOrganizationId());

            ChartOfAccount revenueAccount = journalUtilities.bookingRevenue(booking.getOrganizationId());

            log.info("COA - Receivable: {}, Revenue: {}",
                    customerReceivableAccount.getName(),
                    revenueAccount.getName());

            double amount = booking.getTotalAmount(); // IMPORTANT: must be set before call

            if (!Double.isFinite(amount) || amount <= 0
                    || (booking.getPaymentSchedule() != null
                    && Double.compare(amount, booking.getPaymentSchedule().getTotalAmount()) != 0)) {
                throw new RuntimeException("Booking total amount is invalid");
            }

            // =========================
            // 3. DEBIT - CUSTOMER RECEIVABLE
            // =========================
            JournalDetailEntry debitEntry = new JournalDetailEntry();
            debitEntry.setJournalEntryId(journalEntry.getId());
            debitEntry.setChartOfAccountId(customerReceivableAccount.getId());
            debitEntry.setDebitAmount(amount);
            debitEntry.setCreditAmount(0.0);

            debitEntry.setDescription(
                    "Booking receivable created for Customer ID: " +
                            booking.getCustomerId() +
                            " | Unit ID: " + booking.getUnitId()
            );

            detailEntries.add(debitEntry);
            totalDebit += amount;

            // =========================
            // 4. CREDIT - BOOKING REVENUE
            // =========================
            JournalDetailEntry creditEntry = new JournalDetailEntry();
            creditEntry.setJournalEntryId(journalEntry.getId());
            creditEntry.setChartOfAccountId(revenueAccount.getId());
            creditEntry.setDebitAmount(0.0);
            creditEntry.setCreditAmount(amount);

            creditEntry.setDescription(
                    "Booking revenue recognized for Customer ID: " +
                            booking.getCustomerId() +
                            " | Unit ID: " + booking.getUnitId() +
                            " | Project ID: " + booking.getProjectId()
            );

            detailEntries.add(creditEntry);
            totalCredit += amount;

            // =========================
            // 5. VALIDATION
            // =========================
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException(
                        "Booking Journal Entry imbalance! Debit: " +
                                totalDebit + ", Credit: " + totalCredit
                );
            }

            // =========================
            // 6. SAVE DETAILS
            // =========================
            for (JournalDetailEntry entry : detailEntries) {
                journalDetailEntryRepository.save(entry);

                log.info("Saved Journal Detail Entry - COA: {}, DR: {}, CR: {}",
                        entry.getChartOfAccountId(),
                        entry.getDebitAmount(),
                        entry.getCreditAmount());
            }

            log.info("Booking Journal Entry completed. ID: {}, Amount: {}",
                    journalEntry.getId(), amount);

        } catch (Exception e) {
            log.error("Failed booking journal entry for ID {}: {}",
                    booking.getId(), e.getMessage(), e);

            throw new RuntimeException(
                    "Failed to create booking journal entry: " + e.getMessage(), e
            );
        }
    }

    @Transactional
    public void createJournalEntryForExistingBooking(
            Booking booking,
            double outstandingAmount,
            String loggedInUser
    ) {
        double historicalPaid = booking.getPaidAmount();
        if (booking.getBookingType() != BookingType.EXISTING
                || !Double.isFinite(outstandingAmount) || outstandingAmount < 0
                || !Double.isFinite(historicalPaid) || historicalPaid < 0) {
            throw new IllegalArgumentException("Invalid existing booking opening balance");
        }
        requireNoBookingJournal(booking, "BOOKING_OPENING_BALANCE");
        if (outstandingAmount <= 0) {
            log.info("Existing booking {} has no opening receivable; skipping opening journal entry",
                    booking.getId());
            return;
        }

        try {
            ChartOfAccount customerReceivable =
                    journalUtilities.customerReceivable(booking.getOrganizationId());
            ChartOfAccount ownerEquity =
                    journalUtilities.ownerCapitalEquity(booking.getOrganizationId());

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(booking.getOrganizationId());
            journalEntry.setCreatedDate(LocalDateTime.now());
            journalEntry.setReferenceType("BOOKING_OPENING_BALANCE");
            journalEntry.setBookingId(booking.getId());
            journalEntry.setCustomerId(booking.getCustomerId());
            journalEntry.setProjectId(booking.getProjectId());
            journalEntry.setUnitId(booking.getUnitId());
            journalEntry.setDescription("Opening receivable for existing booking "
                    + booking.getId() + " | Outstanding amount: " + outstandingAmount);
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();
            JournalDetailEntry debitReceivable = new JournalDetailEntry();
            debitReceivable.setJournalEntryId(journalEntry.getId());
            debitReceivable.setChartOfAccountId(customerReceivable.getId());
            debitReceivable.setDebitAmount(outstandingAmount);
            debitReceivable.setCreditAmount(0.0);
            debitReceivable.setDescription("Existing booking receivable, booking ID: " + booking.getId());
            entries.add(debitReceivable);

            JournalDetailEntry creditEquity = new JournalDetailEntry();
            creditEquity.setJournalEntryId(journalEntry.getId());
            creditEquity.setChartOfAccountId(ownerEquity.getId());
            creditEquity.setDebitAmount(0.0);
            creditEquity.setCreditAmount(outstandingAmount);
            creditEquity.setDescription("Opening balance equity, booking ID: " + booking.getId());
            entries.add(creditEquity);

            validateAndSave(entries, outstandingAmount, outstandingAmount);
            log.info("Created opening receivable journal entry {} for booking {} with amount {}",
                    journalEntry.getId(), booking.getId(), outstandingAmount);
        } catch (Exception e) {
            log.error("Failed to create opening receivable journal entry for booking {}: {}",
                    booking.getId(), e.getMessage(), e);
            throw new RuntimeException("Failed to create opening receivable journal entry: "
                    + e.getMessage(), e);
        }
    }

    private void requireNoBookingJournal(Booking booking, String referenceType) {
        if (journalEntryRepository.existsByOrganizationIdAndBookingIdAndReferenceTypeAndStatus(
                booking.getOrganizationId(), booking.getId(), referenceType, JournalEntryStatus.POSTED)) {
            throw new IllegalStateException("A " + referenceType + " journal already exists for booking "
                    + booking.getId());
        }
    }

    private BigDecimal getPreviouslyRecognizedHistoricalRefundLiability(Booking booking) {
        ChartOfAccount refundLiability = journalUtilities.customerRefund(booking.getOrganizationId());
        BigDecimal openingBalance = BigDecimal.ZERO;
        for (JournalEntry source : journalEntryRepository.findAllByOrganizationIdAndBookingIdAndStatus(
                booking.getOrganizationId(), booking.getId(), JournalEntryStatus.POSTED)) {
            if (!"HISTORICAL_REFUND_OPENING".equals(source.getReferenceType())
                    || source.getReversedByJournalId() != null) {
                continue;
            }
            for (JournalDetailEntry detail : journalDetailEntryRepository.findAllByJournalEntryId(source.getId())) {
                if (detail.getChartOfAccountId() == refundLiability.getId()) {
                    openingBalance = openingBalance
                            .add(BigDecimal.valueOf(detail.getCreditAmount()))
                            .subtract(BigDecimal.valueOf(detail.getDebitAmount()));
                }
            }
        }
        if (openingBalance.signum() < 0) {
            throw new IllegalStateException("Historical refund opening balance is invalid; reconcile the journal");
        }
        return openingBalance;
    }


    /**
     * Find or create Chart of Account for Bank/Cash Account
     * This links OrganizationAccount to ChartOfAccount for proper ledger entries
     */
//    private ChartOfAccount findBankAccount(long organizationAccountId, long organizationId) {
//        // Find existing account by name and organization
//
//        Optional<AccountGroup> accountGroup = accountGroupRepository.
//                findByNameAndOrganization_OrganizationId("bank/cash", organizationId);
//
//        Optional<ChartOfAccount> existingAccount = chartOfAccountRepository
//                .findAllByOrganization_OrganizationId(organizationId)
//                .stream()
//                .filter(coa -> coa.getOrganizationAccountId() != null && coa.getOrganizationAccountId() == organizationAccountId
//                        && coa.getStatus() == AccountStatus.ACTIVE && coa.getAccountGroup().getId() ==
//                        accountGroup.get().getId())
//                .findFirst();
//
//        return existingAccount.orElse(null);
//
//    }

    private ChartOfAccount findBankAccount(long organizationAccountId, long organizationId) {
        List<ChartOfAccount> bankAccounts = chartOfAccountRepository
                .findAllByOrganization_OrganizationIdAndOrganizationAccountIdAndStatusAndAccountGroup_NameIgnoreCase(
                        organizationId,
                        organizationAccountId,
                        AccountStatus.ACTIVE,
                        "Bank/Cash"
                );
        if (bankAccounts.isEmpty()) {
            throw new IllegalStateException(
                    "Active bank COA not found for organization account: " + organizationAccountId);
        }
        if (bankAccounts.size() > 1) {
            throw new IllegalStateException(
                    "Multiple active bank COAs found for organization account " + organizationAccountId
                            + " in organization " + organizationId);
        }
        return bankAccounts.get(0);
    }

    /**
     * Journal Entry for Customer Payment Installment
     * <p>
     * DR Bank / Cash
     * CR Booking Liability
     */
    @Transactional
    public void createJournalEntryForCustomerPayment(
            CustomerAccount customerAccount,
            CustomerPayment customerPayment,
            List<OrganizationAccountDetail> organizationAccountDetails,
            Long unitId,
            Long bookingId,
            String loggedInUser
    ) {
        createJournalEntryForCustomerPayment(customerAccount, customerPayment, organizationAccountDetails,
                unitId, bookingId, loggedInUser, customerPayment.getPaidDate());
    }

    @Transactional
    public void createJournalEntryForCustomerPayment(
            CustomerAccount customerAccount,
            CustomerPayment customerPayment,
            List<OrganizationAccountDetail> organizationAccountDetails,
            Long unitId,
            Long bookingId,
            String loggedInUser,
            LocalDateTime journalDate
    ) {
        createJournalEntryForCustomerPayment(customerAccount, customerPayment, organizationAccountDetails,
                unitId, bookingId, loggedInUser, journalDate, customerPayment.getAmount());
    }

    @Transactional
    public void createJournalEntryForCustomerPayment(
            CustomerAccount customerAccount,
            CustomerPayment customerPayment,
            List<OrganizationAccountDetail> organizationAccountDetails,
            Long unitId,
            Long bookingId,
            String loggedInUser,
            LocalDateTime journalDate,
            double amount
    ) {

        try {

            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            long organizationId = customerAccount.getCustomer().getOrganizationId();
            if (!Double.isFinite(amount) || amount <= 0) {
                throw new IllegalArgumentException("Customer receipt amount must be positive");
            }

            // Customer Receivable account
            ChartOfAccount customerReceivableAccount = journalUtilities.customerReceivable(organizationId);

            // =========================
            // CASE 1: No bank account selected (null or empty)
            // =========================
            if (organizationAccountDetails == null || organizationAccountDetails.isEmpty()) {

                JournalEntry journalEntry = new JournalEntry();
                journalEntry.setOrganizationId(organizationId);
                journalEntry.setCreatedDate(journalDate);
                journalEntry.setReferenceType(TransactionCategory.CUSTOMER_PAYMENT.name());
                journalEntry.setAdditionalReferenceId(customerPayment.getId());
                journalEntry.setOrganizationAccountId(0L);
                journalEntry.setUnitId(unitId);
                journalEntry.setBookingId(bookingId);
                journalEntry.setCustomerId(customerAccount.getCustomer().getCustomerId());
                journalEntry.setProjectId(customerAccount.getProject().getProjectId());
                journalEntry.setDescription("Customer payment received (no bank account). Payment ID: " + customerPayment.getId());
                journalEntry.setStatus(JournalEntryStatus.POSTED);
                journalEntry.setCreatedBy(loggedInUser);
                journalEntry = saveJournalHeader(journalEntry);

                // Debit: Undeposited Funds / Suspense
                ChartOfAccount undepositedAccount = journalUtilities.undepositedFunds(organizationId);

                JournalDetailEntry debitEntry = new JournalDetailEntry();
                debitEntry.setJournalEntryId(journalEntry.getId());
                debitEntry.setChartOfAccountId(undepositedAccount.getId());
                debitEntry.setDebitAmount(amount);
                debitEntry.setCreditAmount(0.0);
                debitEntry.setDescription("Customer payment received (undeposited) for Booking ID: " + bookingId);
                detailEntries.add(debitEntry);
                totalDebit += amount;

                // Credit: Customer Receivable
                JournalDetailEntry creditEntry = new JournalDetailEntry();
                creditEntry.setJournalEntryId(journalEntry.getId());
                creditEntry.setChartOfAccountId(customerReceivableAccount.getId());
                creditEntry.setDebitAmount(0.0);
                creditEntry.setCreditAmount(amount);
                creditEntry.setDescription("Customer receivable reduced for Booking ID: " + bookingId);
                detailEntries.add(creditEntry);
                totalCredit += amount;

                validateAndSave(detailEntries, totalDebit, totalCredit);

                log.info("Customer Payment Journal Entry (no bank) completed: {}", journalEntry.getId());
                return;
            }

            // =========================
            // CASE 2: One or more bank accounts selected
            // =========================
            OrganizationAccountDetail firstDetail = organizationAccountDetails.get(0);

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(organizationId);
            journalEntry.setCreatedDate(journalDate);
            journalEntry.setReferenceType(TransactionCategory.CUSTOMER_PAYMENT.name());
            journalEntry.setAdditionalReferenceId(customerPayment.getId());
            journalEntry.setOrganizationAccountId(firstDetail.getOrganizationAcctId());
            journalEntry.setUnitId(unitId);
            journalEntry.setProjectId(firstDetail.getProjectId());
            journalEntry.setBookingId(bookingId);
            journalEntry.setCustomerId(customerAccount.getCustomer().getCustomerId());
            journalEntry.setDescription("Customer payment received. Payment ID: " + customerPayment.getId());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            log.info("Journal Entry created: {}", journalEntry.getId());

            // Debit each bank account
            for (OrganizationAccountDetail detail : organizationAccountDetails) {
                ChartOfAccount bankAccount = findBankAccount(detail.getOrganizationAcctId(), organizationId);
                if (bankAccount == null) {
                    throw new RuntimeException("Bank account not found for org account ID: " + detail.getOrganizationAcctId());
                }

                double entryAmount = detail.getAmount();

                JournalDetailEntry debitEntry = new JournalDetailEntry();
                debitEntry.setJournalEntryId(journalEntry.getId());
                debitEntry.setChartOfAccountId(bankAccount.getId());
                debitEntry.setDebitAmount(entryAmount);
                debitEntry.setCreditAmount(0.0);
                debitEntry.setDescription("Customer payment received in bank for Booking ID: " + bookingId);
                detailEntries.add(debitEntry);
                totalDebit += entryAmount;
            }

            // Credit: Customer Receivable (full amount)
            JournalDetailEntry creditEntry = new JournalDetailEntry();
            creditEntry.setJournalEntryId(journalEntry.getId());
            creditEntry.setChartOfAccountId(customerReceivableAccount.getId());
            creditEntry.setDebitAmount(0.0);
            creditEntry.setCreditAmount(amount);
            creditEntry.setDescription("Customer receivable reduced for Booking ID: " + bookingId);
            detailEntries.add(creditEntry);
            totalCredit += amount;

            // Validate and save
            validateAndSave(detailEntries, totalDebit, totalCredit);

            log.info("Customer Payment Journal Entry completed: {}", journalEntry.getId());

        } catch (Exception e) {
            log.error("Failed Customer Payment Journal Entry: {}", e.getMessage(), e);
            throw new RuntimeException("Customer Payment Journal failed: " + e.getMessage(), e);
        }
    }


    @Transactional
    public void createJournalEntryForAccountDetail(
            OrganizationAccountDetail entry,
            Long organizationId,
            String loggedInUser) {

        String controlAccount;

    /*
     CREDIT = money going OUT of company account
     DEBIT = money coming IN company account
     */

        if (entry.getTransactionCategory().equals(TransactionCategory.CUSTOMER_PAYMENT)) {
            return;
        }

        if (entry.getTransactionType() == TransactionType.CREDIT) {


            switch (entry.getTransactionCategory()) {

                case REFUND:
                    controlAccount = journalUtilities.customerRefund(organizationId).getName();
                    break;

                case WITHDRAWL:
                    controlAccount = journalUtilities.withdrawlEquity(organizationId).getName();
                    break;

                case CONSTRUCTION:
                    controlAccount = journalUtilities.constructionExpense(organizationId).getName();
                    break;

                case ADJUSTMENT:
                    controlAccount = journalUtilities.adjustmentExpense(organizationId).getName();
                    break;

                case MISCALLENOUS:
                    controlAccount = journalUtilities.miscellaneousExpense(organizationId).getName();
                    break;

                default:
                    return;
            }
            saveJournal(
                    controlAccount,
                    organizationId,
                    TransactionType.DEBIT,
                    entry,
                    loggedInUser
            );

        } else if (entry.getTransactionType() == TransactionType.DEBIT) {

            switch (entry.getTransactionCategory()) {

                case SCRAP_SALE:
                    controlAccount = journalUtilities.scrapIncomeAccount(organizationId).getName();
                    break;

                case OTHER, MISCALLENOUS:
                    controlAccount = journalUtilities.miscellaneousExpense(organizationId).getName();
                    break;

                case ADJUSTMENT:
                    controlAccount = journalUtilities.adjustmentExpense(organizationId).getName();
                    break;

                default:
                    return;
            }

            saveJournal(
                    controlAccount,
                    organizationId,
                    TransactionType.CREDIT,
                    entry,
                    loggedInUser
            );

        }
    }


    // Runs within the caller's transaction (createJournalEntryForAccountDetail is @Transactional).
    // @Transactional on a private method is not proxied by Spring, so it is intentionally omitted here.
    private void saveJournal(
            String controlAccountName,
            long organizationId,
            TransactionType controlAccountType,
            OrganizationAccountDetail organizationAccountDetail,
            String loggedInUser) {


        try{
            ChartOfAccount companyAccount = findBankAccount(organizationAccountDetail.getOrganizationAcctId(), organizationId);
            if (companyAccount == null) {
                throw new RuntimeException("Bank account COA not found for organization account ID: "
                        + organizationAccountDetail.getOrganizationAcctId());
            }

            ChartOfAccount controlAccount = journalUtilities.getChartOfAccount(organizationId,
                    controlAccountName);

    /*
     Step 2: Create Journal Entry (HEADER)
     */

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(organizationId);
            journalEntry.setReferenceType(organizationAccountDetail.getTransactionCategory().name());
            journalEntry.setAdditionalReferenceId(organizationAccountDetail.getId());
            journalEntry.setOrganizationAccountId(organizationAccountDetail.getOrganizationAcctId());
            journalEntry.setDescription(
                    "Adjustment in Account#: "
                            + organizationAccountDetail.getOrganizationAcctId()
                            + (controlAccountType.equals(TransactionType.DEBIT)
                            ? " Increased by "
                            : " Decreased by ")
                            + organizationAccountDetail.getAmount()
            );
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry.setProjectId(organizationAccountDetail.getProjectId());
            journalEntry.setUnitId(0L);
            journalEntry.setCustomerId(organizationAccountDetail.getCustomerId());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            saveJournalHeader(journalEntry);



    /*
     Step 3: Control Account Detail
     */

            JournalDetailEntry controlDetail = new JournalDetailEntry();
            controlDetail.setJournalEntryId(journalEntry.getId());
            controlDetail.setChartOfAccountId(controlAccount.getId());
            controlDetail.setDebitAmount(
                    controlAccountType == TransactionType.DEBIT
                            ? organizationAccountDetail.getAmount()
                            : 0
            );
            controlDetail.setCreditAmount(
                    controlAccountType == TransactionType.CREDIT
                            ? organizationAccountDetail.getAmount()
                            : 0
            );
            journalDetailEntryRepository.save(controlDetail);

    /*
     Step 4: Company Account Detail (OPPOSITE ENTRY)
     */
            JournalDetailEntry companyDetail = new JournalDetailEntry();
            companyDetail.setJournalEntryId(journalEntry.getId());
            companyDetail.setChartOfAccountId(companyAccount.getId());
            companyDetail.setDebitAmount(
                    controlAccountType == TransactionType.CREDIT
                            ? organizationAccountDetail.getAmount()
                            : 0
            );
            companyDetail.setCreditAmount(
                    controlAccountType == TransactionType.DEBIT
                            ? organizationAccountDetail.getAmount()
                            : 0
            );
            journalDetailEntryRepository.save(companyDetail);

        }  catch (Exception e) {
        log.error("Failed Account Adjustment Entry for Booking {}: {}", organizationAccountDetail.getId(), e.getMessage(), e);
        throw new RuntimeException("Failed to create booking update journal entry: " + e.getMessage(), e);
    }



    }

    /** Posts booking price differences against the account used for the original booking credit. */
    @Transactional
    public void createJournalEntryForBookingUpdate(
            Booking booking,
            double oldTotalAmount,
            double newTotalAmount,
            String loggedInUser
    ) {
        if (!Double.isFinite(oldTotalAmount) || !Double.isFinite(newTotalAmount)
                || oldTotalAmount < 0 || newTotalAmount < 0) {
            throw new IllegalArgumentException("Invalid booking amount");
        }
        BigDecimal difference = BigDecimal.valueOf(newTotalAmount).subtract(BigDecimal.valueOf(oldTotalAmount));
        if (difference.signum() == 0) {
            log.info("Booking price unchanged for Booking ID: {}, skipping journal entry.", booking.getId());
            return;
        }

        try {
            double absDiff = difference.abs().doubleValue();
            boolean isPriceIncrease = difference.signum() > 0;

            ChartOfAccount customerReceivableAccount =
                    journalUtilities.customerReceivable(booking.getOrganizationId());

            ChartOfAccount originalCreditAccount = booking.getBookingType() == BookingType.EXISTING
                    ? journalUtilities.ownerCapitalEquity(booking.getOrganizationId())
                    : journalUtilities.bookingRevenue(booking.getOrganizationId());

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(booking.getOrganizationId());
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("BOOKING_UPDATE");
            journalEntry.setBookingId(booking.getId());
            journalEntry.setOrganizationAccountId(0L);
            journalEntry.setCustomerId(booking.getCustomerId());
            journalEntry.setProjectId(booking.getProjectId());
            journalEntry.setUnitId(booking.getUnitId());
            journalEntry.setDescription(
                    "Booking price " + (isPriceIncrease ? "increased" : "decreased") +
                            " by " + absDiff +
                            " | Old: " + oldTotalAmount + " | New: " + newTotalAmount +
                            " | Booking ID: " + booking.getId()
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            if (isPriceIncrease) {
                entries.add(buildEntry(journalEntry.getId(), customerReceivableAccount.getId(), absDiff, 0));
                entries.add(buildEntry(journalEntry.getId(), originalCreditAccount.getId(), 0, absDiff));
            } else {
                entries.add(buildEntry(journalEntry.getId(), originalCreditAccount.getId(), absDiff, 0));
                entries.add(buildEntry(journalEntry.getId(), customerReceivableAccount.getId(), 0, absDiff));
            }

            validateAndSave(entries, absDiff, absDiff);

            log.info("Booking Update Journal Entry completed. ID: {}, Diff: {}, Direction: {}",
                    journalEntry.getId(), absDiff, isPriceIncrease ? "INCREASE" : "DECREASE");

        } catch (Exception e) {
            log.error("Failed Booking Update Journal Entry for Booking {}: {}", booking.getId(), e.getMessage(), e);
            throw new RuntimeException("Failed to create booking update journal entry: " + e.getMessage(), e);
        }
    }




    @Transactional
    public void createJournalEntryForBookingCancellation(
            Long organizationId,
            Booking booking,
            double deposited,
            double totalFees,
            String loggedInUser
    ) {
        createJournalEntryForBookingCancellation(organizationId, booking, deposited, totalFees, null, loggedInUser);
    }

    @Transactional
    public void createJournalEntryForBookingCancellation(
            Long organizationId,
            Booking booking,
            double deposited,
            double totalFees,
            Long customerPayableId,
            String loggedInUser
    ) {
        try {
            if (!Double.isFinite(deposited) || deposited < 0
                    || !Double.isFinite(totalFees) || totalFees < 0) {
                throw new IllegalArgumentException("Invalid cancellation payment or fee amount");
            }
            if (journalEntryRepository.existsByOrganizationIdAndBookingIdAndReferenceTypeAndStatus(
                    organizationId, booking.getId(), "BOOKING_CANCELLATION", JournalEntryStatus.POSTED)) {
                throw new IllegalStateException("Booking cancellation has already been journaled");
            }
            ChartOfAccount customerReceivable =
                    journalUtilities.customerReceivable(organizationId);
            ChartOfAccount originalCredit = booking.getBookingType() == BookingType.EXISTING
                    ? journalUtilities.ownerCapitalEquity(organizationId)
                    : journalUtilities.bookingRevenue(organizationId);
            ChartOfAccount refundLiability = journalUtilities.customerRefund(organizationId);
            if (!Double.isFinite(booking.getPaidAmount()) || booking.getPaidAmount() < 0) {
                throw new IllegalArgumentException("Historical paid amount must be finite and non-negative");
            }
            BigDecimal historicalPaid = booking.getBookingType() == BookingType.EXISTING
                    ? BigDecimal.valueOf(booking.getPaidAmount()) : BigDecimal.ZERO;
            BigDecimal recognizedCredit = BigDecimal.ZERO;
            BigDecimal receivableBalance = BigDecimal.ZERO;
            for (JournalEntry source : journalEntryRepository.findAllByOrganizationIdAndBookingIdAndStatus(
                    organizationId, booking.getId(), JournalEntryStatus.POSTED)) {
                if (source.getReferenceType() != null
                        && Set.of("BOOKING", "BOOKING_OPENING_BALANCE", "BOOKING_UPDATE")
                        .contains(source.getReferenceType())) {
                    if (source.getReversedByJournalId() != null) {
                        throw new IllegalStateException("A booking price journal was reversed; reconcile before cancellation");
                    }
                }
                for (JournalDetailEntry detail : journalDetailEntryRepository.findAllByJournalEntryId(source.getId())) {
                    if (detail.getChartOfAccountId() == originalCredit.getId()) {
                        recognizedCredit = recognizedCredit
                                .add(BigDecimal.valueOf(detail.getCreditAmount()))
                                .subtract(BigDecimal.valueOf(detail.getDebitAmount()));
                    }
                    if (detail.getChartOfAccountId() == customerReceivable.getId()) {
                        receivableBalance = receivableBalance
                                .add(BigDecimal.valueOf(detail.getDebitAmount()))
                                .subtract(BigDecimal.valueOf(detail.getCreditAmount()));
                    }
                }
            }
            BigDecimal paid = BigDecimal.valueOf(deposited);
            BigDecimal fees = BigDecimal.valueOf(totalFees);
            BigDecimal totalPaid = paid.add(historicalPaid);
            BigDecimal refund = totalPaid.subtract(fees);
            if (refund.signum() < 0) {
                throw new IllegalArgumentException("Cancellation fees exceed total paid amount");
            }

            // Preserve prior manual opening-liability journals without reposting their liability.
            BigDecimal previouslyRecognizedHistoricalRefund =
                    booking.getBookingType() == BookingType.EXISTING
                            ? getPreviouslyRecognizedHistoricalRefundLiability(booking)
                            : BigDecimal.ZERO;
            if (previouslyRecognizedHistoricalRefund.compareTo(historicalPaid) > 0) {
                throw new IllegalStateException(
                        "Previously recognized historical refund liability exceeds historical paid; reconcile before cancellation");
            }
            BigDecimal openingEquityAdjustment = historicalPaid.subtract(previouslyRecognizedHistoricalRefund);
            BigDecimal refundLiabilityDelta = refund.subtract(previouslyRecognizedHistoricalRefund);
            BigDecimal cancellationDebits = recognizedCredit.add(openingEquityAdjustment)
                    .add(refundLiabilityDelta.negate().max(BigDecimal.ZERO));
            BigDecimal cancellationCredits = receivableBalance.add(fees)
                    .add(refundLiabilityDelta.max(BigDecimal.ZERO));
            if (cancellationDebits.signum() == 0 && cancellationCredits.signum() == 0) {
                return;
            }
            if (recognizedCredit.signum() < 0 || receivableBalance.signum() < 0
                    || recognizedCredit.compareTo(receivableBalance.add(paid)) != 0
                    || cancellationDebits.compareTo(cancellationCredits) != 0) {
                throw new IllegalStateException(
                        "Booking, receivable and payment journals do not reconcile; reconcile before cancellation");
            }
            if (refund.signum() > 0 && customerPayableId == null) {
                throw new IllegalArgumentException("A refund payable is required for a refundable cancellation");
            }
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(organizationId);
            journalEntry.setReferenceType("BOOKING_CANCELLATION");
            journalEntry.setBookingId(booking.getId());
            journalEntry.setUnitId(booking.getUnitId());
            journalEntry.setProjectId(booking.getProjectId());
            journalEntry.setCustomerId(booking.getCustomerId());
            journalEntry.setAdditionalReferenceId(customerPayableId);
            journalEntry.setDescription("Booking cancelled. ID: " + booking.getId());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);
            List<JournalDetailEntry> entries = new ArrayList<>();
            if (recognizedCredit.signum() > 0) {
                entries.add(buildEntry(journalEntry.getId(), originalCredit.getId(),
                        recognizedCredit.doubleValue(), 0));
            }
            if (openingEquityAdjustment.signum() > 0) {
                ChartOfAccount historicalRefundAdjustment =
                        journalUtilities.historicalCustomerRefundAdjustment(organizationId);
                entries.add(buildEntry(journalEntry.getId(), historicalRefundAdjustment.getId(),
                        openingEquityAdjustment.doubleValue(), 0));
            }
            if (refundLiabilityDelta.signum() < 0) {
                entries.add(buildEntry(journalEntry.getId(), refundLiability.getId(),
                        refundLiabilityDelta.negate().doubleValue(), 0));
            }
            if (receivableBalance.signum() > 0) {
                entries.add(buildEntry(journalEntry.getId(), customerReceivable.getId(),
                        0, receivableBalance.doubleValue()));
            }
            if (fees.signum() > 0) {
                entries.add(buildEntry(journalEntry.getId(),
                        journalUtilities.cancellationRevenue(organizationId).getId(), 0, fees.doubleValue()));
            }
            if (refundLiabilityDelta.signum() > 0) {
                entries.add(buildEntry(journalEntry.getId(),
                        refundLiability.getId(), 0, refundLiabilityDelta.doubleValue()));
            }
            validateAndSave(entries, cancellationDebits.doubleValue(), cancellationCredits.doubleValue());
        } catch (Exception e) {
            throw new RuntimeException(
                    "Booking cancellation journal failed: " + e.getMessage(),
                    e
            );
        }
    }


    @Transactional
    public void createJournalEntryForRefundPayment(
            Long organizationId,
            OrganizationAccountDetail orgAccountDetail,
            double amount,
            CustomerPayable customerPayable,
            String loggedInUser
    ) {
        createJournalEntryForRefundPayment(organizationId, orgAccountDetail, amount,
                customerPayable, null, loggedInUser);
    }

    @Transactional
    public void createJournalEntryForRefundPayment(
            Long organizationId,
            OrganizationAccountDetail orgAccountDetail,
            double amount,
            CustomerPayable customerPayable,
            Long payableDetailId,
            String loggedInUser
    ) {
        if (!Double.isFinite(amount) || amount <= 0) {
            throw new IllegalArgumentException("Refund payment amount must be positive");
        }
        if (payableDetailId != null
                && journalEntryRepository.existsByOrganizationIdAndReferenceTypeAndAdditionalReferenceIdAndStatus(
                        organizationId, "REFUND_PAYMENT", payableDetailId, JournalEntryStatus.POSTED)) {
            throw new IllegalStateException("This refund detail has already been journaled");
        }
        double totalDebit = 0;
        double totalCredit = 0;

        ChartOfAccount bank =
                findBankAccount(orgAccountDetail.getOrganizationAcctId(), organizationId);

        ChartOfAccount refundPayable =
                journalUtilities.customerRefund(organizationId);

        JournalEntry journalEntry = new JournalEntry();
        journalEntry.setOrganizationId(organizationId);
        journalEntry.setReferenceType("REFUND_PAYMENT");
        journalEntry.setBookingId(customerPayable.getBooking().getId());
        journalEntry.setCustomerId(customerPayable.getCustomer().getCustomerId());
        journalEntry.setProjectId(customerPayable.getBooking().getProjectId());
        journalEntry.setUnitId(customerPayable.getBooking().getUnitId());
        journalEntry.setOrganizationAccountId(orgAccountDetail.getOrganizationAcctId());
        journalEntry.setAdditionalReferenceId(payableDetailId);
        journalEntry.setDescription("Refund paid to customer");
        journalEntry.setStatus(JournalEntryStatus.POSTED);
        journalEntry.setCreatedBy(loggedInUser);

        journalEntry = saveJournalHeader(journalEntry);

        List<JournalDetailEntry> entries = new ArrayList<>();

        entries.add(buildEntry(journalEntry.getId(), refundPayable.getId(), amount, 0));
        totalDebit += amount;

        entries.add(buildEntry(journalEntry.getId(), bank.getId(), 0, amount));
        totalCredit += amount;

        validateAndSave(entries, totalDebit, totalCredit);
    }

    @Transactional
    public void createJournalEntryForRefundFeeAdjustment(
            CustomerPayable payable, double oldDeductions, double newDeductions, String loggedInUser) {
        if (!Double.isFinite(oldDeductions) || !Double.isFinite(newDeductions)
                || oldDeductions < 0 || newDeductions < 0) {
            throw new IllegalArgumentException("Invalid refund fee amount");
        }
        BigDecimal delta = BigDecimal.valueOf(newDeductions).subtract(BigDecimal.valueOf(oldDeductions));
        if (delta.signum() == 0) {
            return;
        }
        Booking booking = payable.getBooking();
        long organizationId = booking.getOrganizationId();
        JournalEntry header = new JournalEntry();
        header.setOrganizationId(organizationId);
        header.setReferenceType("REFUND_FEE_ADJUSTMENT");
        header.setBookingId(booking.getId());
        header.setCustomerId(booking.getCustomerId());
        header.setProjectId(booking.getProjectId());
        header.setUnitId(booking.getUnitId());
        header.setAdditionalReferenceId(payable.getId());
        header.setDescription("Refund fee adjustment for payable " + payable.getId());
        header.setStatus(JournalEntryStatus.POSTED);
        header.setCreatedBy(loggedInUser);
        header = saveJournalHeader(header);
        double amount = delta.abs().doubleValue();
        ChartOfAccount refundLiability = journalUtilities.customerRefund(organizationId);
        ChartOfAccount cancellationRevenue = journalUtilities.cancellationRevenue(organizationId);
        List<JournalDetailEntry> details = delta.signum() > 0
                ? List.of(buildEntry(header.getId(), refundLiability.getId(), amount, 0),
                        buildEntry(header.getId(), cancellationRevenue.getId(), 0, amount))
                : List.of(buildEntry(header.getId(), cancellationRevenue.getId(), amount, 0),
                        buildEntry(header.getId(), refundLiability.getId(), 0, amount));
        validateAndSave(details, amount, amount);
    }

    @Transactional
    public void internalFundTransfer(
            long organizationId,
            TransferFundRequest request,
            String loggedInUser) {


        ChartOfAccount fromAccount = findBankAccount(request.getFromAccountId(), organizationId);
        ChartOfAccount toAccount = findBankAccount(request.getToAccountId(), organizationId);


        JournalEntry journalEntry = new JournalEntry();

        journalEntry.setOrganizationId(fromAccount.getOrganization().getOrganizationId());

        journalEntry.setReferenceType("INTERNAL_FUND_TRANSFER");

        journalEntry.setDescription(
                "Fund transferred from " +
                        fromAccount.getName()
                        +
                        " to "
                        +
                        toAccount.getName()
        );

        journalEntry.setStatus(JournalEntryStatus.POSTED);

        journalEntry.setCreatedBy(loggedInUser);

        saveJournalHeader(journalEntry);


        JournalDetailEntry creditEntry = new JournalDetailEntry();

        creditEntry.setJournalEntryId(journalEntry.getId());

        creditEntry.setChartOfAccountId(fromAccount.getId());

        creditEntry.setCreditAmount(request.getAmount());

        creditEntry.setDebitAmount(0);

        creditEntry.setDescription("Fund Transfer Credit");

        journalDetailEntryRepository.save(creditEntry);


        JournalDetailEntry debitEntry = new JournalDetailEntry();

        debitEntry.setJournalEntryId(journalEntry.getId());

        debitEntry.setChartOfAccountId(toAccount.getId());

        debitEntry.setDebitAmount(request.getAmount());

        debitEntry.setCreditAmount(0);

        debitEntry.setDescription("Fund Transfer Debit");

        journalDetailEntryRepository.save(debitEntry);


    }

    /**
     * Opening-balance journal when a new organization bank/cash account is created.
     * <p>
     * Double entry (when {@code totalAmount > 0}):
     * <ul>
     *   <li>DR Bank/Cash COA (asset increases)</li>
     *   <li>CR Owner Equity COA (capital introduced)</li>
     * </ul>
     * Skipped when the account is created with zero opening balance.
     */
    @Transactional
    public void createJournalEntryForOrganizationAccount(
            OrganizationAccount organizationAccount,
            ChartOfAccount bankCoa,
            String loggedInUser) {

        double amount = organizationAccount.getTotalAmount();
        if (amount <= 0) {
            log.info("Org account {} created with zero balance; no opening journal posted",
                    organizationAccount.getId());
            return;
        }

        try {
            long organizationId = organizationAccount.getOrganizationId();
            ChartOfAccount equityAccount = journalUtilities.ownerCapitalEquity(organizationId);

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(organizationId);
            journalEntry.setOrganizationAccountId(organizationAccount.getId());
            journalEntry.setReferenceType("ORGANIZATION_ACCOUNT");
            journalEntry.setDescription(
                    "Opening balance for organization account: "
                            + organizationAccount.getName()
                            + " | A/C: " + organizationAccount.getAccountNo());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            JournalDetailEntry debitEntry = buildEntry(journalEntry.getId(), bankCoa.getId(), amount, 0);
            debitEntry.setDescription("Opening balance – " + bankCoa.getName());
            entries.add(debitEntry);

            JournalDetailEntry creditEntry = buildEntry(journalEntry.getId(), equityAccount.getId(), 0, amount);
            creditEntry.setDescription("Opening balance – owner equity");
            entries.add(creditEntry);

            validateAndSave(entries, amount, amount);

            log.info("Opening balance journal {} posted for org account {} amount {}",
                    journalEntry.getId(), organizationAccount.getId(), amount);

        } catch (Exception e) {
            log.error("Failed opening balance journal for org account {}: {}",
                    organizationAccount.getId(), e.getMessage(), e);
            throw new RuntimeException(
                    "Failed to create opening balance journal entry: " + e.getMessage(), e);
        }
    }

    /**
     * Historical vendor onboarding journal (single controlled AP account {@code LIA-VENDOR-001}
     * with {@code vendor_id} on the journal header for per-vendor traceability).
     * <p>
     * Example: paid = 1000, payable = 500, total purchases = 1500
     * <ul>
     *   <li>DR Construction Inventory — total historical purchases</li>
     *   <li>CR Vendor Payable ({@code LIA-VENDOR-001}) — outstanding payable only</li>
     *   <li>CR Owner Equity — amounts already paid before system go-live (no bank account)</li>
     * </ul>
     * Skipped when both paid and payable are zero.
     */
    @Transactional
    public void createJournalEntryForHistoricalVendor(
            VendorAccount vendorAccount,
            Expense expense,
            String loggedInUser
    ) {

        double amountPaid = vendorAccount.getTotalAmountPaid();
        double payable = vendorAccount.getTotalCreditAmount();

        /*
         * IMPORTANT:
         * amountPaid is treated as historical informational value only.
         * It should NOT create accounting unless it is confirmed vendor advance.
         *
         * Only payable represents current outstanding liability.
         */

        if (payable <= 0) {
            log.info(
                    "Vendor {} created with no opening payable; no journal posted. Historical paid amount: {}",
                    vendorAccount.getId(),
                    amountPaid
            );
            return;
        }

        try {
            long organizationId = vendorAccount.getOrganizationId();

            ChartOfAccount vendorPayable =
                    journalUtilities.vendorPayable(organizationId);

            ChartOfAccount openingBalanceEquity =
                    journalUtilities.openingBalanceEquity(organizationId);

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(organizationId);
            journalEntry.setVendorId(vendorAccount.getId());

            if (expense != null) {
                journalEntry.setExpenseId(expense.getId());
            }

            journalEntry.setReferenceType("VENDOR_OPENING_BALANCE");
            journalEntry.setDescription(
                    "Opening vendor payable for: " + vendorAccount.getName()
                            + " | Opening Payable: " + payable
                            + " | Historical Paid (info only): " + amountPaid
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            double totalDebit = 0;
            double totalCredit = 0;

            // DR Opening Balance Equity
            JournalDetailEntry debitOpeningBalance = buildEntry(
                    journalEntry.getId(),
                    openingBalanceEquity.getId(),
                    payable,
                    0
            );
            debitOpeningBalance.setDescription(
                    "Opening balance adjustment for vendor payable - " + vendorAccount.getName()
            );
            entries.add(debitOpeningBalance);
            totalDebit += payable;

            // CR Vendor Payable
            JournalDetailEntry creditVendorPayable = buildEntry(
                    journalEntry.getId(),
                    vendorPayable.getId(),
                    0,
                    payable
            );
            creditVendorPayable.setDescription(
                    "Opening payable balance - " + vendorAccount.getName()
            );
            entries.add(creditVendorPayable);
            totalCredit += payable;

            validateAndSave(entries, totalDebit, totalCredit);

            log.info(
                    "Opening vendor payable journal {} posted for vendor {} | payable={} | historicalPaidInfoOnly={}",
                    journalEntry.getId(),
                    vendorAccount.getId(),
                    payable,
                    amountPaid
            );

        } catch (Exception e) {
            log.error(
                    "Failed opening vendor payable journal for vendor {}: {}",
                    vendorAccount.getId(),
                    e.getMessage(),
                    e
            );

            throw new RuntimeException(
                    "Failed to create opening vendor payable journal entry: " + e.getMessage(),
                    e
            );
        }
    }

    /**
     * Journal Entry for posting already-received customer payment to organization bank account.
     * For each bank account selected:
     * DR Bank/Cash
     * CR Undeposited Funds (Customer Receivable)
     */
    @Transactional
    public void createJournalEntryForPaymentPosting(
            CustomerAccount customerAccount,
            CustomerPayment customerPayment,
            List<OrganizationAccountDetail> organizationAccountDetails,
            Long unitId,
            Long bookingId,
            String loggedInUser
    ) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            long organizationId = customerAccount.getCustomer().getOrganizationId();

            ChartOfAccount undepositedAccount =
                    journalUtilities.undepositedFunds(organizationId);

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(organizationId);
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("PAYMENT_POSTING");
            journalEntry.setAdditionalReferenceId(customerPayment.getId());
            journalEntry.setOrganizationAccountId(organizationAccountDetails.get(0).getOrganizationAcctId());
            journalEntry.setUnitId(unitId);
            journalEntry.setProjectId(organizationAccountDetails.get(0).getProjectId());
            journalEntry.setBookingId(bookingId);
            journalEntry.setCustomerId(customerAccount.getCustomer().getCustomerId());
            journalEntry.setDescription("Payment posted to bank account. Payment ID: " + customerPayment.getId());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            log.info("Created Journal Entry ID: {} for Payment Posting, Payment ID: {}",
                    journalEntry.getId(), customerPayment.getId());

            for (OrganizationAccountDetail detail : organizationAccountDetails) {
                ChartOfAccount bankAccount = findBankAccount(detail.getOrganizationAcctId(), organizationId);
                if (bankAccount == null) {
                    throw new RuntimeException("Bank account not found for org account ID: " + detail.getOrganizationAcctId());
                }

                double entryAmount = detail.getAmount();

                // DR Bank
                JournalDetailEntry debitEntry = new JournalDetailEntry();
                debitEntry.setJournalEntryId(journalEntry.getId());
                debitEntry.setChartOfAccountId(bankAccount.getId());
                debitEntry.setDebitAmount(entryAmount);
                debitEntry.setCreditAmount(0.0);
                debitEntry.setDescription("Payment posted to bank for Booking ID: " + bookingId);
                detailEntries.add(debitEntry);
                totalDebit += entryAmount;

                // CR Undeposited Funds

            }


            JournalDetailEntry creditEntry = new JournalDetailEntry();
            creditEntry.setJournalEntryId(journalEntry.getId());
            creditEntry.setChartOfAccountId(undepositedAccount.getId());
            creditEntry.setDebitAmount(0.0);
            creditEntry.setCreditAmount(customerPayment.getAmount());
            creditEntry.setDescription("Undeposited funds cleared for Booking ID: " + bookingId);
            detailEntries.add(creditEntry);
            totalCredit += customerPayment.getAmount();

            validateAndSave(detailEntries, totalDebit, totalCredit);

            log.info("Payment Posting Journal Entry completed: {}", journalEntry.getId());

        } catch (Exception e) {
            log.error("Failed Payment Posting Journal Entry: {}", e.getMessage(), e);
            throw new RuntimeException("Payment Posting Journal failed: " + e.getMessage(), e);
        }
    }

    private JournalDetailEntry buildEntry(
            Long journalEntryId,
            Long chartOfAccountId,
            double debit,
            double credit
    ) {
        JournalDetailEntry entry = new JournalDetailEntry();

        entry.setJournalEntryId(journalEntryId);
        entry.setChartOfAccountId(chartOfAccountId);
        entry.setDebitAmount(debit);
        entry.setCreditAmount(credit);

        return entry;
    }


    private void validateAndSave(
            List<JournalDetailEntry> entries,
            double totalDebit,
            double totalCredit
    ) {
        if (Math.abs(totalDebit - totalCredit) > 0.01) {
            throw new RuntimeException(
                    "Journal imbalance Debit: " + totalDebit + " Credit: " + totalCredit
            );
        }

        for (JournalDetailEntry entry : entries) {
            journalDetailEntryRepository.save(entry);
        }
    }

    @Transactional
    public JournalEntry createUnitCostOfSalesJournal(UnitCostAllocation allocation, String loggedInUser) {
        BigDecimal amount = allocation.getRecognizedCost();
        if (amount == null || amount.signum() <= 0 || loggedInUser == null || loggedInUser.isBlank()) {
            throw new IllegalArgumentException("A positive recognized cost and user are required");
        }
        ChartOfAccount costOfSales = journalUtilities.projectCostOfSales(allocation.getOrganizationId());
        ChartOfAccount constructionInventory = journalUtilities.constructionInventory(allocation.getOrganizationId());

        JournalEntry journal = new JournalEntry();
        journal.setOrganizationId(allocation.getOrganizationId());
        journal.setProjectId(allocation.getProjectId());
        journal.setUnitId(allocation.getUnitId());
        journal.setBookingId(allocation.getBookingId());
        journal.setAdditionalReferenceId(allocation.getId());
        journal.setReferenceType("UNIT_COST_OF_SALES");
        journal.setCreatedDate(LocalDateTime.now());
        journal.setDescription("Project cost of sales for booking #" + allocation.getBookingId());
        journal.setStatus(JournalEntryStatus.POSTED);
        journal.setCreatedBy(loggedInUser);
        journal = saveJournalHeader(journal);

        validateAndSave(List.of(
                buildEntry(journal.getId(), costOfSales.getId(), amount.doubleValue(), 0),
                buildEntry(journal.getId(), constructionInventory.getId(), 0, amount.doubleValue())),
                amount.doubleValue(), amount.doubleValue());
        return journal;
    }

    @Transactional
    public void updateVendorPaymentJournalEntry(VendorAccount vendorAccount,
                                                OrganizationAccount organizationAccount,
                                                double oldPaymentAmount,
                                                double newPaymentAmount,
                                                String loggedInUser) {
        try {
            double difference = newPaymentAmount - oldPaymentAmount;
            if (Math.abs(difference) < 0.01) {
                log.info("Vendor payment amount unchanged for Vendor ID: {}, skipping journal entry.", vendorAccount.getId());
                return;
            }

            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            // Create Journal Entry header
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(vendorAccount.getOrganizationId());
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("VENDOR_PAYMENT_UPDATE");
            journalEntry.setExpenseId(0L);
            journalEntry.setVendorId(vendorAccount.getId());
            journalEntry.setOrganizationAccountId(organizationAccount.getId());
            journalEntry.setDescription("Vendor Payment Update: " +
                    " - Adjusting payment for " + vendorAccount.getName() +
                    " | Old: " + oldPaymentAmount + " | New: " + newPaymentAmount);
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            log.info("Created Journal Entry ID: {} for Vendor Payment Update, Vendor ID: {}",
                    journalEntry.getId(), vendorAccount.getId());

            // Get Bank account
            ChartOfAccount bankAccount = findBankAccount(organizationAccount.getId(), vendorAccount.getOrganizationId());
            if (bankAccount == null) throw new RuntimeException("Bank account not found");

            // Get Vendor Payable (AP) account
            ChartOfAccount accountsPayableAccount = journalUtilities
                    .vendorPayable(vendorAccount.getOrganizationId());

            double absDifference = Math.abs(difference);

            if (difference > 0) {
                // Increasing payment: Debit AP more, Credit Bank more
                JournalDetailEntry debitAP = new JournalDetailEntry();
                debitAP.setJournalEntryId(journalEntry.getId());
                debitAP.setChartOfAccountId(accountsPayableAccount.getId());
                debitAP.setDebitAmount(absDifference);
                debitAP.setCreditAmount(0.0);
                debitAP.setDescription("Additional payment to vendor: " + vendorAccount.getName());
                detailEntries.add(debitAP);
                totalDebit += absDifference;

                JournalDetailEntry creditBank = new JournalDetailEntry();
                creditBank.setJournalEntryId(journalEntry.getId());
                creditBank.setChartOfAccountId(bankAccount.getId());
                creditBank.setDebitAmount(0.0);
                creditBank.setCreditAmount(absDifference);
                creditBank.setDescription("Additional payment from: " + organizationAccount.getName());
                detailEntries.add(creditBank);
                totalCredit += absDifference;
            } else {
                // Decreasing payment: Credit AP more, Debit Bank more (reverse)
                JournalDetailEntry creditAP = new JournalDetailEntry();
                creditAP.setJournalEntryId(journalEntry.getId());
                creditAP.setChartOfAccountId(accountsPayableAccount.getId());
                creditAP.setDebitAmount(0.0);
                creditAP.setCreditAmount(absDifference);
                creditAP.setDescription("Reduced payment to vendor: " + vendorAccount.getName());
                detailEntries.add(creditAP);
                totalCredit += absDifference;

                JournalDetailEntry debitBank = new JournalDetailEntry();
                debitBank.setJournalEntryId(journalEntry.getId());
                debitBank.setChartOfAccountId(bankAccount.getId());
                debitBank.setDebitAmount(absDifference);
                debitBank.setCreditAmount(0.0);
                debitBank.setDescription("Reduced payment from: " + organizationAccount.getName());
                detailEntries.add(debitBank);
                totalDebit += absDifference;
            }

            // Validate double-entry
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Journal Entry imbalance! Debit: " + totalDebit + ", Credit: " + totalCredit);
            }

            // Save entries
            for (JournalDetailEntry entry : detailEntries) {
                journalDetailEntryRepository.save(entry);
                log.info("Saved Journal Detail Entry - COA: {}, Debit: {}, Credit: {}",
                        entry.getChartOfAccountId(), entry.getDebitAmount(), entry.getCreditAmount());
            }

            log.info("Vendor Payment Update Journal Entry {} completed. Difference: {}, Direction: {}",
                    journalEntry.getId(), absDifference, difference > 0 ? "INCREASE" : "DECREASE");

        } catch (Exception e) {
            log.error("Failed to update vendor payment journal entry for vendor {}: {}", vendorAccount.getId(), e.getMessage(), e);
            throw new RuntimeException("Failed to update vendor payment journal entry: " + e.getMessage(), e);
        }
    }

    @Transactional
    public void createJournalEntryForProjectAcquisition(Project project, OrganizationAccount organizationAccount, String loggedInUser) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            // Create Journal Entry header
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(project.getOrganizationId());
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("PROJECT_ACQUISITION");
            journalEntry.setProjectId(project.getProjectId());
            journalEntry.setOrganizationAccountId(organizationAccount.getId());
            journalEntry.setDescription("Project acquisition: " + project.getName() + " - Purchase cost: " + project.getTotalAmount());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            log.info("Created Journal Entry ID: {} for Project Acquisition, Project ID: {}", journalEntry.getId(), project.getProjectId());

            // Find or create Chart of Account for Bank/Cash Account
            ChartOfAccount bankAccount = findBankAccount(organizationAccount.getId(), project.getOrganizationId());
            if (bankAccount == null) {
                throw new RuntimeException("Bank account not found for organization account ID: " + organizationAccount.getId());
            }

            // Debit: Construction Inventory (asset increase)
            ChartOfAccount constructionInventoryAccount = journalUtilities.constructionInventory(project.getOrganizationId());
            JournalDetailEntry debitEntry = new JournalDetailEntry();
            debitEntry.setJournalEntryId(journalEntry.getId());
            debitEntry.setChartOfAccountId(constructionInventoryAccount.getId());
            debitEntry.setDebitAmount(project.getTotalAmount());
            debitEntry.setCreditAmount(0.0);
            debitEntry.setDescription("Project acquisition cost for: " + project.getName());
            detailEntries.add(debitEntry);
            totalDebit += project.getTotalAmount();

            // Credit: Bank Account (asset decrease)
            JournalDetailEntry creditEntry = new JournalDetailEntry();
            creditEntry.setJournalEntryId(journalEntry.getId());
            creditEntry.setChartOfAccountId(bankAccount.getId());
            creditEntry.setDebitAmount(0.0);
            creditEntry.setCreditAmount(project.getTotalAmount());
            creditEntry.setDescription("Payment from bank for project: " + project.getName());
            detailEntries.add(creditEntry);
            totalCredit += project.getTotalAmount();

            // Validate double-entry: Debit MUST equal Credit
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Journal Entry imbalance! Debit: " + totalDebit + ", Credit: " + totalCredit);
            }

            // Save all detail entries
            for (JournalDetailEntry entry : detailEntries) {
                journalDetailEntryRepository.save(entry);
                log.info("Saved Journal Detail Entry - COA: {}, Debit: {}, Credit: {}",
                        entry.getChartOfAccountId(), entry.getDebitAmount(), entry.getCreditAmount());
            }

            log.info("Journal Entry {} for Project Acquisition completed. Total Debit: {}, Total Credit: {}",
                    journalEntry.getId(), totalDebit, totalCredit);

        } catch (Exception e) {
            log.error("Failed to create journal entry for project acquisition {}: {}", project.getProjectId(), e.getMessage(), e);
            throw new RuntimeException("Failed to create journal entry: " + e.getMessage(), e);
        }
    }

    @Transactional
    public void createJournalEntryForExistingProject(Project project, String loggedInUser) {
        double amount = project.getTotalAmount();
        if (amount <= 0) {
            log.info("Existing project {} has no opening value; skipping journal entry", project.getProjectId());
            return;
        }

        try {
            ChartOfAccount constructionInventory =
                    journalUtilities.constructionInventory(project.getOrganizationId());
            ChartOfAccount ownerCapital =
                    journalUtilities.ownerCapitalEquity(project.getOrganizationId());

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(project.getOrganizationId());
            journalEntry.setCreatedDate(LocalDateTime.now());
            journalEntry.setReferenceType("PROJECT_OPENING_BALANCE");
            journalEntry.setProjectId(project.getProjectId());
            journalEntry.setDescription("Opening project balance: " + project.getName());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();
            entries.add(buildEntry(journalEntry.getId(), constructionInventory.getId(), amount, 0));
            entries.add(buildEntry(journalEntry.getId(), ownerCapital.getId(), 0, amount));
            validateAndSave(entries, amount, amount);

            log.info("Created opening journal entry {} for existing project {} with amount {}",
                    journalEntry.getId(), project.getProjectId(), amount);
        } catch (Exception e) {
            log.error("Failed to create opening journal entry for existing project {}: {}",
                    project.getProjectId(), e.getMessage(), e);
            throw new RuntimeException("Failed to create opening journal entry for existing project: "
                    + e.getMessage(), e);
        }
    }

    /**
     * Property purchase journal entry.
     *
     * DR Property / Land Inventory
     * CR Property Seller Payable
     */
    @Transactional
    public void createJournalEntryForPropertyPurchase(PropertyPurchase purchase, String loggedInUser) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> entries = new ArrayList<>();

            if (purchase.getTotalAmount() <= 0) {
                throw new RuntimeException("Property purchase total amount is invalid");
            }

            ChartOfAccount inventoryAccount =
                    journalUtilities.standAlonePropertyInventory(purchase.getOrganizationId());
            ChartOfAccount sellerPayable =
                    journalUtilities.propertySellerPayable(purchase.getOrganizationId());

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(purchase.getOrganizationId());
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("PROPERTY_PURCHASE");
            journalEntry.setAdditionalReferenceId(purchase.getId());
            journalEntry.setDescription("Property purchase created. Purchase ID: " + purchase.getId());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            // DR Inventory
            entries.add(buildEntry(journalEntry.getId(), inventoryAccount.getId(), purchase.getTotalAmount(), 0));
            totalDebit += purchase.getTotalAmount();

            // CR Seller Payable
            entries.add(buildEntry(journalEntry.getId(), sellerPayable.getId(), 0, purchase.getTotalAmount()));
            totalCredit += purchase.getTotalAmount();

            validateAndSave(entries, totalDebit, totalCredit);
        } catch (Exception e) {
            log.error("Failed property purchase journal for purchase {}: {}",
                    purchase != null ? purchase.getId() : null, e.getMessage(), e);
            throw new RuntimeException("Failed to create property purchase journal entry: " + e.getMessage(), e);
        }
    }

    /**
     * Property payment journal entry.
     *
     * DR Property Seller Payable
     * CR Bank/Cash account
     */
    @Transactional
    public void createJournalEntryForPropertyPayment(
            PropertyPurchase purchase,
            PropertyPayment payment,
            OrganizationAccount organizationAccount,
            String loggedInUser
    ) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> entries = new ArrayList<>();

            if (payment.getAmount() <= 0) {
                throw new RuntimeException("Property payment amount is invalid");
            }

            ChartOfAccount sellerPayable =
                    journalUtilities.propertySellerPayable(purchase.getOrganizationId());

            ChartOfAccount bankAccount =
                    findBankAccount(organizationAccount.getId(), purchase.getOrganizationId());

            if (bankAccount == null) {
                throw new RuntimeException("Bank account COA not found for organization account ID: " + organizationAccount.getId());
            }

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(purchase.getOrganizationId());
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("PROPERTY_PAYMENT");
            journalEntry.setAdditionalReferenceId(payment.getId());
            journalEntry.setOrganizationAccountId(organizationAccount.getId());
            journalEntry.setDescription("Property payment against Purchase ID: " + purchase.getId() + " | Payment ID: " + payment.getId());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            // DR Seller Payable
            entries.add(buildEntry(journalEntry.getId(), sellerPayable.getId(), payment.getAmount(), 0));
            totalDebit += payment.getAmount();

            // CR Bank/Cash
            entries.add(buildEntry(journalEntry.getId(), bankAccount.getId(), 0, payment.getAmount()));
            totalCredit += payment.getAmount();

            validateAndSave(entries, totalDebit, totalCredit);
        } catch (Exception e) {
            log.error("Failed property payment journal for purchase {} payment {}: {}",
                    purchase != null ? purchase.getId() : null,
                    payment != null ? payment.getId() : null,
                    e.getMessage(), e);
            throw new RuntimeException("Failed to create property payment journal entry: " + e.getMessage(), e);
        }
    }

    @Transactional
    public void createJournalEntryForGrn(Grn grn,
                                         Map<Long, PurchaseOrderItem> poItemMap,
                                         List<GrnItems> grnItemsList,
                                         String loggedInUser) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;
            double totalAmount = 0.0;

            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            // ===========================
            // 1️⃣ Calculate Total GRN Amount
            // ===========================
            for (GrnItems item : grnItemsList) {
                PurchaseOrderItem poItem = poItemMap.get(item.getPoItemId());
                double rate = poItem.getRate();
                totalAmount += item.getQuantityReceived() * rate;
            }

            if (totalAmount <= 0) return;

            // ===========================
            // 2️⃣ Create Journal Entry Header
            // ===========================
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(grn.getOrgId());
            journalEntry.setCreatedDate(grn.getCreatedDate() != null ? grn.getCreatedDate() : LocalDateTime.now());
            journalEntry.setReferenceType("GRN");
            journalEntry.setAdditionalReferenceId(grn.getId());
            journalEntry.setVendorId(grn.getVendorId());
            journalEntry.setProjectId(grn.getProjectId());
            journalEntry.setDescription("GRN: " + grn.getGrnNumber());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            log.info("Created Journal Entry ID: {} for GRN ID: {}", journalEntry.getId(), grn.getId());

            // ===========================
            // 3️⃣ Get COA Accounts
            // ===========================
            ChartOfAccount grnClearingAccount =
                    journalUtilities.grnClearing(grn.getOrgId());

            ChartOfAccount debitAccount;

            if (grn.getReceiptType() == ReceiptType.STOCK) {
                debitAccount = journalUtilities.stockInventory(grn.getOrgId());
            } else {
                debitAccount = journalUtilities.constructionInventory(grn.getOrgId());
            }

            // ===========================
            // 4️⃣ Debit Entry
            // ===========================
            JournalDetailEntry debitEntry = new JournalDetailEntry();
            debitEntry.setJournalEntryId(journalEntry.getId());
            debitEntry.setChartOfAccountId(debitAccount.getId());
            debitEntry.setDebitAmount(totalAmount);
            debitEntry.setCreditAmount(0.0);
            debitEntry.setDescription(
                    grn.getReceiptType() == ReceiptType.STOCK
                            ? "Inventory received via GRN: " + grn.getGrnNumber()
                            : "Direct consumption for project via GRN: " + grn.getGrnNumber()
            );

            detailEntries.add(debitEntry);
            totalDebit += totalAmount;

            // ===========================
            // 5️⃣ Credit Entry (GRN Clearing)
            // ===========================
            JournalDetailEntry creditEntry = new JournalDetailEntry();
            creditEntry.setJournalEntryId(journalEntry.getId());
            creditEntry.setChartOfAccountId(grnClearingAccount.getId());
            creditEntry.setDebitAmount(0.0);
            creditEntry.setCreditAmount(totalAmount);
            creditEntry.setDescription("GRN clearing liability for GRN: " + grn.getGrnNumber());

            detailEntries.add(creditEntry);
            totalCredit += totalAmount;

            // ===========================
            // 6️⃣ Validate Double Entry
            // ===========================
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Journal Entry imbalance! Debit: " + totalDebit + ", Credit: " + totalCredit);
            }

            // ===========================
            // 7️⃣ Save Entries
            // ===========================
            for (JournalDetailEntry entry : detailEntries) {
                journalDetailEntryRepository.save(entry);
            }

            log.info("GRN Journal Entry {} completed. Total: {}", journalEntry.getId(), totalAmount);

        } catch (Exception e) {
            log.error("Failed to create journal entry for GRN {}: {}", grn.getId(), e.getMessage(), e);
            throw new RuntimeException("Failed to create GRN journal entry: " + e.getMessage(), e);
        }
    }


    @Transactional
    public void updateJournalEntryForGrn(
            Grn updatedGrn,
            ReceiptType oldReceiptType,
            List<GrnItems> oldGrnItems,
            List<GrnItems> newGrnItems,
            Map<Long, PurchaseOrderItem> poItemMap,
            String loggedInUser
    ) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;

            double oldTotalAmount = 0.0;
            double newTotalAmount = 0.0;

            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            // ===========================
            // 1️⃣ Calculate Old GRN Amount
            // ===========================
            for (GrnItems item : oldGrnItems) {
                PurchaseOrderItem poItem = poItemMap.get(item.getPoItemId());

                if (poItem == null) {
                    throw new RuntimeException("PO item not found for old GRN item: " + item.getPoItemId());
                }

                double rate = poItem.getRate();
                oldTotalAmount += item.getQuantityReceived() * rate;
            }

            // ===========================
            // 2️⃣ Calculate New GRN Amount
            // ===========================
            for (GrnItems item : newGrnItems) {
                PurchaseOrderItem poItem = poItemMap.get(item.getPoItemId());

                if (poItem == null) {
                    throw new RuntimeException("PO item not found for new GRN item: " + item.getPoItemId());
                }

                double rate = poItem.getRate();
                newTotalAmount += item.getQuantityReceived() * rate;
            }

            if (oldTotalAmount <= 0 && newTotalAmount <= 0) {
                return;
            }

            // ===========================
            // 3️⃣ Create Journal Entry Header
            // ===========================
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(updatedGrn.getOrgId());
            journalEntry.setCreatedDate(LocalDateTime.now());
            journalEntry.setReferenceType("GRN_UPDATE");
            journalEntry.setAdditionalReferenceId(updatedGrn.getId());
            journalEntry.setVendorId(updatedGrn.getVendorId());
            journalEntry.setProjectId(updatedGrn.getProjectId());
            journalEntry.setDescription("GRN Updated: " + updatedGrn.getGrnNumber());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            log.info("Created GRN Update Journal Entry ID: {} for GRN ID: {}",
                    journalEntry.getId(), updatedGrn.getId());

            // ===========================
            // 4️⃣ Get COA Accounts
            // ===========================
            ChartOfAccount grnClearingAccount =
                    journalUtilities.grnClearing(updatedGrn.getOrgId());

            ChartOfAccount oldDebitAccount;

            if (oldReceiptType == ReceiptType.STOCK) {
                oldDebitAccount = journalUtilities.stockInventory(updatedGrn.getOrgId());
            } else if (oldReceiptType == ReceiptType.DIRECT) {
                oldDebitAccount = journalUtilities.constructionInventory(updatedGrn.getOrgId());
            } else {
                throw new RuntimeException("Invalid old GRN receipt type for accounting");
            }

            ChartOfAccount newDebitAccount;

            if (updatedGrn.getReceiptType() == ReceiptType.STOCK) {
                newDebitAccount = journalUtilities.stockInventory(updatedGrn.getOrgId());
            } else if (updatedGrn.getReceiptType() == ReceiptType.DIRECT) {
                newDebitAccount = journalUtilities.constructionInventory(updatedGrn.getOrgId());
            } else {
                throw new RuntimeException("Invalid new GRN receipt type for accounting");
            }

            // ===========================
            // 5️⃣ Reverse Old GRN Entry
            // Old original was:
            // Inventory Dr
            //      GRN Clearing Cr
            //
            // Reversal:
            // GRN Clearing Dr
            //      Inventory Cr
            // ===========================
            if (oldTotalAmount > 0) {

                JournalDetailEntry reverseDebitEntry = new JournalDetailEntry();
                reverseDebitEntry.setJournalEntryId(journalEntry.getId());
                reverseDebitEntry.setChartOfAccountId(grnClearingAccount.getId());
                reverseDebitEntry.setDebitAmount(oldTotalAmount);
                reverseDebitEntry.setCreditAmount(0.0);
                reverseDebitEntry.setDescription("Reverse old GRN clearing: " + updatedGrn.getGrnNumber());

                detailEntries.add(reverseDebitEntry);
                totalDebit += oldTotalAmount;

                JournalDetailEntry reverseCreditEntry = new JournalDetailEntry();
                reverseCreditEntry.setJournalEntryId(journalEntry.getId());
                reverseCreditEntry.setChartOfAccountId(oldDebitAccount.getId());
                reverseCreditEntry.setDebitAmount(0.0);
                reverseCreditEntry.setCreditAmount(oldTotalAmount);
                reverseCreditEntry.setDescription(
                        oldReceiptType == ReceiptType.STOCK
                                ? "Reverse old stock inventory for GRN: " + updatedGrn.getGrnNumber()
                                : "Reverse old construction inventory for GRN: " + updatedGrn.getGrnNumber()
                );

                detailEntries.add(reverseCreditEntry);
                totalCredit += oldTotalAmount;
            }

            // ===========================
            // 6️⃣ Post New Updated GRN Entry
            // New entry:
            // Inventory Dr
            //      GRN Clearing Cr
            // ===========================
            if (newTotalAmount > 0) {

                JournalDetailEntry newDebitEntry = new JournalDetailEntry();
                newDebitEntry.setJournalEntryId(journalEntry.getId());
                newDebitEntry.setChartOfAccountId(newDebitAccount.getId());
                newDebitEntry.setDebitAmount(newTotalAmount);
                newDebitEntry.setCreditAmount(0.0);
                newDebitEntry.setDescription(
                        updatedGrn.getReceiptType() == ReceiptType.STOCK
                                ? "Updated stock inventory via GRN: " + updatedGrn.getGrnNumber()
                                : "Updated direct consumption for project via GRN: " + updatedGrn.getGrnNumber()
                );

                detailEntries.add(newDebitEntry);
                totalDebit += newTotalAmount;

                JournalDetailEntry newCreditEntry = new JournalDetailEntry();
                newCreditEntry.setJournalEntryId(journalEntry.getId());
                newCreditEntry.setChartOfAccountId(grnClearingAccount.getId());
                newCreditEntry.setDebitAmount(0.0);
                newCreditEntry.setCreditAmount(newTotalAmount);
                newCreditEntry.setDescription("Updated GRN clearing liability for GRN: " + updatedGrn.getGrnNumber());

                detailEntries.add(newCreditEntry);
                totalCredit += newTotalAmount;
            }

            // ===========================
            // 7️⃣ Validate Double Entry
            // ===========================
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("GRN update journal imbalance! Debit: "
                        + totalDebit + ", Credit: " + totalCredit);
            }

            // ===========================
            // 8️⃣ Save Entries
            // ===========================
            for (JournalDetailEntry entry : detailEntries) {
                journalDetailEntryRepository.save(entry);
            }

            log.info("GRN Update Journal Entry {} completed. Old Total: {}, New Total: {}",
                    journalEntry.getId(), oldTotalAmount, newTotalAmount);

        } catch (Exception e) {
            log.error("Failed to create update journal entry for GRN {}: {}",
                    updatedGrn.getId(), e.getMessage(), e);

            throw new RuntimeException("Failed to create GRN update journal entry: " + e.getMessage(), e);
        }
    }

    @Transactional
    public void cancelJournalEntryForGrn(
            Grn grn,
            Map<Long, PurchaseOrderItem> poItemMap,
            List<GrnItems> grnItemsList,
            String loggedInUser
    ) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;
            double totalAmount = 0.0;

            List<JournalDetailEntry> detailEntries = new ArrayList<>();

            // ===========================
            // 1️⃣ Calculate GRN Amount To Reverse
            // ===========================
            for (GrnItems item : grnItemsList) {
                PurchaseOrderItem poItem = poItemMap.get(item.getPoItemId());

                if (poItem == null) {
                    throw new RuntimeException("PO Item not found for GRN Item PO Item ID: " + item.getPoItemId());
                }

                double rate = poItem.getRate();
                totalAmount += item.getQuantityReceived() * rate;
            }

            if (totalAmount <= 0) {
                return;
            }

            // ===========================
            // 2️⃣ Create Journal Entry Header
            // ===========================
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(grn.getOrgId());
            journalEntry.setCreatedDate(LocalDateTime.now());
            journalEntry.setReferenceType("GRN_CANCEL");
            journalEntry.setAdditionalReferenceId(grn.getId());
            journalEntry.setVendorId(grn.getVendorId());
            journalEntry.setProjectId(grn.getProjectId());
            journalEntry.setDescription("GRN Cancelled: " + grn.getGrnNumber());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            log.info("Created GRN Cancel Journal Entry ID: {} for GRN ID: {}",
                    journalEntry.getId(), grn.getId());

            // ===========================
            // 3️⃣ Get COA Accounts
            // ===========================
            ChartOfAccount grnClearingAccount =
                    journalUtilities.grnClearing(grn.getOrgId());

            ChartOfAccount creditAccount;

            if (grn.getReceiptType() == ReceiptType.STOCK) {
                creditAccount = journalUtilities.stockInventory(grn.getOrgId());
            } else if (grn.getReceiptType() == ReceiptType.DIRECT) {
                creditAccount = journalUtilities.constructionInventory(grn.getOrgId());
            } else {
                throw new RuntimeException("Invalid GRN receipt type for cancel accounting");
            }

            // ===========================
            // 4️⃣ Debit GRN Clearing
            // Original was:
            // Inventory Dr
            //      GRN Clearing Cr
            //
            // Cancel reversal:
            // GRN Clearing Dr
            //      Inventory Cr
            // ===========================
            JournalDetailEntry debitEntry = new JournalDetailEntry();
            debitEntry.setJournalEntryId(journalEntry.getId());
            debitEntry.setChartOfAccountId(grnClearingAccount.getId());
            debitEntry.setDebitAmount(totalAmount);
            debitEntry.setCreditAmount(0.0);
            debitEntry.setDescription("Reverse GRN clearing for cancelled GRN: " + grn.getGrnNumber());

            detailEntries.add(debitEntry);
            totalDebit += totalAmount;

            // ===========================
            // 5️⃣ Credit Inventory / Construction Inventory
            // ===========================
            JournalDetailEntry creditEntry = new JournalDetailEntry();
            creditEntry.setJournalEntryId(journalEntry.getId());
            creditEntry.setChartOfAccountId(creditAccount.getId());
            creditEntry.setDebitAmount(0.0);
            creditEntry.setCreditAmount(totalAmount);
            creditEntry.setDescription(
                    grn.getReceiptType() == ReceiptType.STOCK
                            ? "Reverse stock inventory for cancelled GRN: " + grn.getGrnNumber()
                            : "Reverse construction inventory for cancelled GRN: " + grn.getGrnNumber()
            );

            detailEntries.add(creditEntry);
            totalCredit += totalAmount;

            // ===========================
            // 6️⃣ Validate Double Entry
            // ===========================
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException(
                        "GRN cancel journal imbalance! Debit: " + totalDebit + ", Credit: " + totalCredit
                );
            }

            // ===========================
            // 7️⃣ Save Entries
            // ===========================
            for (JournalDetailEntry entry : detailEntries) {
                journalDetailEntryRepository.save(entry);
            }

            log.info("GRN Cancel Journal Entry {} completed. Total: {}",
                    journalEntry.getId(), totalAmount);

        } catch (Exception e) {
            log.error("Failed to create cancel journal entry for GRN {}: {}",
                    grn.getId(), e.getMessage(), e);

            throw new RuntimeException("Failed to create GRN cancel journal entry: " + e.getMessage(), e);
        }
    }


    /**
     * Property assignment journal entry for NEW_PROJECT creation.
     * This is an internal asset reclassification when a property is assigned to a project.
     *
     * DR Projects-Inventory (asset increase)
     * CR Property Land Inventory (asset decrease)
     */
    @Transactional
    public Map<String, Object> createPropertyAssignmentJournalEntry(
            long projectId,
            long propertyPurchaseId,
            double amount,
            String loggedInUser
    ) {
        try {
            double totalDebit = 0.0;
            double totalCredit = 0.0;
            List<JournalDetailEntry> entries = new ArrayList<>();

            if (amount <= 0) {
                throw new RuntimeException("Property assignment amount is invalid");
            }

            // Get organization ID from property purchase
            Optional<PropertyPurchase> propertyPurchaseOpt = propertyPurchaseRepo.findById(propertyPurchaseId);
            if (propertyPurchaseOpt.isEmpty()) {
                throw new RuntimeException("Property purchase not found for ID: " + propertyPurchaseId);
            }
            PropertyPurchase propertyPurchase = propertyPurchaseOpt.get();
            long organizationId = propertyPurchase.getOrganizationId();

            ChartOfAccount projectsInventoryAccount =
                    journalUtilities.constructionInventory(organizationId);

            ChartOfAccount propertyLandInventoryAccount =
                    journalUtilities.standAlonePropertyInventory(organizationId);

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(organizationId);
            journalEntry.setCreatedDate(java.time.LocalDateTime.now());
            journalEntry.setReferenceType("PROPERTY_ASSIGNMENT");
            journalEntry.setProjectId(projectId);
            journalEntry.setAdditionalReferenceId(propertyPurchaseId);
            journalEntry.setDescription("Property assignment to project. Project ID: " + projectId + " | Property Purchase ID: " + propertyPurchaseId);
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);
            journalEntry = saveJournalHeader(journalEntry);

            // DR Projects-Inventory (asset increase)
            entries.add(buildEntry(journalEntry.getId(), projectsInventoryAccount.getId(), amount, 0));
            totalDebit += amount;

            // CR Property Land Inventory (asset decrease)
            entries.add(buildEntry(journalEntry.getId(), propertyLandInventoryAccount.getId(), 0, amount));
            totalCredit += amount;

            validateAndSave(entries, totalDebit, totalCredit);

            log.info("Property Assignment Journal Entry completed. Project ID: {}, Amount: {}", projectId, amount);

            return ResponseMapper.buildResponse(Responses.SUCCESS, "Property assignment journal entry created successfully");

        } catch (Exception e) {
            log.error("Failed property assignment journal for project {} property {}: {}",
                    projectId, propertyPurchaseId, e.getMessage(), e);
            throw new RuntimeException("Failed to create property assignment journal entry: " + e.getMessage(), e);
        }
    }


//    @Transactional
//    public void createJournalEntryForVendorInvoice(
//            VendorInvoice invoice,
//            List<VendorInvoiceItem> invoiceItems,
//            String loggedInUser
//    ) {
//        try {
//            double totalDebit = 0.0;
//            double totalCredit = 0.0;
//            double totalAmount = 0.0;
//
//            List<JournalDetailEntry> detailEntries = new ArrayList<>();
//
//            // ===========================
//            // 1️⃣ Calculate Invoice Amount
//            // ===========================
//            for (VendorInvoiceItem item : invoiceItems) {
//                double amount = item.getAmount() != null
//                        ? item.getAmount()
//                        : item.getQuantity() * item.getRate();
//
//                totalAmount += amount;
//            }
//
//            if (totalAmount <= 0) {
//                return;
//            }
//
//            // ===========================
//            // 2️⃣ Create Journal Entry Header
//            // ===========================
//            JournalEntry journalEntry = new JournalEntry();
//            journalEntry.setOrganizationId(invoice.getOrgId());
//            journalEntry.setCreatedDate(invoice.getCreatedDate() != null ? invoice.getCreatedDate() : LocalDateTime.now());
//            journalEntry.setReferenceType("VENDOR_INVOICE");
//            journalEntry.setAdditionalReferenceId(invoice.getId());
//            journalEntry.setAdditionalReferenceId(invoice.getGrnId());
//            journalEntry.setVendorId(invoice.getVendorId());
//            journalEntry.setProjectId(invoice.getProjectId());
//            journalEntry.setDescription("Vendor Invoice: " + invoice.getInvoiceNumber());
//            journalEntry.setStatus(JournalEntryStatus.POSTED);
//            journalEntry.setCreatedBy(loggedInUser);
//
//            journalEntry = saveJournalHeader(journalEntry);
//
//            log.info("Created Journal Entry ID: {} for Vendor Invoice ID: {}",
//                    journalEntry.getId(), invoice.getId());
//
//            // ===========================
//            // 3️⃣ Get COA Accounts
//            // ===========================
//            ChartOfAccount grnClearingAccount =
//                    journalUtilities.grnClearing(invoice.getOrgId());
//
//            ChartOfAccount vendorPayableAccount =
//                    journalUtilities.vendorPayable(invoice.getOrgId());
//
//            // ===========================
//            // 4️⃣ Debit GRN Clearing
//            // ===========================
//            JournalDetailEntry debitEntry = new JournalDetailEntry();
//            debitEntry.setJournalEntryId(journalEntry.getId());
//            debitEntry.setChartOfAccountId(grnClearingAccount.getId());
//            debitEntry.setDebitAmount(totalAmount);
//            debitEntry.setCreditAmount(0.0);
//            debitEntry.setDescription("GRN clearing transferred to vendor payable. Invoice: " + invoice.getInvoiceNumber());
//
//            detailEntries.add(debitEntry);
//            totalDebit += totalAmount;
//
//            // ===========================
//            // 5️⃣ Credit Vendor Payable
//            // ===========================
//            JournalDetailEntry creditEntry = new JournalDetailEntry();
//            creditEntry.setJournalEntryId(journalEntry.getId());
//            creditEntry.setChartOfAccountId(vendorPayableAccount.getId());
//            creditEntry.setDebitAmount(0.0);
//            creditEntry.setCreditAmount(totalAmount);
//            creditEntry.setDescription("Vendor payable created. Invoice: " + invoice.getInvoiceNumber());
//
//            detailEntries.add(creditEntry);
//            totalCredit += totalAmount;
//
//            // ===========================
//            // 6️⃣ Validate Double Entry
//            // ===========================
//            if (Math.abs(totalDebit - totalCredit) > 0.01) {
//                throw new RuntimeException("Vendor invoice journal imbalance! Debit: "
//                        + totalDebit + ", Credit: " + totalCredit);
//            }
//
//            // ===========================
//            // 7️⃣ Save Entries
//            // ===========================
//            for (JournalDetailEntry entry : detailEntries) {
//                journalDetailEntryRepository.save(entry);
//            }
//
//            log.info("Vendor Invoice Journal Entry {} completed. Total: {}",
//                    journalEntry.getId(), totalAmount);
//
//        } catch (Exception e) {
//            log.error("Failed to create journal entry for Vendor Invoice {}: {}",
//                    invoice.getId(), e.getMessage(), e);
//
//            throw new RuntimeException("Failed to create vendor invoice journal entry: " + e.getMessage(), e);
//        }
//    }


    @Transactional
    public void createJournalEntryForVendorInvoice(
            VendorInvoice invoice,
            List<VendorInvoiceItem> invoiceItems,
            String loggedInUser
    ) {
        try {
            if (invoice == null) {
                throw new IllegalArgumentException("Vendor invoice is required");
            }

            if (invoice.getGrnId() == null || invoice.getGrnId() <= 0) {
                throw new IllegalArgumentException("GRN ID is required");
            }

            if (invoiceItems == null || invoiceItems.isEmpty()) {
                throw new IllegalArgumentException(
                        "Vendor invoice must contain at least one item"
                );
            }

            // ==========================================
            // 1. Fetch GRN
            // ==========================================
            Grn grn = grnRepo.findById(invoice.getGrnId())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "GRN not found with ID: " + invoice.getGrnId()
                    ));

            double totalGrnAmount = 0.0;
            double totalInvoiceAmount = 0.0;

            // ==========================================
            // 2. Calculate GRN and invoice amounts
            // ==========================================
            for (VendorInvoiceItem invoiceItem : invoiceItems) {

                if (invoiceItem.getGrnItemId() == null
                        || invoiceItem.getGrnItemId() <= 0) {
                    throw new IllegalArgumentException(
                            "GRN item ID is required"
                    );
                }

                GrnItems grnItem = grnItemsRepo
                        .findById(invoiceItem.getGrnItemId())
                        .orElseThrow(() -> new IllegalArgumentException(
                                "GRN item not found with ID: "
                                        + invoiceItem.getGrnItemId()
                        ));

                if (!Objects.equals(grnItem.getGrnId(), invoice.getGrnId())) {
                    throw new IllegalArgumentException(
                            "GRN item " + invoiceItem.getGrnItemId()
                                    + " does not belong to GRN "
                                    + invoice.getGrnId()
                    );
                }

                double quantity = invoiceItem.getQuantity() != null
                        ? invoiceItem.getQuantity()
                        : 0.0;

                double invoiceRate = invoiceItem.getRate() != null
                        ? invoiceItem.getRate()
                        : 0.0;

                // GRN items carry no rate; the GRN valuation rate is the PO item rate
                PurchaseOrderItem poItem = purchaseOrderItemRepo
                        .findById(grnItem.getPoItemId())
                        .orElseThrow(() -> new IllegalArgumentException(
                                "PO item not found with ID: "
                                        + grnItem.getPoItemId()
                        ));

                double grnRate = poItem.getRate() != null
                        ? poItem.getRate()
                        : 0.0;

                if (quantity <= 0) {
                    throw new IllegalArgumentException(
                            "Invoice quantity must be greater than zero for GRN item: "
                                    + invoiceItem.getGrnItemId()
                    );
                }

                if (invoiceRate < 0) {
                    throw new IllegalArgumentException(
                            "Invoice rate cannot be negative for GRN item: "
                                    + invoiceItem.getGrnItemId()
                    );
                }

                if (grnRate < 0) {
                    throw new IllegalArgumentException(
                            "GRN rate cannot be negative for GRN item: "
                                    + invoiceItem.getGrnItemId()
                    );
                }

                double invoiceItemAmount = invoiceItem.getAmount() != null
                        ? invoiceItem.getAmount()
                        : quantity * invoiceRate;

                double calculatedInvoiceItemAmount = quantity * invoiceRate;

                if (Math.abs(
                        invoiceItemAmount - calculatedInvoiceItemAmount
                ) > 0.01) {
                    throw new IllegalArgumentException(
                            "Invoice item amount mismatch for GRN item "
                                    + invoiceItem.getGrnItemId()
                                    + ". Calculated amount: "
                                    + calculatedInvoiceItemAmount
                                    + ", saved amount: "
                                    + invoiceItemAmount
                    );
                }

                double grnItemAmount = quantity * grnRate;

                totalInvoiceAmount += invoiceItemAmount;
                totalGrnAmount += grnItemAmount;
            }

            if (totalInvoiceAmount <= 0) {
                throw new IllegalArgumentException(
                        "Total invoice amount must be greater than zero"
                );
            }

            if (totalGrnAmount <= 0) {
                throw new IllegalArgumentException(
                        "Total GRN amount must be greater than zero"
                );
            }

            if (invoice.getTotalAmount() != null
                    && Math.abs(
                    invoice.getTotalAmount() - totalInvoiceAmount
            ) > 0.01) {
                throw new IllegalArgumentException(
                        "Invoice total mismatch. Calculated total: "
                                + totalInvoiceAmount
                                + ", invoice total: "
                                + invoice.getTotalAmount()
                );
            }

            double priceDifference =
                    totalInvoiceAmount - totalGrnAmount;

            // ==========================================
            // 3. Fetch accounting COAs
            // ==========================================
            ChartOfAccount grnClearingAccount =
                    journalUtilities.grnClearing(invoice.getOrgId());

            ChartOfAccount vendorPayableAccount =
                    journalUtilities.vendorPayable(invoice.getOrgId());

            if (grnClearingAccount == null) {
                throw new IllegalStateException(
                        "GRN Clearing account is not configured for organization: "
                                + invoice.getOrgId()
                );
            }

            if (vendorPayableAccount == null) {
                throw new IllegalStateException(
                        "Vendor Payable account is not configured for organization: "
                                + invoice.getOrgId()
                );
            }

            // ==========================================
            // 4. Determine inventory variance account
            // ==========================================
            ChartOfAccount inventoryAccount = null;

            if (Math.abs(priceDifference) > 0.01) {

                /*
                 * Direct consumption into project:
                 * COA 3, Construction Inventory
                 *
                 * Received into warehouse:
                 * COA 51, Stock Inventory
                 *
                 * Prefer using your actual GRN type enum if available,
                 * instead of detecting only through projectId.
                 */
                boolean directlyConsumedToProject =
                        grn.getReceiptType() == ReceiptType.DIRECT;

                if (directlyConsumedToProject) {
                    inventoryAccount =
                            journalUtilities.constructionInventory(
                                    invoice.getOrgId()
                            );
                } else {
                    inventoryAccount =
                            journalUtilities.stockInventory(
                                    invoice.getOrgId()
                            );
                }

                if (inventoryAccount == null) {
                    throw new IllegalStateException(
                            "Inventory account is not configured for price difference"
                    );
                }
            }

            // ==========================================
            // 5. Create journal header
            // ==========================================
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(invoice.getOrgId());
            journalEntry.setCreatedDate(
                    invoice.getCreatedDate() != null
                            ? invoice.getCreatedDate()
                            : LocalDateTime.now()
            );
            journalEntry.setReferenceType("VENDOR_INVOICE");

            /*
             * Use invoice ID as the main reference.
             * Use GRN ID as the additional reference.
             *
             * If referenceId is a String in your entity, use:
             * String.valueOf(invoice.getId())
             */
            journalEntry.setAdditionalReferenceId(invoice.getGrnId());

            journalEntry.setVendorId(invoice.getVendorId());
            journalEntry.setProjectId(invoice.getProjectId());
            journalEntry.setDescription(
                    "Vendor Invoice: " + invoice.getInvoiceNumber()
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> detailEntries =
                    new ArrayList<>();

            // ==========================================
            // 6. Debit GRN Clearing at original GRN value
            // ==========================================
            detailEntries.add(
                    createJournalDetailEntry(
                            journalEntry.getId(),
                            grnClearingAccount.getId(),
                            totalGrnAmount,
                            0.0,
                            "GRN clearing reversed at received value. Invoice: "
                                    + invoice.getInvoiceNumber()
                    )
            );

            // ==========================================
            // 7. Record purchase price difference
            // ==========================================

            /*
             * Invoice is higher than GRN:
             *
             * Dr GRN Clearing
             * Dr Inventory difference
             * Cr Vendor Payable
             */
            if (priceDifference > 0.01) {
                detailEntries.add(
                        createJournalDetailEntry(
                                journalEntry.getId(),
                                inventoryAccount.getId(),
                                priceDifference,
                                0.0,
                                "Purchase price increase recorded against inventory. Invoice: "
                                        + invoice.getInvoiceNumber()
                        )
                );
            }

            /*
             * Invoice is lower than GRN:
             *
             * Dr GRN Clearing
             * Cr Inventory difference
             * Cr Vendor Payable
             */
            if (priceDifference < -0.01) {
                detailEntries.add(
                        createJournalDetailEntry(
                                journalEntry.getId(),
                                inventoryAccount.getId(),
                                0.0,
                                Math.abs(priceDifference),
                                "Purchase price decrease recorded against inventory. Invoice: "
                                        + invoice.getInvoiceNumber()
                        )
                );
            }

            // ==========================================
            // 8. Credit Vendor Payable at invoice value
            // ==========================================
            detailEntries.add(
                    createJournalDetailEntry(
                            journalEntry.getId(),
                            vendorPayableAccount.getId(),
                            0.0,
                            totalInvoiceAmount,
                            "Vendor payable created. Invoice: "
                                    + invoice.getInvoiceNumber()
                    )
            );

            // ==========================================
            // 9. Validate double entry
            // ==========================================
            double totalDebit = detailEntries.stream()
                    .mapToDouble(entry ->
                            entry.getDebitAmount() != 0
                                    ? entry.getDebitAmount()
                                    : 0.0
                    )
                    .sum();

            double totalCredit = detailEntries.stream()
                    .mapToDouble(entry ->
                            entry.getCreditAmount() != 0
                                    ? entry.getCreditAmount()
                                    : 0.0
                    )
                    .sum();

            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new IllegalStateException(
                        "Vendor invoice journal is imbalanced. Debit: "
                                + totalDebit
                                + ", Credit: "
                                + totalCredit
                );
            }

            // ==========================================
            // 10. Save journal details
            // ==========================================
            journalDetailEntryRepository.saveAll(detailEntries);

            log.info(
                    "Vendor invoice journal entry completed. "
                            + "Journal ID: {}, Invoice ID: {}, "
                            + "GRN amount: {}, Invoice amount: {}, "
                            + "Price difference: {}",
                    journalEntry.getId(),
                    invoice.getId(),
                    totalGrnAmount,
                    totalInvoiceAmount,
                    priceDifference
            );

        } catch (Exception e) {
            log.error(
                    "Failed to create journal entry for Vendor Invoice {}: {}",
                    invoice != null ? invoice.getId() : null,
                    e.getMessage(),
                    e
            );

            throw new RuntimeException(
                    "Failed to create vendor invoice journal entry: "
                            + e.getMessage(),
                    e
            );
        }
    }

    private JournalDetailEntry createJournalDetailEntry(
            long journalEntryId,
            long chartOfAccountId,
            double debitAmount,
            double creditAmount,
            String description
    ) {
        JournalDetailEntry entry = new JournalDetailEntry();

        entry.setJournalEntryId(journalEntryId);
        entry.setChartOfAccountId(chartOfAccountId);
        entry.setDebitAmount(debitAmount);
        entry.setCreditAmount(creditAmount);
        entry.setDescription(description);

        return entry;
    }

//    @Transactional
//    public void updateJournalEntryForVendorInvoice(
//            VendorInvoice invoice,
//            List<VendorInvoiceItem> oldInvoiceItems,
//            List<VendorInvoiceItem> newInvoiceItems,
//            String loggedInUser
//    ) {
//        try {
//            double totalDebit = 0.0;
//            double totalCredit = 0.0;
//
//            double oldTotalAmount = 0.0;
//            double newTotalAmount = 0.0;
//
//            List<JournalDetailEntry> detailEntries = new ArrayList<>();
//
//            // ===========================
//            // 1️⃣ Calculate Old Invoice Amount
//            // ===========================
//            for (VendorInvoiceItem item : oldInvoiceItems) {
//                double amount = item.getAmount() != null
//                        ? item.getAmount()
//                        : item.getQuantity() * item.getRate();
//
//                oldTotalAmount += amount;
//            }
//
//            // ===========================
//            // 2️⃣ Calculate New Invoice Amount
//            // ===========================
//            for (VendorInvoiceItem item : newInvoiceItems) {
//                double amount = item.getAmount() != null
//                        ? item.getAmount()
//                        : item.getQuantity() * item.getRate();
//
//                newTotalAmount += amount;
//            }
//
//            if (oldTotalAmount <= 0 && newTotalAmount <= 0) {
//                return;
//            }
//
//            // ===========================
//            // 3️⃣ Create Journal Entry Header
//            // ===========================
//            JournalEntry journalEntry = new JournalEntry();
//            journalEntry.setOrganizationId(invoice.getOrgId());
//            journalEntry.setCreatedDate(LocalDateTime.now());
//            journalEntry.setReferenceType("VENDOR_INVOICE_UPDATE");
//            journalEntry.setAdditionalReferenceId(invoice.getId());
//            journalEntry.setAdditionalReferenceId(invoice.getGrnId());
//            journalEntry.setVendorId(invoice.getVendorId());
//            journalEntry.setProjectId(invoice.getProjectId());
//            journalEntry.setDescription("Vendor Invoice Updated: " + invoice.getInvoiceNumber());
//            journalEntry.setStatus(JournalEntryStatus.POSTED);
//            journalEntry.setCreatedBy(loggedInUser);
//
//            journalEntry = saveJournalHeader(journalEntry);
//
//            log.info("Created Vendor Invoice Update Journal Entry ID: {} for Invoice ID: {}",
//                    journalEntry.getId(), invoice.getId());
//
//            // ===========================
//            // 4️⃣ Get COA Accounts
//            // ===========================
//            ChartOfAccount grnClearingAccount =
//                    journalUtilities.grnClearing(invoice.getOrgId());
//
//            ChartOfAccount vendorPayableAccount =
//                    journalUtilities.vendorPayable(invoice.getOrgId());
//
//            // ===========================
//            // 5️⃣ Reverse Old Invoice Entry
//            // Original:
//            // GRN Clearing Dr
//            //      Vendor Payable Cr
//            //
//            // Reversal:
//            // Vendor Payable Dr
//            //      GRN Clearing Cr
//            // ===========================
//            if (oldTotalAmount > 0) {
//                JournalDetailEntry reverseDebitEntry = new JournalDetailEntry();
//                reverseDebitEntry.setJournalEntryId(journalEntry.getId());
//                reverseDebitEntry.setChartOfAccountId(vendorPayableAccount.getId());
//                reverseDebitEntry.setDebitAmount(oldTotalAmount);
//                reverseDebitEntry.setCreditAmount(0.0);
//                reverseDebitEntry.setDescription("Reverse old vendor payable. Invoice: " + invoice.getInvoiceNumber());
//
//                detailEntries.add(reverseDebitEntry);
//                totalDebit += oldTotalAmount;
//
//                JournalDetailEntry reverseCreditEntry = new JournalDetailEntry();
//                reverseCreditEntry.setJournalEntryId(journalEntry.getId());
//                reverseCreditEntry.setChartOfAccountId(grnClearingAccount.getId());
//                reverseCreditEntry.setDebitAmount(0.0);
//                reverseCreditEntry.setCreditAmount(oldTotalAmount);
//                reverseCreditEntry.setDescription("Reverse old GRN clearing. Invoice: " + invoice.getInvoiceNumber());
//
//                detailEntries.add(reverseCreditEntry);
//                totalCredit += oldTotalAmount;
//            }
//
//            // ===========================
//            // 6️⃣ Post New Updated Invoice Entry
//            // New:
//            // GRN Clearing Dr
//            //      Vendor Payable Cr
//            // ===========================
//            if (newTotalAmount > 0) {
//                JournalDetailEntry newDebitEntry = new JournalDetailEntry();
//                newDebitEntry.setJournalEntryId(journalEntry.getId());
//                newDebitEntry.setChartOfAccountId(grnClearingAccount.getId());
//                newDebitEntry.setDebitAmount(newTotalAmount);
//                newDebitEntry.setCreditAmount(0.0);
//                newDebitEntry.setDescription("Updated GRN clearing transferred. Invoice: " + invoice.getInvoiceNumber());
//
//                detailEntries.add(newDebitEntry);
//                totalDebit += newTotalAmount;
//
//                JournalDetailEntry newCreditEntry = new JournalDetailEntry();
//                newCreditEntry.setJournalEntryId(journalEntry.getId());
//                newCreditEntry.setChartOfAccountId(vendorPayableAccount.getId());
//                newCreditEntry.setDebitAmount(0.0);
//                newCreditEntry.setCreditAmount(newTotalAmount);
//                newCreditEntry.setDescription("Updated vendor payable. Invoice: " + invoice.getInvoiceNumber());
//
//                detailEntries.add(newCreditEntry);
//                totalCredit += newTotalAmount;
//            }
//
//            // ===========================
//            // 7️⃣ Validate Double Entry
//            // ===========================
//            if (Math.abs(totalDebit - totalCredit) > 0.01) {
//                throw new RuntimeException("Vendor invoice update journal imbalance! Debit: "
//                        + totalDebit + ", Credit: " + totalCredit);
//            }
//
//            // ===========================
//            // 8️⃣ Save Entries
//            // ===========================
//            for (JournalDetailEntry entry : detailEntries) {
//                journalDetailEntryRepository.save(entry);
//            }
//
//            log.info("Vendor Invoice Update Journal Entry {} completed. Old Total: {}, New Total: {}",
//                    journalEntry.getId(), oldTotalAmount, newTotalAmount);
//
//        } catch (Exception e) {
//            log.error("Failed to create update journal entry for Vendor Invoice {}: {}",
//                    invoice.getId(), e.getMessage(), e);
//
//            throw new RuntimeException("Failed to create vendor invoice update journal entry: " + e.getMessage(), e);
//        }
//    }

    @Transactional
    public void updateJournalEntryForVendorInvoice(
            VendorInvoice invoice,
            List<VendorInvoiceItem> oldInvoiceItems,
            List<VendorInvoiceItem> newInvoiceItems,
            String loggedInUser
    ) {
        try {
            if (invoice == null) {
                throw new IllegalArgumentException("Vendor invoice is required");
            }

            if (invoice.getGrnId() == null || invoice.getGrnId() <= 0) {
                throw new IllegalArgumentException("GRN ID is required");
            }

            if (oldInvoiceItems == null || oldInvoiceItems.isEmpty()) {
                throw new IllegalArgumentException("Old invoice items are required");
            }

            if (newInvoiceItems == null || newInvoiceItems.isEmpty()) {
                throw new IllegalArgumentException("New invoice items are required");
            }

            // Prevent unsafe invoice changes after payments
            if (invoice.getPaidAmount() != null && invoice.getPaidAmount() > 0) {
                throw new IllegalStateException(
                        "A vendor invoice with payments cannot be updated directly"
                );
            }

            Grn grn = grnRepo.findById(invoice.getGrnId())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "GRN not found with ID: " + invoice.getGrnId()
                    ));

            double oldInvoiceAmount = 0.0;
            double oldGrnAmount = 0.0;

            double newInvoiceAmount = 0.0;
            double newGrnAmount = 0.0;

            // ==========================================
            // 1. Calculate old journal values
            // ==========================================
            for (VendorInvoiceItem item : oldInvoiceItems) {

                if (item.getGrnItemId() == null || item.getGrnItemId() <= 0) {
                    throw new IllegalArgumentException(
                            "GRN item ID is required in old invoice items"
                    );
                }

                GrnItems grnItem = grnItemsRepo.findById(item.getGrnItemId())
                        .orElseThrow(() -> new IllegalArgumentException(
                                "GRN item not found with ID: "
                                        + item.getGrnItemId()
                        ));

                if (!Objects.equals(grnItem.getGrnId(), invoice.getGrnId())) {
                    throw new IllegalArgumentException(
                            "GRN item " + item.getGrnItemId()
                                    + " does not belong to GRN "
                                    + invoice.getGrnId()
                    );
                }

                PurchaseOrderItem poItem = purchaseOrderItemRepo
                        .findById(grnItem.getPoItemId())
                        .orElseThrow(() -> new IllegalArgumentException(
                                "PO item not found with ID: "
                                        + grnItem.getPoItemId()
                        ));

                double quantity = item.getQuantity() != null
                        ? item.getQuantity()
                        : 0.0;

                double invoiceRate = item.getRate() != null
                        ? item.getRate()
                        : 0.0;

                double poRate = poItem.getRate() != null
                        ? poItem.getRate()
                        : 0.0;

                if (quantity <= 0) {
                    throw new IllegalArgumentException(
                            "Old invoice quantity must be greater than zero"
                    );
                }

                double calculatedInvoiceAmount = quantity * invoiceRate;

                double savedInvoiceAmount = item.getAmount() != null
                        ? item.getAmount()
                        : calculatedInvoiceAmount;

                if (Math.abs(
                        savedInvoiceAmount - calculatedInvoiceAmount
                ) > 0.01) {
                    throw new IllegalArgumentException(
                            "Old invoice item amount mismatch for GRN item: "
                                    + item.getGrnItemId()
                    );
                }

                oldInvoiceAmount += savedInvoiceAmount;
                oldGrnAmount += quantity * poRate;
            }

            // ==========================================
            // 2. Calculate new journal values
            // ==========================================
            for (VendorInvoiceItem item : newInvoiceItems) {

                if (item.getGrnItemId() == null || item.getGrnItemId() <= 0) {
                    throw new IllegalArgumentException(
                            "GRN item ID is required in new invoice items"
                    );
                }

                GrnItems grnItem = grnItemsRepo.findById(item.getGrnItemId())
                        .orElseThrow(() -> new IllegalArgumentException(
                                "GRN item not found with ID: "
                                        + item.getGrnItemId()
                        ));

                if (!Objects.equals(grnItem.getGrnId(), invoice.getGrnId())) {
                    throw new IllegalArgumentException(
                            "GRN item " + item.getGrnItemId()
                                    + " does not belong to GRN "
                                    + invoice.getGrnId()
                    );
                }

                PurchaseOrderItem poItem = purchaseOrderItemRepo
                        .findById(grnItem.getPoItemId())
                        .orElseThrow(() -> new IllegalArgumentException(
                                "PO item not found with ID: "
                                        + grnItem.getPoItemId()
                        ));

                double quantity = item.getQuantity() != null
                        ? item.getQuantity()
                        : 0.0;

                double invoiceRate = item.getRate() != null
                        ? item.getRate()
                        : 0.0;

                double poRate = poItem.getRate() != null
                        ? poItem.getRate()
                        : 0.0;

                if (quantity <= 0) {
                    throw new IllegalArgumentException(
                            "New invoice quantity must be greater than zero"
                    );
                }

                if (invoiceRate < 0 || poRate < 0) {
                    throw new IllegalArgumentException(
                            "Invoice and PO rates cannot be negative"
                    );
                }

                double calculatedInvoiceAmount = quantity * invoiceRate;

                double savedInvoiceAmount = item.getAmount() != null
                        ? item.getAmount()
                        : calculatedInvoiceAmount;

                if (Math.abs(
                        savedInvoiceAmount - calculatedInvoiceAmount
                ) > 0.01) {
                    throw new IllegalArgumentException(
                            "New invoice item amount mismatch for GRN item: "
                                    + item.getGrnItemId()
                    );
                }

                newInvoiceAmount += savedInvoiceAmount;
                newGrnAmount += quantity * poRate;
            }

            if (oldInvoiceAmount <= 0 || oldGrnAmount <= 0) {
                throw new IllegalArgumentException(
                        "Old invoice and GRN amounts must be greater than zero"
                );
            }

            if (newInvoiceAmount <= 0 || newGrnAmount <= 0) {
                throw new IllegalArgumentException(
                        "New invoice and GRN amounts must be greater than zero"
                );
            }

            double oldPriceDifference =
                    oldInvoiceAmount - oldGrnAmount;

            double newPriceDifference =
                    newInvoiceAmount - newGrnAmount;

            // ==========================================
            // 3. Fetch COAs
            // ==========================================
            ChartOfAccount grnClearingAccount =
                    journalUtilities.grnClearing(invoice.getOrgId());

            ChartOfAccount vendorPayableAccount =
                    journalUtilities.vendorPayable(invoice.getOrgId());

            boolean directlyConsumedToProject =
                    grn.getProjectId() != null
                            && grn.getProjectId() > 0;

            ChartOfAccount inventoryAccount;

            if (directlyConsumedToProject) {
                inventoryAccount =
                        journalUtilities.constructionInventory(
                                invoice.getOrgId()
                        );
            } else {
                inventoryAccount =
                        journalUtilities.stockInventory(
                                invoice.getOrgId()
                        );
            }

            if (grnClearingAccount == null
                    || vendorPayableAccount == null
                    || inventoryAccount == null) {
                throw new IllegalStateException(
                        "Required accounting COA is not configured"
                );
            }

            // ==========================================
            // 4. Create journal header
            // ==========================================
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(invoice.getOrgId());
            journalEntry.setCreatedDate(LocalDateTime.now());
            journalEntry.setReferenceType("VENDOR_INVOICE_UPDATE");

            // Do not call setAdditionalReferenceId twice
            journalEntry.setAdditionalReferenceId(invoice.getGrnId());

            journalEntry.setVendorId(invoice.getVendorId());
            journalEntry.setProjectId(invoice.getProjectId());
            journalEntry.setDescription(
                    "Vendor Invoice Updated: "
                            + invoice.getInvoiceNumber()
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> detailEntries =
                    new ArrayList<>();

            // ==========================================
            // 5. Reverse the complete old invoice posting
            // ==========================================

            // Reverse old Vendor Payable credit
            detailEntries.add(createJournalDetailEntry(
                    journalEntry.getId(),
                    vendorPayableAccount.getId(),
                    oldInvoiceAmount,
                    0.0,
                    "Reverse old vendor payable. Invoice: "
                            + invoice.getInvoiceNumber()
            ));

            // Reverse old GRN Clearing debit
            detailEntries.add(createJournalDetailEntry(
                    journalEntry.getId(),
                    grnClearingAccount.getId(),
                    0.0,
                    oldGrnAmount,
                    "Reverse old GRN clearing at received value. Invoice: "
                            + invoice.getInvoiceNumber()
            ));

            /*
             * Reverse previous price increase:
             * Original was Dr Inventory, so reversal is Cr Inventory.
             */
            if (oldPriceDifference > 0.01) {
                detailEntries.add(createJournalDetailEntry(
                        journalEntry.getId(),
                        inventoryAccount.getId(),
                        0.0,
                        oldPriceDifference,
                        "Reverse old purchase price increase. Invoice: "
                                + invoice.getInvoiceNumber()
                ));
            }

            /*
             * Reverse previous price decrease:
             * Original was Cr Inventory, so reversal is Dr Inventory.
             */
            if (oldPriceDifference < -0.01) {
                detailEntries.add(createJournalDetailEntry(
                        journalEntry.getId(),
                        inventoryAccount.getId(),
                        Math.abs(oldPriceDifference),
                        0.0,
                        "Reverse old purchase price decrease. Invoice: "
                                + invoice.getInvoiceNumber()
                ));
            }

            // ==========================================
            // 6. Post the updated invoice
            // ==========================================

            detailEntries.add(createJournalDetailEntry(
                    journalEntry.getId(),
                    grnClearingAccount.getId(),
                    newGrnAmount,
                    0.0,
                    "Updated GRN clearing at received value. Invoice: "
                            + invoice.getInvoiceNumber()
            ));

            if (newPriceDifference > 0.01) {
                detailEntries.add(createJournalDetailEntry(
                        journalEntry.getId(),
                        inventoryAccount.getId(),
                        newPriceDifference,
                        0.0,
                        "Updated purchase price increase. Invoice: "
                                + invoice.getInvoiceNumber()
                ));
            }

            if (newPriceDifference < -0.01) {
                detailEntries.add(createJournalDetailEntry(
                        journalEntry.getId(),
                        inventoryAccount.getId(),
                        0.0,
                        Math.abs(newPriceDifference),
                        "Updated purchase price decrease. Invoice: "
                                + invoice.getInvoiceNumber()
                ));
            }

            detailEntries.add(createJournalDetailEntry(
                    journalEntry.getId(),
                    vendorPayableAccount.getId(),
                    0.0,
                    newInvoiceAmount,
                    "Updated vendor payable. Invoice: "
                            + invoice.getInvoiceNumber()
            ));

            // ==========================================
            // 7. Validate double entry
            // ==========================================
            double totalDebit = detailEntries.stream()
                    .mapToDouble(JournalDetailEntry::getDebitAmount)
                    .sum();

            double totalCredit = detailEntries.stream()
                    .mapToDouble(JournalDetailEntry::getCreditAmount)
                    .sum();

            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new IllegalStateException(
                        "Vendor invoice update journal imbalance. Debit: "
                                + totalDebit
                                + ", Credit: "
                                + totalCredit
                );
            }

            journalDetailEntryRepository.saveAll(detailEntries);

            log.info(
                    "Vendor invoice update journal completed. "
                            + "Journal ID: {}, old invoice: {}, "
                            + "old GRN: {}, old difference: {}, "
                            + "new invoice: {}, new GRN: {}, "
                            + "new difference: {}",
                    journalEntry.getId(),
                    oldInvoiceAmount,
                    oldGrnAmount,
                    oldPriceDifference,
                    newInvoiceAmount,
                    newGrnAmount,
                    newPriceDifference
            );

        } catch (Exception e) {
            log.error(
                    "Failed to create update journal for Vendor Invoice {}: {}",
                    invoice != null ? invoice.getId() : null,
                    e.getMessage(),
                    e
            );

            throw new RuntimeException(
                    "Failed to update vendor invoice journal entry: "
                            + e.getMessage(),
                    e
            );
        }
    }

//    vendor invoice payment

    @Transactional
    public void createJournalEntryForVendorPayment(
            VendorPaymentPO payment,
            Long organizationAccountId,
            String loggedInUser
    ) {
        try {

            double amount = payment.getAmount() != null ? payment.getAmount() : 0.0;
            if (amount <= 0) return;

            double totalDebit = 0;
            double totalCredit = 0;

            // ✅ Accounts
            ChartOfAccount vendorPayable =
                    journalUtilities.vendorPayable(payment.getOrgId());

            ChartOfAccount cashAccount = findBankAccount(organizationAccountId , payment.getOrgId() );

            // ✅ Journal Header
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(payment.getOrgId());
            journalEntry.setReferenceType("VENDOR_PAYMENT");
            journalEntry.setAdditionalReferenceId(payment.getId());
            journalEntry.setVendorId(payment.getVendorId());
            journalEntry.setProjectId(payment.getProjectId());
            journalEntry.setDescription("Vendor Payment: " + payment.getReferenceNumber());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            // ✅ DR Vendor Payable
            entries.add(buildEntry(
                    journalEntry.getId(),
                    vendorPayable.getId(),
                    amount,
                    0
            ));
            totalDebit += amount;

            // ✅ CR Cash / Bank
            entries.add(buildEntry(
                    journalEntry.getId(),
                    cashAccount.getId(),
                    0,
                    amount

            ));
            totalCredit += amount;

            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Vendor payment journal imbalance");
            }

            journalDetailEntryRepository.saveAll(entries);

        } catch (Exception e) {
            throw new RuntimeException("Vendor payment journal failed: " + e.getMessage(), e);
        }
    }


    @Transactional
    public void updateJournalEntryForVendorPayment(
            VendorPaymentPO existingPayment,
            double delta,
            Long organizationAccountId,
            String loggedInUser
    ) {
        try {

            if (delta == 0) return;

            double totalDebit = 0;
            double totalCredit = 0;

            ChartOfAccount vendorPayable =
                    journalUtilities.vendorPayable(existingPayment.getOrgId());

            ChartOfAccount cashAccount =
                    findBankAccount(organizationAccountId , existingPayment.getOrgId());

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(existingPayment.getOrgId());
            journalEntry.setReferenceType("VENDOR_PAYMENT_UPDATE");
            journalEntry.setAdditionalReferenceId(existingPayment.getId());
            journalEntry.setVendorId(existingPayment.getVendorId());
            journalEntry.setProjectId(existingPayment.getProjectId());
            journalEntry.setDescription("Vendor Payment Update: " + existingPayment.getReferenceNumber());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            if (delta > 0) {
                // ✅ Payment Increased

                entries.add(buildEntry(journalEntry.getId(), vendorPayable.getId(), delta, 0));
                entries.add(buildEntry(journalEntry.getId(), cashAccount.getId(), 0, delta));
                totalDebit += delta;
                totalCredit += delta;

            } else {
                double refund = -delta;

                // ✅ Payment Decreased (Refund case)

                entries.add(buildEntry(journalEntry.getId(), cashAccount.getId(), refund, 0));
                entries.add(buildEntry(journalEntry.getId(), vendorPayable.getId(), 0, refund));

                totalDebit += refund;
                totalCredit += refund;
            }

            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Vendor payment update imbalance");
            }

            journalDetailEntryRepository.saveAll(entries);

        } catch (Exception e) {
            throw new RuntimeException("Vendor payment update journal failed: " + e.getMessage(), e);
        }
    }

    @Transactional
    public void cancelJournalEntryForVendorPayment(
            VendorPaymentPO payment,
            Long organizationAccountId,
            String loggedInUser
    ) {
        try {

            double amount = payment.getAmount();

            ChartOfAccount vendorPayable =
                    journalUtilities.vendorPayable(payment.getOrgId());

            ChartOfAccount cashAccount = findBankAccount(organizationAccountId , payment.getOrgId());

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(payment.getOrgId());
            journalEntry.setReferenceType("VENDOR_PAYMENT_CANCEL");
            journalEntry.setAdditionalReferenceId(payment.getId());
            journalEntry.setVendorId(payment.getVendorId());
            journalEntry.setProjectId(payment.getProjectId());
            journalEntry.setDescription("Vendor Payment Cancel: " + payment.getReferenceNumber());
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            // ✅ Reverse payment
            entries.add(buildEntry(journalEntry.getId(), cashAccount.getId(), amount, 0));
            entries.add(buildEntry(journalEntry.getId(), vendorPayable.getId(), 0, amount));

            journalDetailEntryRepository.saveAll(entries);

        } catch (Exception e) {
            throw new RuntimeException("Vendor payment cancel journal failed", e);
        }
    }

//    payroll management

    @Transactional
    public void createJournalEntryForSalarySlip(
            SalarySlip slip,
            String loggedInUser
    ) {
        try {

            double amount = slip.getNetSalary() != null
                    ? slip.getNetSalary().doubleValue()
                    : 0.0;

            if (!Double.isFinite(amount) || amount <= 0) {
                throw new IllegalArgumentException("Salary accrual amount must be greater than zero");
            }
            if (journalEntryRepository.existsByOrganizationIdAndReferenceTypeAndAdditionalReferenceIdAndStatus(
                    slip.getOrganizationId(), "SALARY_SLIP", slip.getId(), JournalEntryStatus.POSTED)) {
                return;
            }

            double totalDebit = 0;
            double totalCredit = 0;

            // ✅ Accounts
            ChartOfAccount expense =
                    journalUtilities.salaryExpense(slip.getOrganizationId());

            ChartOfAccount payable =
                    journalUtilities.salaryPayable(slip.getOrganizationId());

            // ✅ Journal Header
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(slip.getOrganizationId());
            journalEntry.setReferenceType("SALARY_SLIP");
            journalEntry.setAdditionalReferenceId(slip.getId());
            journalEntry.setEmployeeId(slip.getEmployeeId());
            journalEntry.setDescription(
                    "Salary Generated - " +
                            slip.getEmployeeName() +
                            " (" + slip.getSalaryMonth() + "/" + slip.getSalaryYear() + ")"
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            // ✅ DR Salary Expense
            entries.add(buildEntry(
                    journalEntry.getId(),
                    expense.getId(),
                    amount,
                    0
            ));
            totalDebit += amount;

            // ✅ CR Salary Payable
            entries.add(buildEntry(
                    journalEntry.getId(),
                    payable.getId(),
                    0,
                    amount
            ));
            totalCredit += amount;

            // ✅ Balance Validation
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Salary slip journal imbalance");
            }

            journalDetailEntryRepository.saveAll(entries);

        } catch (Exception e) {
            throw new RuntimeException(
                    "Salary slip journal failed: " + e.getMessage(),
                    e
            );
        }
    }

    @Transactional
    public boolean hasSalaryPayment(SalarySlip slip) {
        return journalEntryRepository.existsByOrganizationIdAndReferenceTypeAndAdditionalReferenceId(
                slip.getOrganizationId(), "SALARY_PAYMENT", slip.getId());
    }

    @Transactional
    public void reverseSalarySlipAccrual(SalarySlip slip, String loggedInUser) {
        if (slip.getNetSalary() == null || slip.getNetSalary().signum() <= 0) {
            throw new IllegalStateException("Salary accrual amount must be greater than zero");
        }
        List<JournalEntry> originals = journalEntryRepository
                .findAllByOrganizationIdAndReferenceTypeAndAdditionalReferenceId(
                        slip.getOrganizationId(), "SALARY_SLIP", slip.getId());
        List<JournalEntry> posted = originals.stream()
                .filter(entry -> entry.getStatus() == JournalEntryStatus.POSTED)
                .toList();
        if (posted.size() != 1) {
            throw new IllegalStateException("Expected exactly one posted salary accrual for slip " + slip.getId());
        }
        reversePostedJournal(posted.get(0).getId(), slip.getOrganizationId(), "SALARY_SLIP_REVERSAL",
                "Reversal of salary slip #" + slip.getId() + ": " + loggedInUser, loggedInUser);
    }


    @Transactional
    public void paySalaryJournalEntry(
            SalarySlip slip,
            Long orgAccountId,
            String loggedInUser
    ) {
        try {

            double amount = slip.getNetSalary() != null
                    ? slip.getNetSalary().doubleValue()
                    : 0.0;

            if (amount <= 0) return;

            double totalDebit = 0;
            double totalCredit = 0;

            // ✅ Accounts
            ChartOfAccount payable =
                    journalUtilities.salaryPayable(slip.getOrganizationId());

            ChartOfAccount cash =
                    findBankAccount(orgAccountId , slip.getOrganizationId());

            // ✅ Journal Header
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(slip.getOrganizationId());
            journalEntry.setReferenceType("SALARY_PAYMENT");
            journalEntry.setAdditionalReferenceId(slip.getId());
            journalEntry.setEmployeeId(slip.getEmployeeId());
            journalEntry.setDescription(
                    "Salary Paid - " +
                            slip.getEmployeeName() +
                            " (" + slip.getSalaryMonth() + "/" + slip.getSalaryYear() + ")"
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            // ✅ DR Salary Payable
            entries.add(buildEntry(
                    journalEntry.getId(),
                    payable.getId(),
                    amount,
                    0
            ));
            totalDebit += amount;

            // ✅ CR Cash / Bank
            entries.add(buildEntry(
                    journalEntry.getId(),
                    cash.getId(),
                    0,
                    amount
            ));
            totalCredit += amount;

            // ✅ Balance Validation
            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Salary payment journal imbalance");
            }

            journalDetailEntryRepository.saveAll(entries);

        } catch (Exception e) {
            throw new RuntimeException(
                    "Salary payment journal failed: " + e.getMessage(),
                    e
            );
        }
    }

//    WAREHOUSE

    @Transactional
    public void createJournalEntryForWarehouseExpenseIssue(
            Expense expense,
            ExpenseItem expenseItem,
            String loggedInUser
    ) {
        try {

            if (expenseItem == null || expense == null) return;
            if (expenseItem.getStockEffect() == null || !expenseItem.getStockEffect()) return;

            double amount = expenseItem.getAmount() != null
                    ? expenseItem.getAmount().doubleValue()
                    : 0.0;

            if (amount <= 0) return;

            double totalDebit = 0;
            double totalCredit = 0;

            // ✅ Credit account = Stock Inventory
            ChartOfAccount stockInventory =
                    journalUtilities.stockInventory(expense.getOrganizationId());

            // ✅ Debit account = Construction Inventory or Expense COA
            ChartOfAccount debitAccount;

            if (expense.getExpenseType() != null
                    && expense.getExpenseType().name().equalsIgnoreCase("CONSTRUCTION")) {

                debitAccount =
                        journalUtilities.constructionInventory(expense.getOrganizationId());

            } else if (expense.getExpenseCOAId() > 0) {

                debitAccount = chartOfAccountRepository.findById(expense.getExpenseCOAId())
                        .orElseThrow(() -> new RuntimeException("Expense COA not found"));

            } else {

                debitAccount =
                        journalUtilities.miscellaneousExpense(expense.getOrganizationId());
            }

            // ✅ Journal Header
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(expense.getOrganizationId());
            journalEntry.setReferenceType("WAREHOUSE_ISSUE");
            journalEntry.setAdditionalReferenceId(expenseItem.getId());
            journalEntry.setExpenseId(expense.getId());
            journalEntry.setProjectId(expense.getProjectId());
            journalEntry.setDescription(
                    "Warehouse stock issued against expense. Expense ID: " + expense.getId()
                            + ", Item ID: " + expenseItem.getItemId()
                            + ", Warehouse ID: " + expenseItem.getWarehouseId()
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            // ✅ DR Construction Inventory / Expense
            entries.add(buildEntry(
                    journalEntry.getId(),
                    debitAccount.getId(),
                    amount,
                    0
            ));
            totalDebit += amount;

            // ✅ CR Stock Inventory
            entries.add(buildEntry(
                    journalEntry.getId(),
                    stockInventory.getId(),
                    0,
                    amount
            ));
            totalCredit += amount;

            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Warehouse issue journal imbalance");
            }

            journalDetailEntryRepository.saveAll(entries);

        } catch (Exception e) {
            throw new RuntimeException("Warehouse issue journal failed: " + e.getMessage(), e);
        }
    }


    @Transactional
    public void reverseJournalEntryForWarehouseExpenseIssue(
            Expense expense,
            ExpenseItem expenseItem,
            String loggedInUser
    ) {
        try {

            if (expenseItem == null || expense == null) return;
            if (expenseItem.getStockEffect() == null || !expenseItem.getStockEffect()) return;

            double amount = expenseItem.getAmount() != null
                    ? expenseItem.getAmount().doubleValue()
                    : 0.0;

            if (amount <= 0) return;

            double totalDebit = 0;
            double totalCredit = 0;

            ChartOfAccount stockInventory =
                    journalUtilities.stockInventory(expense.getOrganizationId());

            ChartOfAccount creditReversalAccount;

            if (expense.getExpenseType() != null
                    && expense.getExpenseType().name().equalsIgnoreCase("CONSTRUCTION")) {

                creditReversalAccount =
                        journalUtilities.constructionInventory(expense.getOrganizationId());

            } else if (expense.getExpenseCOAId() > 0) {

                creditReversalAccount = chartOfAccountRepository.findById(expense.getExpenseCOAId())
                        .orElseThrow(() -> new RuntimeException("Expense COA not found"));

            } else {

                creditReversalAccount =
                        journalUtilities.miscellaneousExpense(expense.getOrganizationId());
            }

            // ✅ Journal Header
            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(expense.getOrganizationId());
            journalEntry.setReferenceType("WAREHOUSE_ISSUE_REVERSAL");
            journalEntry.setAdditionalReferenceId(expenseItem.getId());
            journalEntry.setExpenseId(expense.getId());
            journalEntry.setProjectId(expense.getProjectId());
            journalEntry.setDescription(
                    "Warehouse issue reversed. Expense ID: " + expense.getId()
                            + ", Item ID: " + expenseItem.getItemId()
                            + ", Warehouse ID: " + expenseItem.getWarehouseId()
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            // ✅ DR Stock Inventory
            entries.add(buildEntry(
                    journalEntry.getId(),
                    stockInventory.getId(),
                    amount,
                    0
            ));
            totalDebit += amount;

            // ✅ CR Construction Inventory / Expense
            entries.add(buildEntry(
                    journalEntry.getId(),
                    creditReversalAccount.getId(),
                    0,
                    amount
            ));
            totalCredit += amount;

            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Warehouse issue reversal journal imbalance");
            }

            journalDetailEntryRepository.saveAll(entries);

        } catch (Exception e) {
            throw new RuntimeException("Warehouse issue reversal journal failed: " + e.getMessage(), e);
        }
    }


    /**
     * Journal Entry for material issued out of a warehouse (e.g. to a project).
     * The stock asset is consumed and recognised as a construction cost.
     * The project and stock are valued at the same weighted-average cost.
     */
    @Transactional
    public void createJournalEntryForMaterialIssue(
            long organizationId,
            Long projectId,
            Long warehouseId,
            Long itemId,
            Long refId,
            BigDecimal amount,
            String loggedInUser
    ) {
        try {

            if (amount.signum() < 0) {
                throw new IllegalArgumentException("Material issue amounts cannot be negative");
            }
            if (amount.signum() == 0) return;

            ChartOfAccount stockInventory =
                    journalUtilities.stockInventory(organizationId);

            ChartOfAccount constructionInventory =
                    journalUtilities.constructionInventory(organizationId);

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(organizationId);
            journalEntry.setReferenceType("MATERIAL_ISSUE");
            journalEntry.setAdditionalReferenceId(refId);
            journalEntry.setProjectId(projectId);
            journalEntry.setDescription(
                    "Material issued from warehouse. Warehouse ID: " + warehouseId
                            + ", Item ID: " + itemId
                            + (projectId != null ? ", Project ID: " + projectId : "")
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            entries.add(buildEntry(journalEntry.getId(), constructionInventory.getId(),
                    amount.doubleValue(), 0));
            entries.add(buildEntry(journalEntry.getId(), stockInventory.getId(),
                    0, amount.doubleValue()));

            journalDetailEntryRepository.saveAll(entries);

        } catch (Exception e) {
            throw new RuntimeException("Material issue journal failed: " + e.getMessage(), e);
        }
    }


    /**
     * Journal Entry for a manual stock adjustment (physical count correction, damage, etc.).
     * <p>
     * Increase: DR Stock Inventory / CR Inventory Adjustment Gain
     * Decrease: DR Inventory Adjustment Loss / CR Stock Inventory
     *
     * @param amount valuation of the adjusted stock (quantity * rate)
     */
    @Transactional
    public void createJournalEntryForStockAdjustment(
            long organizationId,
            Long warehouseId,
            Long itemId,
            Long refId,
            double amount,
            boolean increase,
            String loggedInUser
    ) {
        try {

            if (!Double.isFinite(amount) || amount < 0) {
                throw new IllegalArgumentException("Stock adjustment amount must be finite and non-negative");
            }
            if (amount == 0) {
                log.info("No accounting journal required for zero-value stock adjustment: warehouse={}, item={}, reference={}",
                        warehouseId, itemId, refId);
                return;
            }

            double totalDebit = 0;
            double totalCredit = 0;

            ChartOfAccount stockInventory =
                    journalUtilities.stockInventory(organizationId);

            ChartOfAccount adjustmentAccount =
                    increase ? journalUtilities.inventoryAdjustmentGain(organizationId)
                            : journalUtilities.inventoryAdjustmentLoss(organizationId);

            JournalEntry journalEntry = new JournalEntry();
            journalEntry.setOrganizationId(organizationId);
            journalEntry.setReferenceType(increase ? "STOCK_ADJUSTMENT_INCREASE" : "STOCK_ADJUSTMENT_DECREASE");
            journalEntry.setAdditionalReferenceId(refId);
            journalEntry.setDescription(
                    "Stock " + (increase ? "increase" : "decrease") + " adjustment. Warehouse ID: " + warehouseId
                            + ", Item ID: " + itemId
            );
            journalEntry.setStatus(JournalEntryStatus.POSTED);
            journalEntry.setCreatedBy(loggedInUser);

            journalEntry = saveJournalHeader(journalEntry);

            List<JournalDetailEntry> entries = new ArrayList<>();

            if (increase) {
                // DR Stock Inventory
                entries.add(buildEntry(journalEntry.getId(), stockInventory.getId(), amount, 0));
                totalDebit += amount;

                // CR Inventory Adjustment Gain
                entries.add(buildEntry(journalEntry.getId(), adjustmentAccount.getId(), 0, amount));
                totalCredit += amount;
            } else {
                // DR Inventory Adjustment Loss
                entries.add(buildEntry(journalEntry.getId(), adjustmentAccount.getId(), amount, 0));
                totalDebit += amount;

                // CR Stock Inventory
                entries.add(buildEntry(journalEntry.getId(), stockInventory.getId(), 0, amount));
                totalCredit += amount;
            }

            if (Math.abs(totalDebit - totalCredit) > 0.01) {
                throw new RuntimeException("Stock adjustment journal imbalance");
            }

            journalDetailEntryRepository.saveAll(entries);

        } catch (Exception e) {
            throw new RuntimeException("Stock adjustment journal failed: " + e.getMessage(), e);
        }
    }


    @Transactional
    public void reverseJournalEntriesForCustomerPayment(
            CustomerAccount customerAccount,
            CustomerPayment customerPayment,
            String loggedInUser
    ) {
        reverseJournalEntriesForCustomerPayment(customerAccount, customerPayment, loggedInUser, LocalDateTime.now());
    }

    @Transactional
    public void reverseJournalEntriesForCustomerPayment(
            CustomerAccount customerAccount,
            CustomerPayment customerPayment,
            String loggedInUser,
            LocalDateTime journalDate
    ) {
        long organizationId = customerAccount.getCustomer().getOrganizationId();
        List<JournalEntry> sourceEntries = new ArrayList<>();
        for (String referenceType : List.of(
                TransactionCategory.CUSTOMER_PAYMENT.name(),
                "PAYMENT_POSTING")) {
            sourceEntries.addAll(journalEntryRepository
                    .findAllByOrganizationIdAndReferenceTypeAndAdditionalReferenceId(
                            organizationId, referenceType, customerPayment.getId()));
            sourceEntries.addAll(journalEntryRepository
                    .findAllByOrganizationIdAndReferenceTypeAndDescriptionEndingWith(
                            organizationId, referenceType, "Payment ID: " + customerPayment.getId()));
        }

        List<JournalEntry> activeEntries = sourceEntries.stream()
                .filter(entry -> entry.getStatus() == JournalEntryStatus.POSTED)
                .filter(entry -> entry.getReversedByJournalId() == null)
                .distinct()
                .toList();
        if (activeEntries.isEmpty()) {
            throw new IllegalArgumentException("No active accounting entries found for this customer payment");
        }

        for (JournalEntry source : activeEntries) {
            JournalEntry reversal = reversePostedJournal(source.getId(), organizationId, "CUSTOMER_PAYMENT_REVERSAL",
                    "Reversal of journal entry " + source.getId()
                            + " for customer payment ID: " + customerPayment.getId(), loggedInUser, journalDate);
            reversal.setAdditionalReferenceId(customerPayment.getId());
        }
    }

    @Transactional
    public JournalEntry reversePostedJournal(long originalJournalId, long organizationId,
                                             String referenceType, String description, String loggedInUser) {
        return reversePostedJournal(originalJournalId, organizationId, referenceType, description,
                loggedInUser, LocalDateTime.now());
    }

    private JournalEntry reversePostedJournal(long originalJournalId, long organizationId,
                                              String referenceType, String description, String loggedInUser,
                                              LocalDateTime journalDate) {
        JournalEntry source = journalEntryRepository.findByIdForUpdate(originalJournalId)
                .orElseThrow(() -> new IllegalArgumentException("Journal entry not found: " + originalJournalId));
        if (source.getOrganizationId() != organizationId) {
            throw new IllegalArgumentException("Journal entry belongs to a different organization");
        }
        if (source.getStatus() != JournalEntryStatus.POSTED) {
            throw new IllegalArgumentException("Only posted journals can be reversed");
        }
        if (source.getReversedByJournalId() != null
                || journalEntryRepository.existsByReversedByJournalId(source.getId())
                || (source.getReferenceType() != null
                    && source.getReferenceType().toUpperCase(Locale.ROOT).contains("REVERSAL"))) {
            throw new IllegalArgumentException("Journal has already been reversed or is itself a reversal");
        }
        if (referenceType == null || referenceType.isBlank() || loggedInUser == null || loggedInUser.isBlank()) {
            throw new IllegalArgumentException("Reversal reference type and user are required");
        }

        List<JournalDetailEntry> sourceDetails =
                journalDetailEntryRepository.findAllByJournalEntryId(source.getId());
        if (sourceDetails.size() < 2) {
            throw new IllegalStateException("Journal must have at least two details: " + source.getId());
        }
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        for (JournalDetailEntry detail : sourceDetails) {
            double lineDebit = detail.getDebitAmount();
            double lineCredit = detail.getCreditAmount();
            if (!Double.isFinite(lineDebit) || !Double.isFinite(lineCredit)
                    || lineDebit < 0 || lineCredit < 0
                    || (lineDebit > 0) == (lineCredit > 0)) {
                throw new IllegalStateException("Invalid journal detail: " + detail.getId());
            }
            ChartOfAccount account = chartOfAccountRepository.findById(detail.getChartOfAccountId())
                    .orElseThrow(() -> new IllegalStateException(
                            "Journal account not found: " + detail.getChartOfAccountId()));
            if (account.getOrganization() == null
                    || account.getOrganization().getOrganizationId() != organizationId
                    || account.getStatus() != AccountStatus.ACTIVE) {
                throw new IllegalStateException("Journal account must be active and belong to the organization: "
                        + detail.getChartOfAccountId());
            }
            debit = debit.add(BigDecimal.valueOf(lineDebit));
            credit = credit.add(BigDecimal.valueOf(lineCredit));
        }
        if (debit.compareTo(credit) != 0) {
            throw new IllegalStateException("Cannot reverse unbalanced journal: " + source.getId());
        }

        JournalEntry reversal = new JournalEntry();
        reversal.setOrganizationId(organizationId);
        reversal.setCreatedDate(Objects.requireNonNull(journalDate, "Reversal date is required"));
        reversal.setReferenceType(referenceType);
        reversal.setAdditionalReferenceId(source.getAdditionalReferenceId());
        reversal.setProjectId(source.getProjectId());
        reversal.setUnitId(source.getUnitId());
        reversal.setCustomerId(source.getCustomerId());
        reversal.setVendorId(source.getVendorId());
        reversal.setOrganizationAccountId(source.getOrganizationAccountId());
        reversal.setExpenseId(source.getExpenseId());
        reversal.setBookingId(source.getBookingId());
        reversal.setEmployeeId(source.getEmployeeId());
        reversal.setDescription(description);
        reversal.setStatus(JournalEntryStatus.POSTED);
        reversal.setCreatedBy(loggedInUser);
        reversal = saveJournalHeader(reversal);

        if (journalEntryRepository.markReversedIfUnreversed(source.getId(), reversal.getId(), organizationId) != 1) {
            throw new IllegalStateException("Journal has already been reversed: " + source.getId());
        }
        source.setReversedByJournalId(reversal.getId());
        List<JournalDetailEntry> reversedDetails = new ArrayList<>();
        for (JournalDetailEntry detail : sourceDetails) {
            JournalDetailEntry reversedDetail = buildEntry(reversal.getId(), detail.getChartOfAccountId(),
                    detail.getCreditAmount(), detail.getDebitAmount());
            reversedDetail.setDescription("Reversal of journal entry " + source.getId());
            reversedDetails.add(reversedDetail);
        }
        validateAndSave(reversedDetails, credit.doubleValue(), debit.doubleValue());
        return reversal;
    }

}
