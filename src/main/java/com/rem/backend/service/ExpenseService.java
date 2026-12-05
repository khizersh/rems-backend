package com.rem.backend.service;

import com.rem.backend.accountmanagement.enums.TransactionCategory;
import com.rem.backend.accountmanagement.service.OrganizationAccountService;
import com.rem.backend.dto.commonRequest.FilterPaginationRequest;
import com.rem.backend.dto.expense.ExpenseFetchRequestDTO;
import com.rem.backend.entity.account.ChartOfAccount;
import com.rem.backend.entity.expense.ExpenseDetail;
import com.rem.backend.entity.expense.ExpenseType;
import com.rem.backend.entity.expense.Expense;
import com.rem.backend.accountmanagement.entity.OrganizationAccount;
import com.rem.backend.accountmanagement.entity.OrganizationAccountDetail;
import com.rem.backend.entity.pdc.PdcRecord;
import com.rem.backend.entity.project.Project;
import com.rem.backend.entity.project.Floor;
import com.rem.backend.entity.project.Unit;
import com.rem.backend.entity.vendor.VendorAccount;
import com.rem.backend.entity.vendor.VendorPayment;
import com.rem.backend.enums.PaymentStatus;
import com.rem.backend.enums.PaymentType;
import com.rem.backend.enums.TransactionType;
import com.rem.backend.enums.VendorPaymentType;
import com.rem.backend.repository.*;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.Utility;
import com.rem.backend.utility.ValidationService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.rem.backend.utility.Utility.getPaymentStatus;

@Service
@AllArgsConstructor
public class ExpenseService {

    private final ExpenseRepo expenseRepo;
    private final ExpenseTypeRepo expenseTypeRepo;
    private final OrganizationAccountService organizationAccountService;
    private final VendorAccountRepo vendorAccountRepo;
    private final ProjectRepo projectRepo;
    private final ExpenseDetailRepo expenseDetailRepo;
    private final OrganizationAccoutRepo organizationAccoutRepo;
    private final OrganizationAccountDetailRepo organizationAccountDetailRepo;
    private final VendorAccountService vendorAccountService;
    private final VendorAccountDetailRepo vendorAccountDetailRepo;
    private final OrganizationAccoutRepo organizationAccountRepo;
    private final JournalEntryService journalEntryService;
    private final AccountGroupRepository accountGroupRepository;
    private final ChartOfAccountRepository coaRepo;
    private final PdcPaymentService pdcPaymentService;
    private final PdcRecordRepo pdcRecordRepo;
    private final EntityManager entityManager;

    public Map<String, Object> getExpenseList(ExpenseFetchRequestDTO requestDTO, Pageable pageable) {

        try {

            Page<Expense> expenses = null;

            // ===========================
            // 1️⃣ Validations
            // ===========================
            ValidationService.validate(requestDTO.getId(), "Invalid " + requestDTO.getFilteredBy());
            ValidationService.validate(requestDTO.getExpenseType(), "Invalid Expense Type");


            LocalDateTime startDate;
            LocalDateTime endDate;

            if (requestDTO.getStartDate() == null || requestDTO.getEndDate() == null) {
                // Default to 10 years
                startDate = Utility.getStartOfDay(requestDTO.getStartDate());
                endDate = Utility.getEndOfDay(requestDTO.getEndDate());
            } else {
                startDate = Utility.getStartOfDay(requestDTO.getStartDate());
                endDate = Utility.getEndOfDay(requestDTO.getEndDate());
            }

            // ===========================
            // 2️⃣ CONSTRUCTION Expenses
            // ===========================
            if (requestDTO.getExpenseType().equals(com.rem.backend.enums.ExpenseType.CONSTRUCTION)) {

                ValidationService.validate(requestDTO.getPaymentStatus(), "Payment Status");

                switch (requestDTO.getFilteredBy()) {

                    case "vendor":
                        if (requestDTO.getPaymentStatus().equals(PaymentStatus.ALL)) {
                            expenses = expenseRepo.
                                    findAllByVendorAccountIdAndExpenseTypeAndCreatedDateBetween(
                                            requestDTO.getId(),
                                            com.rem.backend.enums.ExpenseType.CONSTRUCTION,
                                            startDate,
                                            endDate,
                                            pageable
                                    );
                        } else {
                            expenses = expenseRepo
                                    .findAllByVendorAccountIdAndPaymentStatusAndExpenseTypeAndCreatedDateBetween(
                                            requestDTO.getId(),
                                            requestDTO.getPaymentStatus(),
                                            com.rem.backend.enums.ExpenseType.CONSTRUCTION,
                                            startDate,
                                            endDate,
                                            pageable
                                    );
                        }
                        break;

                    case "project":
                        if (requestDTO.getPaymentStatus().equals(PaymentStatus.ALL)) {
                            expenses = expenseRepo
                                    .findAllByProjectIdAndExpenseTypeAndCreatedDateBetween(
                                            requestDTO.getId(),
                                            com.rem.backend.enums.ExpenseType.CONSTRUCTION,
                                            startDate,
                                            endDate,
                                            pageable
                                    );
                        } else {
                            expenses = expenseRepo
                                    .findAllByProjectIdAndPaymentStatusAndExpenseTypeAndCreatedDateBetween(
                                            requestDTO.getId(),
                                            requestDTO.getPaymentStatus(),
                                            com.rem.backend.enums.ExpenseType.CONSTRUCTION,
                                            startDate,
                                            endDate,
                                            pageable
                                    );
                        }

                        break;

                    case "project_vendor":


                        if (requestDTO.getPaymentStatus().equals(PaymentStatus.ALL)) {
                            expenses = expenseRepo.findAllByProjectIdAndVendorAccountIdAndExpenseTypeAndCreatedDateBetween(
                                    requestDTO.getId(),
                                    requestDTO.getId2(),
                                    com.rem.backend.enums.ExpenseType.CONSTRUCTION,
                                    startDate,
                                    endDate,
                                    pageable
                            );
                        } else {
                            expenses = expenseRepo
                                    .findAllByProjectIdAndPaymentStatusAndVendorAccountIdAndExpenseTypeAndCreatedDateBetween(
                                            requestDTO.getId(),
                                            requestDTO.getPaymentStatus(),
                                            requestDTO.getId2(),
                                            com.rem.backend.enums.ExpenseType.CONSTRUCTION,
                                            startDate,
                                            endDate,
                                            pageable
                                    );
                        }
                        break;

                    default:

                        if (requestDTO.getPaymentStatus().equals(PaymentStatus.ALL)) {
                            expenses = expenseRepo.findAllByOrganizationIdAndExpenseTypeAndCreatedDateBetween(
                                    requestDTO.getId(),
                                    com.rem.backend.enums.ExpenseType.CONSTRUCTION,
                                    startDate,
                                    endDate,
                                    pageable
                            );
                        } else {
                            expenses = expenseRepo
                                    .findAllByOrganizationIdAndPaymentStatusAndExpenseTypeAndCreatedDateBetween(
                                            requestDTO.getId(),
                                            requestDTO.getPaymentStatus(),
                                            com.rem.backend.enums.ExpenseType.CONSTRUCTION,
                                            startDate,
                                            endDate,
                                            pageable
                                    );

                        }
                }



                Set<Long> expenseCoaIds = expenses.getContent().stream()
                        .map(Expense::getExpenseCOAId)
                        .filter(id -> id != null && id != 0)
                        .collect(Collectors.toSet());

                Map<Long, ChartOfAccount> coaMap = coaRepo.findAllById(expenseCoaIds)
                        .stream()
                        .collect(Collectors.toMap(ChartOfAccount::getId, Function.identity()));

                expenses = expenses.map(expense -> {

                    ChartOfAccount coa = coaMap.get(expense.getExpenseCOAId());
                    if (coa != null) {
                        expense.setExpenseAccountName(
                                coa.getAccountGroup().getName() + " - " + coa.getName()
                        );
                    }

                    return expense;
                });

//                expenses = expenses.map(expense -> {
//                    expense.setExpenseAccountName("Construction Inventory");
//                    return expense;
//                });
            } else if (requestDTO.getExpenseType().equals(com.rem.backend.enums.ExpenseType.MISCELLANEOUS)) {

                // Case 1: Account Group + COA selected
                if (requestDTO.getAccountGroupId() != null && requestDTO.getCoaId() != null) {

                    expenses = expenseRepo
                            .findByExpenseCOAIdAndOrganizationIdAndCreatedDateBetween(
                                    requestDTO.getCoaId(),
                                    requestDTO.getId(),
                                    startDate,
                                    endDate,
                                    pageable
                            );
                }

                // Case 2: Account Group selected but COA not selected
                else if (requestDTO.getAccountGroupId() != null) {

                    List<ChartOfAccount> chartOfAccounts =
                            coaRepo.findAllByOrganization_OrganizationIdAndAccountGroup_Id(
                                    requestDTO.getId(),
                                    requestDTO.getAccountGroupId()
                            );

                    List<Long> coaIds = chartOfAccounts.stream()
                            .map(ChartOfAccount::getId)
                            .toList();

                    expenses = expenseRepo
                            .findByOrganizationIdAndExpenseCOAIdInAndCreatedDateBetween(
                                    requestDTO.getId(),
                                    coaIds,
                                    startDate,
                                    endDate,
                                    pageable
                            );
                }

                // Case 3: No Account Group selected (All Misc Expenses)
                else {

                    expenses = expenseRepo
                            .findByOrgAndCoaOrTitleWithinDate(
                                    requestDTO.getId(),
                                    startDate,
                                    endDate,
                                    "Miscellaneous Expense",
                                    com.rem.backend.enums.ExpenseType.MISCELLANEOUS,
                                    pageable
                            );
                }

                Set<Long> expenseCoaIds = expenses.getContent().stream()
                        .map(Expense::getExpenseCOAId)
                        .filter(id -> id != null && id != 0)
                        .collect(Collectors.toSet());

                Map<Long, ChartOfAccount> coaMap = coaRepo.findAllById(expenseCoaIds)
                        .stream()
                        .collect(Collectors.toMap(ChartOfAccount::getId, Function.identity()));

                expenses = expenses.map(expense -> {

                    ChartOfAccount coa = coaMap.get(expense.getExpenseCOAId());
                    if (coa != null) {
                        expense.setExpenseAccountName(
                                coa.getAccountGroup().getName() + " - " + coa.getName()
                        );
                    }

                    return expense;
                });

            } else if (requestDTO.getExpenseType().equals(com.rem.backend.enums.ExpenseType.ALL)) {

                expenses = expenseRepo
                        .findAllByOrganizationIdAndCreatedDateBetween(
                                requestDTO.getId(),
                                startDate,
                                endDate,
                                pageable
                        );

                Set<Long> expenseCoaIds = expenses.getContent().stream()
                        .map(Expense::getExpenseCOAId)
                        .filter(id -> id != null && id != 0)
                        .collect(Collectors.toSet());

                Map<Long, ChartOfAccount> coaMap = coaRepo.findAllById(expenseCoaIds)
                        .stream()
                        .collect(Collectors.toMap(ChartOfAccount::getId, Function.identity()));

                expenses = expenses.map(expense -> {

                    if (expense.getExpenseCOAId() != 0) {
                        ChartOfAccount coa = coaMap.get(expense.getExpenseCOAId());
                        if (coa != null) {
                            expense.setExpenseAccountName(
                                    coa.getAccountGroup().getName() + " - " + coa.getName()
                            );
                        }
                    } else if(expense.getExpenseType().equals(com.rem.backend.enums.ExpenseType.CONSTRUCTION)) {
                        expense.setExpenseAccountName("Construction Inventory");
                    }


                    return expense;
                });
            }

            return ResponseMapper.buildResponse(Responses.SUCCESS, expenses);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getPayableExpenseList(FilterPaginationRequest request, Pageable pageable) {

        Page<Expense> expenses = null;
        try {

            ValidationService.validate(request.getId(), "organization");


            if (request.getId2() == 0) {
                expenses = expenseRepo.
                        findAllByOrganizationIdAndCreditAmountGreaterThan(request.getId(), 0.0, pageable);
            } else {

                expenses = expenseRepo.
                        findAllByOrganizationIdAndVendorAccountIdAndCreditAmountGreaterThan(request.getId(),
                                request.getId2(), 0.0, pageable);
            }


            return ResponseMapper.buildResponse(Responses.SUCCESS, expenses);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getExpenseDetails(long expenseId) {

        try {

            List<ExpenseDetail> expenseDetails = new ArrayList<>();
            ValidationService.validate(expenseId, "expenseId");


            Optional<Expense> expenseOptional = expenseRepo.findById(expenseId);

            if (expenseOptional.isEmpty())
                throw new IllegalArgumentException("Invalid Expense");

            Expense expense = expenseOptional.get();
            expenseDetails = expenseDetailRepo.findByExpenseIdOrderByCreatedDateDesc(expenseId);

            Map<String, Object> data = new HashMap<>();
            data.put("expense", expense);
            data.put("expenseDetail", expenseDetails);


            return ResponseMapper.buildResponse(Responses.SUCCESS, data);
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }

    }


    private static boolean sameAmount(double a, double b) {
        return Double.isFinite(a) && Double.isFinite(b)
                && Math.abs(a - b) <= Math.max(0.0000001, 4 * Math.ulp(Math.max(Math.abs(a), Math.abs(b))));
    }

    private void validateExpenseAmounts(Expense expense) {
        double paid = expense.getAmountPaid();
        double credit = expense.getCreditAmount();
        double total = expense.getTotalAmount();
        if (!Double.isFinite(paid) || !Double.isFinite(credit) || !Double.isFinite(total)
                || paid < 0 || credit < 0 || total <= 0 || !sameAmount(paid + credit, total)
                || (expense.getExpenseType() == com.rem.backend.enums.ExpenseType.MISCELLANEOUS && credit > 0)) {
            throw new IllegalArgumentException("Total must be positive and equal paid plus credit; amounts cannot be negative");
        }
    }

    private void validateExpenseReferences(Expense expense) {
        if (expense.getExpenseType() != com.rem.backend.enums.ExpenseType.CONSTRUCTION
                && expense.getExpenseType() != com.rem.backend.enums.ExpenseType.MISCELLANEOUS)
            throw new IllegalArgumentException("Invalid expense type");
        OrganizationAccount account = organizationAccountRepo.findById(expense.getOrganizationAccountId())
                .orElseThrow(() -> new IllegalArgumentException("Invalid Organization Account"));
        if (account.getOrganizationId() != expense.getOrganizationId())
            throw new IllegalArgumentException("Organization account belongs to another organization");
        if (expense.getExpenseType() == com.rem.backend.enums.ExpenseType.CONSTRUCTION) {
            ValidationService.validate(expense.getProjectId(), "Project");
            ValidationService.validate(expense.getVendorAccountId(), "Vendor");
            Project project = null;
            if (expense.getProjectId() > 0) {
                project = projectRepo.findById(expense.getProjectId())
                        .orElseThrow(() -> new IllegalArgumentException("Invalid Project"));
                if (project.getOrganizationId() != expense.getOrganizationId())
                    throw new IllegalArgumentException("Project belongs to another organization");
            }
            if (expense.getUnitId() != null && expense.getUnitId() > 0) {
                Unit unit = entityManager.find(Unit.class, expense.getUnitId());
                Floor floor = unit == null ? null : entityManager.find(Floor.class, unit.getFloorId());
                if (project == null || floor == null || floor.getProjectId() != project.getProjectId())
                    throw new IllegalArgumentException("Unit does not belong to the project");
            }
            VendorAccount vendor = vendorAccountRepo.findByIdForUpdate(expense.getVendorAccountId())
                    .orElseThrow(() -> new IllegalArgumentException("Invalid Vendor"));
            if (vendor.getOrganizationId() != expense.getOrganizationId())
                throw new IllegalArgumentException("Vendor belongs to another organization");
        }
    }

    private VendorPayment ensureEditableExpense(Expense expense) {
        if (expense.getExpenseType() == com.rem.backend.enums.ExpenseType.HISTORICAL)
            throw new IllegalArgumentException("Historical expense cannot be edited or deleted");
        if (expense.getPdcStatus() != null || pdcRecordRepo.findByExpenseId(expense.getId()).isPresent())
            throw new IllegalArgumentException("PDC expense cannot be edited or deleted");
        List<ExpenseDetail> details = expenseDetailRepo.findByExpenseIdOrderByCreatedDateDesc(expense.getId());
        if (details.size() != 1 || !sameAmount(details.get(0).getAmountPaid(), expense.getAmountPaid()))
            throw new IllegalArgumentException("Settled or inconsistent expense cannot be edited or deleted");
        OrganizationAccountDetail orgDetail = organizationAccountDetailRepo.findByExpenseId(expense.getId())
                .orElseThrow(() -> new IllegalArgumentException("Expense account history is missing"));
        if (orgDetail.getOrganizationAcctId() != expense.getOrganizationAccountId()
                || !sameAmount(orgDetail.getAmount(), expense.getAmountPaid()))
            throw new IllegalArgumentException("Expense account history is inconsistent");
        if (expense.getExpenseType() == com.rem.backend.enums.ExpenseType.CONSTRUCTION) {
            VendorAccount vendor = vendorAccountRepo.findByIdForUpdate(expense.getVendorAccountId())
                    .orElseThrow(() -> new IllegalArgumentException("Invalid Vendor"));
            if (vendor.getOrganizationId() != expense.getOrganizationId())
                throw new IllegalArgumentException("Vendor belongs to another organization");
            if (Objects.equals(vendor.getHistoryExpenseId(), expense.getId()))
                throw new IllegalArgumentException("Historical expense cannot be edited or deleted");
            List<VendorPayment> linked = vendorAccountDetailRepo.findByVendorAccountIdOrderByIdAsc(vendor.getId())
                    .stream().filter(payment -> payment.getExpenseId() == expense.getId()).collect(Collectors.toList());
            if (linked.size() != 1)
                throw new IllegalArgumentException("Expense vendor history is missing or ambiguous");
            VendorPayment payment = linked.get(0);
            if (payment.getVendorPaymentType() == VendorPaymentType.DUE_CLEARANCE
                    || payment.getVendorPaymentType() == VendorPaymentType.PDC_CLEARANCE)
                throw new IllegalArgumentException("PDC-cleared expense (full clearance via DUE_CLEARANCE or partial via PDC_CLEARANCE) cannot be edited or deleted via generic expense update/delete");
            if ((payment.getVendorPaymentType() != null && payment.getVendorPaymentType() != VendorPaymentType.DIRECT_PURCHASE)
                    || !sameAmount(payment.getAmountPaid(), expense.getAmountPaid())
                    || !sameAmount(payment.getCreditAmount(), expense.getCreditAmount()))
                throw new IllegalArgumentException("Settled or PDC expense cannot be edited or deleted");
            if (vendor.getTotalCreditAmount() + 0.0000001 < expense.getCreditAmount()
                    || vendor.getTotalAmountPaid() + 0.0000001 < expense.getAmountPaid()
                    || vendor.getTotalAmount() + 0.0000001 < expense.getTotalAmount())
                throw new IllegalArgumentException("Vendor balances cannot safely reverse this expense");
            return payment;
        }
        return null;
    }

    private TransactionType purchaseTransactionType(Expense expense) {
        return expense.getCreditAmount() == 0 ? TransactionType.DEBIT
                : expense.getAmountPaid() == 0 ? TransactionType.CREDIT : TransactionType.DEBIT_CREDIT;
    }

    private void shiftPurchaseBalances(long vendorId, long paymentId, double creditDelta, boolean includePayment) {
        if (creditDelta == 0) return;
        List<VendorPayment> payments = vendorAccountDetailRepo.findByVendorAccountIdOrderByIdAsc(vendorId);
        for (VendorPayment payment : payments) {
            if (payment.getId() > paymentId || (includePayment && payment.getId() == paymentId)) {
                double balance = payment.getBalanceAmount() + creditDelta;
                if (!Double.isFinite(balance) || (creditDelta < 0 && balance < -0.0000001))
                    throw new IllegalArgumentException("Vendor history cannot safely reverse this purchase");
                payment.setBalanceAmount(balance);
                vendorAccountDetailRepo.save(payment);
            }
        }
    }

    @Transactional
    public Map<String, Object> addExpense(Expense expense, String loggedInUser) {

        try {
            ValidationService.validate(loggedInUser, "logged in user");
            ValidationService.validate(expense.getExpenseType(), "expense type");
            ValidationService.validate(expense.getAmountPaid(), "amount paid");
            ValidationService.validate(expense.getTotalAmount(), "total amount");
            ValidationService.validate(expense.getOrganizationId(), "organization id");
            ValidationService.validate(expense.getPaymentType(), "payment type");
            ValidationService.validate(expense.getOrganizationAccountId(), "organization account id");
            if (expense.getId() != 0 || expense.getPdcStatus() != null)
                throw new IllegalArgumentException("Invalid new expense");


            // ── PDC MODE: determine if this is a Post-Dated Cheque ──────────
            // PDC flow is triggered when paymentType == CHEQUE


            boolean isPdc = expense.getPaymentType() != null && expense.getPaymentType().equals(PaymentType.CHEQUE);

            if (isPdc) {
                if (!Double.isFinite(expense.getTotalAmount()) || expense.getTotalAmount() <= 0)
                    throw new IllegalArgumentException("PDC total amount must be greater than zero");
                validateExpenseReferences(expense);
                // DELEGATE TO PDC SERVICE - DO NOT CREATE EXPENSE
                // PDC validations
                if (expense.getChequeNumber() == null || expense.getChequeNumber().isBlank())
                    throw new IllegalArgumentException("Cheque number is required for PDC payments");
                if (expense.getChequeDate() == null)
                    throw new IllegalArgumentException("Cheque date is required for PDC payments");
                if (expense.getChequeDate().isBefore(java.time.LocalDate.now()))
                    throw new IllegalArgumentException("Cheque date must be today or a future date");
                if (expense.getAmountPaid() <= 0 && expense.getTotalAmount() <= 0)
                    throw new IllegalArgumentException("Amount must be greater than 0 for PDC payments");

                // Convert Expense to PdcRecord
                PdcRecord pdcRecord = new PdcRecord();
                pdcRecord.setOrganizationId(expense.getOrganizationId());
                pdcRecord.setVendorAccountId(expense.getVendorAccountId());
                pdcRecord.setProjectId(expense.getProjectId());
                pdcRecord.setUnitId(expense.getUnitId());
                pdcRecord.setExpenseTypeId(expense.getExpenseTypeId());
                pdcRecord.setOrganizationAccountId(expense.getOrganizationAccountId());
                pdcRecord.setAmount(expense.getTotalAmount()); // Use total amount for PDC
                pdcRecord.setChequeNumber(expense.getChequeNumber());
                pdcRecord.setChequeDate(expense.getChequeDate());
                pdcRecord.setBankName(expense.getBankName());
                pdcRecord.setTitle(expense.getExpenseTitle() != null ? expense.getExpenseTitle() : "PDC Payment");
                pdcRecord.setComments(expense.getComments());


                Optional<OrganizationAccount> organizationAccountOptional = organizationAccountRepo.findById(expense.getOrganizationAccountId());
                if (!organizationAccountOptional.isPresent())
                    throw new IllegalArgumentException("Invalid Account");
//
                // Create journal entry for expense (double-entry bookkeeping)
//                journalEntryService.createJournalEntryForExpense(expense, organizationAccountOptional.get(), loggedInUser);

                // Delegate to PdcPaymentService
                return pdcPaymentService.createPdcRecord(pdcRecord, loggedInUser);
            }

            // ── CASH / CREDIT: existing flow ────────────────────────────

            validateExpenseAmounts(expense);
            validateExpenseReferences(expense);
            if (expense.getExpenseType() == com.rem.backend.enums.ExpenseType.CONSTRUCTION) {
                ValidationService.validate(expense.getExpenseTypeId(), "expense type");
                ExpenseType type = expenseTypeRepo.findById(expense.getExpenseTypeId())
                        .orElseThrow(() -> new IllegalArgumentException("Invalid Expense Type"));
                if (type.getOrganizationId() != expense.getOrganizationId())
                    throw new IllegalArgumentException("Expense type belongs to another organization");
            }
            OrganizationAccountDetail organizationAccountDetail = new OrganizationAccountDetail();

            Optional<OrganizationAccount> organizationAccountOptional = organizationAccountRepo.findById(expense.getOrganizationAccountId());

            if (!organizationAccountOptional.isPresent())
                throw new IllegalArgumentException("Invalid Account");


            OrganizationAccount organizationAccountValidate = organizationAccountOptional.get();
            double remainingAmount = organizationAccountValidate.getTotalAmount() - expense.getAmountPaid();

            if (remainingAmount < 0)
                throw new IllegalArgumentException("Not Enough Funds for this account");

            double updatedCreditBalance = 0;
            if (expense.getExpenseType().equals(com.rem.backend.enums.ExpenseType.CONSTRUCTION)) {

                ValidationService.validate(expense.getProjectId(), "Project");
                ValidationService.validate(expense.getVendorAccountId(), "Vendor");
                ValidationService.validate(expense.getOrganizationAccountId(), "Organization Account");

                Optional<VendorAccount> accountOptional = vendorAccountRepo.findByIdForUpdate(expense.getVendorAccountId());
                if (!accountOptional.isPresent())
                    throw new IllegalArgumentException("Invalid Vendor");


                VendorAccount vendorAccount = accountOptional.get();
                vendorAccount.setTotalAmount(vendorAccount.getTotalAmount() + expense.getTotalAmount());
                vendorAccount.setTotalAmountPaid(vendorAccount.getTotalAmountPaid() + expense.getAmountPaid());
                updatedCreditBalance = vendorAccount.getTotalCreditAmount() + expense.getCreditAmount();
                vendorAccount.setTotalCreditAmount(updatedCreditBalance);
                vendorAccountRepo.save(vendorAccount);


                Optional<ExpenseType> expenseTypeOptional = expenseTypeRepo.findById(expense.getExpenseTypeId());
                if (!expenseTypeOptional.isPresent())
                    throw new IllegalArgumentException("Invalid Expense Type");


                if (expense.getProjectId() > 0l) {
                    Optional<Project> projectOptional = projectRepo.findById(expense.getProjectId());
                    if (!projectOptional.isPresent())
                        throw new IllegalArgumentException("Invalid Project!");


                    Project project = projectOptional.get();
                    expense.setProjectName(project.getName());
                    project.setConstructionAmount(project.getConstructionAmount() + expense.getTotalAmount());
                    project.setTotalAmount(project.getTotalAmount() + expense.getTotalAmount());
                    project.setUpdatedBy(loggedInUser);
                    projectRepo.save(project);
                }
                expense.setVendorName(accountOptional.get().getName());
                expense.setExpenseTitle(expenseTypeOptional.get().getName());
                organizationAccountDetail.setProjectId(expense.getProjectId());
                expense.setExpenseCOAId(journalEntryService.getConstructionInventoryControlAccount(expense.getOrganizationId()).getId());

//                if (expense.getCreditAmount() > 0){
//                    // adding organization detail only for credit so transaction history filled
//                    OrganizationAccountDetail organizationAccountDetailCredit = new OrganizationAccountDetail();
//                    organizationAccountDetailCredit.setAccountName("");
//                    organizationAccountDetailCredit.setComments("Material Purchased as Credit");
//                    organizationAccountDetailCredit.setExpenseId(expense.getId());
//                    organizationAccountDetailCredit.setOrganizationAcctId(expense.getOrganizationAccountId());
//                    organizationAccountDetailCredit.setAmount(expense.getCreditAmount());
//                    organizationAccountDetailCredit.setProjectId(expense.getProjectId());
//                    organizationAccountDetailCredit.setProjectName(expense.getProjectName());
//                    organizationAccountDetailCredit.setCreatedBy(loggedInUser);
//                    organizationAccountDetailCredit.setUpdatedBy(loggedInUser);
//                    organizationAccountDetailCredit.setTransactionType(TransactionType.DEBIT); // this is wrong but this works for now
//                    organizationAccountDetailRepo.save(organizationAccountDetailCredit);
//                }

            } else {
                expense.setExpenseTitle("Miscellaneous Expense");

            }


            expense.setUpdatedBy(loggedInUser);
            expense.setCreatedBy(loggedInUser);
            expense.setPaymentStatus(expense.getCreditAmount() == 0 ? PaymentStatus.PAID : getPaymentStatus(expense));
            expense = expenseRepo.save(expense);


            organizationAccountDetail.setExpenseId(expense.getId());
            organizationAccountDetail.setComments(expense.getComments());
            organizationAccountDetail.setAmount(expense.getAmountPaid());
            organizationAccountDetail.setTransactionCategory(TransactionCategory.CUSTOMER_PAYMENT);
            organizationAccountDetail.setOrganizationAcctId(expense.getOrganizationAccountId());
            OrganizationAccount organizationAccount = organizationAccountService.deductFromOrgAcct(organizationAccountDetail, loggedInUser);
            expense.setOrgAccountTitle(organizationAccount.getName());


            ExpenseDetail expenseDetail = new ExpenseDetail();
            expenseDetail.setExpenseId(expense.getId());
            expenseDetail.setAmountPaid(expense.getAmountPaid());
            expenseDetail.setOrganizationAccountId(expense.getOrganizationAccountId());
            expenseDetail.setOrganizationAccountTitle(organizationAccount.getName());
            expenseDetail.setExpenseTitle(expense.getExpenseTitle());
            expenseDetail.setPaymentType(expense.getPaymentType());
            expenseDetail.setPaymentDocNo(expense.getPaymentDocNo());
            expenseDetail.setPaymentDocDate(expense.getPaymentDocDate());

            if (!expenseDetail.getPaymentType().equals(PaymentType.CHEQUE) &&
                    !expenseDetail.getPaymentType().equals(PaymentType.PAY_ORDER)) {
                expenseDetail.setPaymentDocDate(null);
                expenseDetail.setPaymentDocNo(null);
            }

            expenseDetail.setExpenseTitle(expense.getExpenseTitle());
            expenseDetail.setUpdatedBy(loggedInUser);
            expenseDetail.setCreatedBy(loggedInUser);
            expenseDetailRepo.save(expenseDetail);


            if (expense.getExpenseType().equals(com.rem.backend.enums.ExpenseType.CONSTRUCTION)) {
                VendorPayment vendorPayment = new VendorPayment();
                vendorPayment.setAmountPaid(expense.getAmountPaid());
                vendorPayment.setOrganizationAccountId(expense.getOrganizationAccountId());
                vendorPayment.setCreditAmount(expense.getCreditAmount());
                vendorPayment.setBalanceAmount(updatedCreditBalance);
                vendorPayment.setProjectId(expense.getProjectId());
                vendorPayment.setProjectId(expense.getProjectId());
                vendorPayment.setVendorPaymentType(VendorPaymentType.DIRECT_PURCHASE);
                if (expense.getCreditAmount() == 0) {
                    vendorPayment.setTransactionType(TransactionType.DEBIT);
                } else if (expense.getAmountPaid() == 0) {
                    vendorPayment.setTransactionType(TransactionType.CREDIT);
                } else {
                    vendorPayment.setTransactionType(TransactionType.DEBIT_CREDIT);
                }
                vendorPayment.setVendorAccountId(expense.getVendorAccountId());
                vendorPayment.setVendorAccountId(expense.getVendorAccountId());
                vendorPayment.setExpenseId(expense.getId());
                vendorPayment.setComments(expense.getComments());
                vendorPayment.setPaymentMethodType(expense.getPaymentType());
                vendorPayment.setPaymentDocNo(expenseDetail.getPaymentDocNo());
                vendorPayment.setPaymentDocDate(expenseDetail.getPaymentDocDate());
                vendorAccountService.addPaymentHistory(vendorPayment, loggedInUser);
            }

            // Create journal entry for expense (double-entry bookkeeping)
            journalEntryService.createJournalEntryForExpense(expense, organizationAccount, loggedInUser);

            return ResponseMapper.buildResponse(Responses.SUCCESS, expense);
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }

    }

    @Transactional
    public Map<String, Object> updateExpense(Expense newExpense, String loggedInUser) {

        try {
            ValidationService.validate(newExpense.getId(), "Expense");
            ValidationService.validate(loggedInUser, "logged in user");
            ValidationService.validate(newExpense.getExpenseType(), "newExpense type");
            ValidationService.validate(newExpense.getAmountPaid(), "amount paid");
            ValidationService.validate(newExpense.getTotalAmount(), "total amount");
            ValidationService.validate(newExpense.getOrganizationId(), "organization id");
            ValidationService.validate(newExpense.getOrganizationAccountId(), "organization account id");

            boolean isExpenseTypeChanges = false;

            Expense oldExpense = entityManager.find(Expense.class, newExpense.getId(), LockModeType.PESSIMISTIC_WRITE);
            if (oldExpense == null)
                throw new IllegalArgumentException("Invalid Expense!");
            if (!Objects.equals(oldExpense.getOrganizationId(), newExpense.getOrganizationId()))
                throw new IllegalArgumentException("Expense organization cannot be changed");
            validateExpenseAmounts(newExpense);
            TreeSet<Long> vendorIds = new TreeSet<>();
            if (oldExpense.getExpenseType() == com.rem.backend.enums.ExpenseType.CONSTRUCTION
                    && oldExpense.getVendorAccountId() != null)
                vendorIds.add(oldExpense.getVendorAccountId());
            if (newExpense.getExpenseType() == com.rem.backend.enums.ExpenseType.CONSTRUCTION
                    && newExpense.getVendorAccountId() != null)
                vendorIds.add(newExpense.getVendorAccountId());
            for (Long vendorId : vendorIds)
                vendorAccountRepo.findByIdForUpdate(vendorId)
                        .orElseThrow(() -> new IllegalArgumentException("Invalid Vendor"));
            VendorPayment originalPurchase = ensureEditableExpense(oldExpense);
            validateExpenseReferences(oldExpense);
            validateExpenseReferences(newExpense);
            newExpense.setOrgAccountTitle(organizationAccountRepo.findById(newExpense.getOrganizationAccountId()).get().getName());
            if (newExpense.getExpenseType() == com.rem.backend.enums.ExpenseType.CONSTRUCTION) {
                ValidationService.validate(newExpense.getExpenseTypeId(), "expense type");
                ExpenseType type = expenseTypeRepo.findById(newExpense.getExpenseTypeId())
                        .orElseThrow(() -> new IllegalArgumentException("Invalid Expense Type"));
                if (type.getOrganizationId() != newExpense.getOrganizationId())
                    throw new IllegalArgumentException("Expense type belongs to another organization");
                newExpense.setExpenseTitle(type.getName());
                newExpense.setVendorName(vendorAccountRepo.findByIdForUpdate(newExpense.getVendorAccountId()).get().getName());
                if (newExpense.getProjectId() > 0) {
                    newExpense.setProjectName(projectRepo.findById(newExpense.getProjectId()).orElseThrow(
                            () -> new IllegalArgumentException("Invalid Project")).getName());
                } else {
                    newExpense.setProjectName("");
                }
                if (oldExpense.getExpenseType() == com.rem.backend.enums.ExpenseType.CONSTRUCTION)
                    newExpense.setExpenseCOAId(oldExpense.getExpenseCOAId());
                else
                    newExpense.setExpenseCOAId(journalEntryService.getConstructionInventoryControlAccount(newExpense.getOrganizationId()).getId());
            }
            if (newExpense.getPaymentType() == null) {
                ExpenseDetail original = expenseDetailRepo.findByExpenseIdOrderByCreatedDateDesc(oldExpense.getId()).get(0);
                newExpense.setPaymentType(original.getPaymentType());
                newExpense.setPaymentDocNo(original.getPaymentDocNo());
                newExpense.setPaymentDocDate(original.getPaymentDocDate());
            }
            newExpense.setCreatedBy(oldExpense.getCreatedBy());
            newExpense.setCreatedDate(oldExpense.getCreatedDate());
            newExpense.setUpdatedBy(loggedInUser);
            newExpense.setPdcStatus(oldExpense.getPdcStatus());
            newExpense.setChequeNumber(oldExpense.getChequeNumber());
            newExpense.setChequeDate(oldExpense.getChequeDate());
            newExpense.setBankName(oldExpense.getBankName());

            if (!newExpense.getExpenseType().equals(oldExpense.getExpenseType())) {
                isExpenseTypeChanges = true;
                if (newExpense.getExpenseType().equals(com.rem.backend.enums.ExpenseType.MISCELLANEOUS)) {

                    Optional<VendorAccount> vendorAccountOptional = vendorAccountRepo.findByIdForUpdate(oldExpense.getVendorAccountId());
                    if (vendorAccountOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Vendor Account!");

                    VendorAccount vendorAccount = vendorAccountOptional.get();
                    VendorPayment vendorPayment = originalPurchase;

                    shiftPurchaseBalances(vendorAccount.getId(), vendorPayment.getId(), -vendorPayment.getCreditAmount(), false);
                    vendorAccount.setTotalAmount(vendorAccount.getTotalAmount() - oldExpense.getTotalAmount());
                    vendorAccount.setTotalAmountPaid(vendorAccount.getTotalAmountPaid() - vendorPayment.getAmountPaid());
                    vendorAccount.setTotalCreditAmount(vendorAccount.getTotalCreditAmount() - vendorPayment.getCreditAmount());
                    vendorAccount.setUpdatedBy(loggedInUser);
                    vendorAccountRepo.save(vendorAccount);

                    vendorAccountDetailRepo.delete(vendorPayment);

                    newExpense.setProjectId(0l);
                    newExpense.setProjectName("");
                    newExpense.setUnitId(null);
                    newExpense.setVendorAccountId(0l);
                    newExpense.setVendorName("");
                    newExpense.setExpenseTitle("Miscellaneous Expense");


                    Optional<Project> projectOptional = projectRepo.findById(oldExpense.getProjectId());
                    if (projectOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Project!");

                    Project oldProject = projectOptional.get();

                    oldProject.setTotalAmount(oldProject.getTotalAmount() - oldExpense.getTotalAmount());
                    oldProject.setConstructionAmount(oldProject.getConstructionAmount() - oldExpense.getTotalAmount());
                    oldProject.setUpdatedBy(loggedInUser);


                    projectRepo.save(oldProject);


                } else if (newExpense.getExpenseType().equals(com.rem.backend.enums.ExpenseType.CONSTRUCTION)) {

                    Optional<Project> projectOptional = projectRepo.findById(newExpense.getProjectId());
                    if (projectOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Project!");


                    Optional<VendorAccount> vendorAccountOptional = vendorAccountRepo.findByIdForUpdate(newExpense.getVendorAccountId());
                    if (vendorAccountOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Vendor Account!");

                    Optional<ExpenseType> expenseTypeOptional = expenseTypeRepo.findById(newExpense.getExpenseTypeId());
                    if (!expenseTypeOptional.isPresent())
                        throw new IllegalArgumentException("Invalid Expense Type");

                    VendorAccount vendorAccount = vendorAccountOptional.get();


//                    TODO :: ADD NEW ROWS FOR VENDOR ACCOUNT AND DETAIL

                    vendorAccount.setTotalAmount(vendorAccount.getTotalAmount() + newExpense.getTotalAmount());
                    vendorAccount.setTotalAmountPaid(vendorAccount.getTotalAmountPaid() + newExpense.getAmountPaid());
                    vendorAccount.setTotalCreditAmount(vendorAccount.getTotalCreditAmount() + newExpense.getCreditAmount());
                    vendorAccountRepo.save(vendorAccount);


                    VendorPayment vendorPayment = new VendorPayment();
                    vendorPayment.setAmountPaid(newExpense.getAmountPaid());
                    vendorPayment.setOrganizationAccountId(newExpense.getOrganizationAccountId());
                    vendorPayment.setCreditAmount(newExpense.getCreditAmount());
                    vendorPayment.setBalanceAmount(vendorAccount.getTotalCreditAmount());
                    vendorPayment.setVendorPaymentType(VendorPaymentType.DIRECT_PURCHASE);
                    vendorPayment.setProjectId(newExpense.getProjectId());
                    vendorPayment.setProjectId(newExpense.getProjectId());
                    if (newExpense.getCreditAmount() == 0) {
                        vendorPayment.setTransactionType(TransactionType.DEBIT);
                    } else if (newExpense.getAmountPaid() == 0) {
                        vendorPayment.setTransactionType(TransactionType.CREDIT);
                    } else {
                        vendorPayment.setTransactionType(TransactionType.DEBIT_CREDIT);
                    }
                    vendorPayment.setVendorAccountId(newExpense.getVendorAccountId());
                    vendorPayment.setVendorAccountId(newExpense.getVendorAccountId());
                    vendorPayment.setExpenseId(newExpense.getId());
                    vendorPayment.setComments(newExpense.getComments());
                    vendorPayment.setPaymentMethodType(newExpense.getPaymentType());
                    vendorPayment.setPaymentDocNo(newExpense.getPaymentDocNo());
                    vendorPayment.setPaymentDocDate(newExpense.getPaymentDocDate());
                    vendorAccountService.addPaymentHistory(vendorPayment, loggedInUser);


                    newExpense.setVendorName(vendorAccount.getName());


                    Optional<Project> newProjectOptional = projectRepo.findById(newExpense.getProjectId());
                    if (newProjectOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Updated Project!");

                    Project newProject = newProjectOptional.get();


                    newExpense.setProjectName(newProject.getName());
                    newExpense.setExpenseTitle(expenseTypeOptional.get().getName());

                    double updatedConstructionAmount = newProject.getConstructionAmount() + (newExpense.getTotalAmount());
                    double updatedTotalAmount = newProject.getTotalAmount() + (newExpense.getTotalAmount());

                    newProject.setTotalAmount(updatedTotalAmount);
                    newProject.setConstructionAmount(updatedConstructionAmount);
                    newProject.setUpdatedBy(loggedInUser);

                    projectRepo.save(newProject);

                }
            }

            expenseDetailRepo.deleteByExpenseId(oldExpense.getId());

            if (newExpense.getExpenseType().equals(com.rem.backend.enums.ExpenseType.CONSTRUCTION)) {

                ValidationService.validate(newExpense.getProjectId(), "Project");
                ValidationService.validate(newExpense.getVendorAccountId(), "Vendor");

                if (!Objects.equals(newExpense.getOrganizationAccountId(), oldExpense.getOrganizationAccountId())) {

                    Optional<OrganizationAccount> organizationAccountOptional = organizationAccoutRepo.findById(oldExpense.getOrganizationAccountId());
                    if (organizationAccountOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Organization Account!");


                    Optional<OrganizationAccountDetail> organizationAccountDetailOptional = organizationAccountDetailRepo.findByExpenseId(oldExpense.getId());
                    if (organizationAccountDetailOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Organization Account Detail!");

                    OrganizationAccount organizationAccount = organizationAccountOptional.get();
                    OrganizationAccountDetail organizationAccountDetail = organizationAccountDetailOptional.get();

                    organizationAccount.setTotalAmount(organizationAccount.getTotalAmount() + organizationAccountDetail.getAmount());
                    organizationAccount.setUpdatedBy(loggedInUser);
                    organizationAccoutRepo.save(organizationAccount);

                    organizationAccountDetailRepo.delete(organizationAccountDetail);

                    organizationAccountDetail = new OrganizationAccountDetail();

                    organizationAccountDetail.setExpenseId(newExpense.getId());
                    organizationAccountDetail.setComments(newExpense.getComments());
                    organizationAccountDetail.setAmount(newExpense.getAmountPaid());
                    organizationAccountDetail.setOrganizationAcctId(newExpense.getOrganizationAccountId());
                    organizationAccountDetail.setProjectId(newExpense.getProjectId());
                    organizationAccountDetail.setTransactionCategory(TransactionCategory.CUSTOMER_PAYMENT);

//                    TODO :: ADD NEW ROWS IN ORG ACCOUNT DETAIL

                    organizationAccount = organizationAccountService.deductFromOrgAcct(organizationAccountDetail, loggedInUser);

                    newExpense.setOrgAccountTitle(organizationAccount.getName());

                } else {


                    Optional<OrganizationAccount> organizationAccountOptional = organizationAccoutRepo.findById(newExpense.getOrganizationAccountId());
                    if (organizationAccountOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Organization Account!");


                    Optional<OrganizationAccountDetail> organizationAccountDetailOptional = organizationAccountDetailRepo.findByExpenseId(newExpense.getId());
                    if (organizationAccountDetailOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Organization Account Detail!");

                    OrganizationAccount organizationAccount = organizationAccountOptional.get();
                    OrganizationAccountDetail organizationAccountDetail = organizationAccountDetailOptional.get();

                    double latestAmountOrg = organizationAccount.getTotalAmount() + (oldExpense.getAmountPaid() - newExpense.getAmountPaid());
                    if (latestAmountOrg < 0)
                        throw new IllegalArgumentException("Not enough funds for this account");
                    organizationAccount.setTotalAmount(latestAmountOrg);
                    organizationAccount.setUpdatedBy(loggedInUser);
                    organizationAccoutRepo.save(organizationAccount);

                    organizationAccountDetail.setAmount(newExpense.getAmountPaid());
                    organizationAccountDetail.setProjectId(newExpense.getProjectId());
                    organizationAccountDetail.setComments(newExpense.getComments());
                    organizationAccountDetail.setUpdatedBy(loggedInUser);
                    organizationAccountDetailRepo.save(organizationAccountDetail);
                }

                if (isExpenseTypeChanges == false) {

                    Optional<Project> projectOptional = projectRepo.findById(oldExpense.getProjectId());
                    if (projectOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Project!");

                    Project oldProject = projectOptional.get();

                    Optional<VendorAccount> vendorAccountOptional = vendorAccountRepo.findByIdForUpdate(oldExpense.getVendorAccountId());
                    if (vendorAccountOptional.isEmpty())
                        throw new IllegalArgumentException("Invalid Vendor Account!");

                    VendorAccount vendorAccount = vendorAccountOptional.get();
                    VendorPayment vendorPayment = originalPurchase;

                    if (!Objects.equals(newExpense.getVendorAccountId(), oldExpense.getVendorAccountId())) {

                        shiftPurchaseBalances(vendorAccount.getId(), vendorPayment.getId(), -vendorPayment.getCreditAmount(), false);
                        vendorAccount.setTotalAmountPaid(vendorAccount.getTotalAmountPaid() - vendorPayment.getAmountPaid());
                        vendorAccount.setTotalCreditAmount(vendorAccount.getTotalCreditAmount() - vendorPayment.getCreditAmount());
                        vendorAccount.setTotalAmount(vendorAccount.getTotalAmount() - oldExpense.getTotalAmount());

                        vendorAccountRepo.save(vendorAccount);
                        vendorAccountDetailRepo.delete(vendorPayment);

//                    TODO :: ADD NEW ROWS FOR VENDOR ACCOUNT AND DETAIL


                        Optional<VendorAccount> accountOptional = vendorAccountRepo.findByIdForUpdate(newExpense.getVendorAccountId());
                        if (!accountOptional.isPresent())
                            throw new IllegalArgumentException("Invalid Vendor");

                        vendorAccount = accountOptional.get();
                        vendorAccount.setTotalAmount(vendorAccount.getTotalAmount() + newExpense.getTotalAmount());
                        vendorAccount.setTotalAmountPaid(vendorAccount.getTotalAmountPaid() + newExpense.getAmountPaid());
                        vendorAccount.setTotalCreditAmount(vendorAccount.getTotalCreditAmount() + newExpense.getCreditAmount());
                        vendorAccountRepo.save(vendorAccount);


                        vendorPayment = new VendorPayment();
                        vendorPayment.setAmountPaid(newExpense.getAmountPaid());
                        vendorPayment.setOrganizationAccountId(newExpense.getOrganizationAccountId());
                        vendorPayment.setCreditAmount(newExpense.getCreditAmount());
                        vendorPayment.setBalanceAmount(vendorAccount.getTotalCreditAmount());
                        vendorPayment.setVendorPaymentType(VendorPaymentType.DIRECT_PURCHASE);
                        vendorPayment.setProjectId(newExpense.getProjectId());
                        vendorPayment.setProjectId(newExpense.getProjectId());
                        if (newExpense.getCreditAmount() == 0) {
                            vendorPayment.setTransactionType(TransactionType.DEBIT);
                        } else if (newExpense.getAmountPaid() == 0) {
                            vendorPayment.setTransactionType(TransactionType.CREDIT);
                        } else {
                            vendorPayment.setTransactionType(TransactionType.DEBIT_CREDIT);
                        }
                        vendorPayment.setVendorAccountId(newExpense.getVendorAccountId());
                        vendorPayment.setVendorAccountId(newExpense.getVendorAccountId());
                        vendorPayment.setExpenseId(newExpense.getId());
                        vendorPayment.setComments(newExpense.getComments());
                        vendorPayment.setPaymentMethodType(newExpense.getPaymentType());
                        vendorPayment.setPaymentDocNo(newExpense.getPaymentDocNo());
                        vendorPayment.setPaymentDocDate(newExpense.getPaymentDocDate());
                        vendorAccountService.addPaymentHistory(vendorPayment, loggedInUser);


                        newExpense.setVendorName(vendorAccount.getName());

                    } else {

                        shiftPurchaseBalances(vendorAccount.getId(), vendorPayment.getId(),
                                newExpense.getCreditAmount() - vendorPayment.getCreditAmount(), true);
                        double totalPaidAmount = vendorAccount.getTotalAmountPaid() + (newExpense.getAmountPaid() - oldExpense.getAmountPaid());
                        double totalCreditAmount = vendorAccount.getTotalCreditAmount() + (newExpense.getCreditAmount() - oldExpense.getCreditAmount());
                        double totalAmount = vendorAccount.getTotalAmount() + newExpense.getTotalAmount() - oldExpense.getTotalAmount();

                        vendorAccount.setTotalAmount(totalAmount);
                        vendorAccount.setTotalAmountPaid(totalPaidAmount);
                        vendorAccount.setTotalCreditAmount(totalCreditAmount);

                        vendorAccountRepo.save(vendorAccount);

                        vendorPayment.setCreditAmount(newExpense.getCreditAmount());
                        vendorPayment.setAmountPaid(newExpense.getAmountPaid());
                        vendorPayment.setTransactionType(purchaseTransactionType(newExpense));
                        vendorPayment.setVendorPaymentType(VendorPaymentType.DIRECT_PURCHASE);
                        vendorPayment.setOrganizationAccountId(newExpense.getOrganizationAccountId());
                        vendorPayment.setProjectId(newExpense.getProjectId());
                        vendorPayment.setComments(newExpense.getComments());
                        vendorPayment.setPaymentMethodType(newExpense.getPaymentType());
                        vendorPayment.setPaymentDocNo(newExpense.getPaymentDocNo());
                        vendorPayment.setPaymentDocDate(newExpense.getPaymentDocDate());
                        vendorPayment.setUpdatedBy(loggedInUser);

                        vendorAccountDetailRepo.save(vendorPayment);
                    }

                    if (!Objects.equals(newExpense.getProjectId(), oldExpense.getProjectId())) {

                        Optional<Project> newProjectOptional = projectRepo.findById(newExpense.getProjectId());
                        if (newProjectOptional.isEmpty())
                            throw new IllegalArgumentException("Invalid Updated Project!");

                        oldProject.setTotalAmount(oldProject.getTotalAmount() - oldExpense.getTotalAmount());
                        oldProject.setConstructionAmount(oldProject.getConstructionAmount() - oldExpense.getTotalAmount());
                        oldProject.setUpdatedBy(loggedInUser);

                        projectRepo.save(oldProject);


                        Project newProject = newProjectOptional.get();

                        double updatedConstructionAmount = newProject.getConstructionAmount() + (newExpense.getTotalAmount());
                        double updatedTotalAmount = newProject.getTotalAmount() + (newExpense.getTotalAmount());

                        newProject.setTotalAmount(updatedTotalAmount);
                        newProject.setConstructionAmount(updatedConstructionAmount);
                        newProject.setUpdatedBy(loggedInUser);

                        projectRepo.save(newProject);

                        newExpense.setProjectName(newProject.getName());


                    } else {

                        double updatedConstructionAmount = oldProject.getConstructionAmount() + (newExpense.getTotalAmount() - oldExpense.getTotalAmount());
                        double updatedTotalAmount = oldProject.getTotalAmount() + (newExpense.getTotalAmount() - oldExpense.getTotalAmount());

                        oldProject.setUpdatedBy(loggedInUser);
                        oldProject.setConstructionAmount(updatedConstructionAmount);
                        oldProject.setTotalAmount(updatedTotalAmount);

                        projectRepo.save(oldProject);
                    }
                }


            } // handling type change
            else if (newExpense.getExpenseType().equals(com.rem.backend.enums.ExpenseType.MISCELLANEOUS)) {

                Optional<OrganizationAccount> organizationAccountOptional = organizationAccoutRepo.findById(oldExpense.getOrganizationAccountId());
                if (organizationAccountOptional.isEmpty())
                    throw new IllegalArgumentException("Invalid Organization Account!");


                Optional<OrganizationAccountDetail> organizationAccountDetailOptional = organizationAccountDetailRepo.findByExpenseId(newExpense.getId());
                if (organizationAccountDetailOptional.isEmpty())
                    throw new IllegalArgumentException("Invalid Organization Account Detail!");

                OrganizationAccount organizationAccount = organizationAccountOptional.get();
                OrganizationAccountDetail organizationAccountDetail = organizationAccountDetailOptional.get();

                if (!Objects.equals(newExpense.getOrganizationAccountId(), oldExpense.getOrganizationAccountId())) {

                    organizationAccount.setTotalAmount(organizationAccount.getTotalAmount() + organizationAccountDetail.getAmount());
                    organizationAccount.setUpdatedBy(loggedInUser);
                    organizationAccoutRepo.save(organizationAccount);

                    organizationAccountDetailRepo.delete(organizationAccountDetail);

                    organizationAccountDetail = new OrganizationAccountDetail();

                    organizationAccountDetail.setExpenseId(newExpense.getId());
                    organizationAccountDetail.setComments(newExpense.getComments());
                    organizationAccountDetail.setAmount(newExpense.getAmountPaid());
                    organizationAccountDetail.setOrganizationAcctId(newExpense.getOrganizationAccountId());
                    organizationAccountDetail.setTransactionCategory(TransactionCategory.CUSTOMER_PAYMENT);

//                    TODO :: ADD NEW ROWS IN ORG ACCOUNT DETAIL

                    OrganizationAccount updatedAccount = organizationAccountService.deductFromOrgAcct(organizationAccountDetail, loggedInUser);
                    newExpense.setOrgAccountTitle(updatedAccount.getName());


                } else {

                    double latestAmountOrg = organizationAccount.getTotalAmount() + (oldExpense.getAmountPaid() - newExpense.getAmountPaid());
                    if (latestAmountOrg < 0)
                        throw new IllegalArgumentException("Not enough funds for this account");
                    organizationAccount.setTotalAmount(latestAmountOrg);
                    organizationAccount.setUpdatedBy(loggedInUser);
                    organizationAccoutRepo.save(organizationAccount);

                    organizationAccountDetail.setAmount(newExpense.getAmountPaid());
                    organizationAccountDetail.setProjectId(0);
                    organizationAccountDetail.setComments(newExpense.getComments());
                    organizationAccountDetail.setUpdatedBy(loggedInUser);
                    organizationAccountDetailRepo.save(organizationAccountDetail);
                }
            } // handling type change

            newExpense.setPaymentStatus(newExpense.getCreditAmount() == 0 ? PaymentStatus.PAID : getPaymentStatus(newExpense));

            newExpense = expenseRepo.save(newExpense);

            ExpenseDetail expenseDetail = new ExpenseDetail();
            expenseDetail.setExpenseId(newExpense.getId());
            expenseDetail.setAmountPaid(newExpense.getAmountPaid());
            expenseDetail.setOrganizationAccountId(newExpense.getOrganizationAccountId());
            expenseDetail.setOrganizationAccountTitle(newExpense.getOrgAccountTitle());
            expenseDetail.setExpenseTitle(newExpense.getExpenseTitle());
            expenseDetail.setPaymentType(newExpense.getPaymentType());
            expenseDetail.setPaymentDocNo(newExpense.getPaymentDocNo());
            expenseDetail.setPaymentDocDate(newExpense.getPaymentDocDate());
            expenseDetail.setUpdatedBy(loggedInUser);
            expenseDetail.setCreatedBy(loggedInUser);
            expenseDetailRepo.save(expenseDetail);


            return ResponseMapper.buildResponse(Responses.SUCCESS, newExpense);
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }

    }

    @Transactional
    public Map<String, Object> deleteExpense(long expenseId, String loggedInUser) {

        try {

            Expense expense = entityManager.find(Expense.class, expenseId, LockModeType.PESSIMISTIC_WRITE);
            if (expense == null)
                throw new IllegalArgumentException("Invalid Expense");

            ValidationService.validate(expense.getId(), "Expense");
            ValidationService.validate(loggedInUser, "logged in user");
            ValidationService.validate(expense.getExpenseType(), "newExpense type");
            ValidationService.validate(expense.getAmountPaid(), "amount paid");
            ValidationService.validate(expense.getTotalAmount(), "total amount");
            ValidationService.validate(expense.getOrganizationId(), "organization id");
            ValidationService.validate(expense.getOrganizationAccountId(), "organization account id");
            VendorPayment originalPurchase = ensureEditableExpense(expense);
            validateExpenseReferences(expense);
            if (organizationAccountDetailRepo.findByExpenseId(expense.getId()).isEmpty())
                throw new IllegalArgumentException("Invalid Organization Account Detail");

            if (expense.getExpenseType().equals(com.rem.backend.enums.ExpenseType.CONSTRUCTION)) {


                Optional<Project> projectOptional = projectRepo.findById(expense.getProjectId());
                if (projectOptional.isPresent()) {
                    Project project = projectOptional.get();
                    project.setConstructionAmount(project.getConstructionAmount() - expense.getTotalAmount());
                    project.setTotalAmount(project.getTotalAmount() - expense.getTotalAmount());
                    project.setUpdatedBy(loggedInUser);
                    projectRepo.save(project);
                }

                Optional<OrganizationAccount> orgAccountOptional = organizationAccoutRepo.findById(expense.getOrganizationAccountId());
                if (orgAccountOptional.isPresent()) {
                    OrganizationAccount account = orgAccountOptional.get();
                    account.setTotalAmount(account.getTotalAmount() + expense.getAmountPaid());
                    account.setUpdatedBy(loggedInUser);
                    organizationAccoutRepo.save(account);
                    organizationAccountDetailRepo.deleteByExpenseId(expense.getId());
                }

                Optional<VendorAccount> vendorAccountOptional = vendorAccountRepo.findByIdForUpdate(expense.getVendorAccountId());
                if (vendorAccountOptional.isPresent()) {
                    VendorAccount account = vendorAccountOptional.get();
                    shiftPurchaseBalances(account.getId(), originalPurchase.getId(), -originalPurchase.getCreditAmount(), false);
                    account.setTotalAmount(account.getTotalAmount() - expense.getTotalAmount());
                    account.setTotalCreditAmount(account.getTotalCreditAmount() - expense.getCreditAmount());
                    account.setTotalAmountPaid(account.getTotalAmountPaid() - expense.getAmountPaid());
                    account.setUpdatedBy(loggedInUser);
                    vendorAccountRepo.save(account);
                    vendorAccountDetailRepo.delete(originalPurchase);
                }

            } else {

                Optional<OrganizationAccount> orgAccountOptional = organizationAccoutRepo.findById(expense.getOrganizationAccountId());
                if (orgAccountOptional.isPresent()) {
                    OrganizationAccount account = orgAccountOptional.get();
                    account.setTotalAmount(account.getTotalAmount() + expense.getAmountPaid());
                    account.setUpdatedBy(loggedInUser);
                    organizationAccoutRepo.save(account);
                    organizationAccountDetailRepo.deleteByExpenseId(expense.getId());
                }
            }

            expenseDetailRepo.deleteByExpenseId(expense.getId());
            expenseRepo.delete(expense);


            return ResponseMapper.buildResponse(Responses.SUCCESS, "Successfully Deleted!");

        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    // PAYING BACK TO VENDOR
    @Transactional
    public Map<String, Object> addExpenseDetail(ExpenseDetail expenseDetail, String loggedInUser) {

        try {

            ValidationService.validate(expenseDetail.getExpenseId(), "expense id");
            ValidationService.validate(expenseDetail.getAmountPaid(), "amount");
            ValidationService.validate(expenseDetail.getOrganizationAccountId(), "org account");
            ValidationService.validate(expenseDetail.getPaymentType(), "payment type");
            ValidationService.validate(loggedInUser, "loggedInUser");
            if (expenseDetail.getId() != 0 || !Double.isFinite(expenseDetail.getAmountPaid())
                    || expenseDetail.getAmountPaid() <= 0)
                throw new IllegalArgumentException("A new payment must have a positive amount");

            Expense expense = entityManager.find(Expense.class, expenseDetail.getExpenseId(), LockModeType.PESSIMISTIC_WRITE);
            if (expense == null)
                throw new IllegalArgumentException("Invalid Expense!");


            Optional<OrganizationAccount> organizationAccountOptional = organizationAccoutRepo.findById(expenseDetail.getOrganizationAccountId());
            if (organizationAccountOptional.isEmpty())
                throw new IllegalArgumentException("Invalid Account!");

            OrganizationAccount organizationAccount = organizationAccountOptional.get();
            if (expense.getExpenseType() != com.rem.backend.enums.ExpenseType.CONSTRUCTION
                    && expense.getExpenseType() != com.rem.backend.enums.ExpenseType.HISTORICAL)
                throw new IllegalArgumentException("Expense has no vendor debt");
            if (expense.getPdcStatus() != null || pdcRecordRepo.findByExpenseId(expense.getId()).isPresent())
                throw new IllegalArgumentException("PDC expenses cannot be settled here");
            validateExpenseAmounts(expense);
            if (organizationAccount.getOrganizationId() != expense.getOrganizationId())
                throw new IllegalArgumentException("Organization account belongs to another organization");
            if (expenseDetail.getAmountPaid() > expense.getCreditAmount())
                throw new IllegalArgumentException("Exceed to total Amount!");
            VendorAccount vendorAccount = vendorAccountRepo.findByIdForUpdate(expense.getVendorAccountId())
                    .orElseThrow(() -> new IllegalArgumentException("Invalid Vendor"));
            if (vendorAccount.getOrganizationId() != expense.getOrganizationId())
                throw new IllegalArgumentException("Vendor belongs to another organization");
            if (vendorAccount.getTotalCreditAmount() < expenseDetail.getAmountPaid())
                throw new IllegalArgumentException("Payment exceeds vendor credit");
            List<VendorPayment> linkedPayments = vendorAccountDetailRepo.findByVendorAccountIdOrderByIdAsc(vendorAccount.getId())
                    .stream().filter(payment -> payment.getExpenseId() == expense.getId()).collect(Collectors.toList());
            boolean hasPurchase = linkedPayments.stream()
                    .anyMatch(payment -> payment.getVendorPaymentType() == null
                            || payment.getVendorPaymentType() == VendorPaymentType.DIRECT_PURCHASE);
            if (linkedPayments.stream().anyMatch(payment -> payment.getVendorPaymentType() == VendorPaymentType.PDC_CLEARANCE)
                    || (expense.getExpenseType() == com.rem.backend.enums.ExpenseType.CONSTRUCTION
                    && !hasPurchase && linkedPayments.stream()
                    .anyMatch(payment -> payment.getVendorPaymentType() == VendorPaymentType.DUE_CLEARANCE)))
                throw new IllegalArgumentException("PDC or clearance expense cannot be settled here");
            double remainingExpenseCredit = expense.getCreditAmount() - expenseDetail.getAmountPaid();
            expense.setAmountPaid(remainingExpenseCredit == 0 ? expense.getTotalAmount()
                    : expense.getAmountPaid() + expenseDetail.getAmountPaid());
            expense.setCreditAmount(remainingExpenseCredit);
            expense.setPaymentStatus(getPaymentStatus(expense));
            expenseRepo.save(expense);

//          SETTLING ORG ACCOUNT
            OrganizationAccountDetail organizationAccountDetail = new OrganizationAccountDetail();
            organizationAccountDetail.setProjectId(expense.getProjectId() == null ? 0 : expense.getProjectId());
            organizationAccountDetail.setComments("Paying Debt of " + expense.getVendorName() + " for " + expense.getExpenseTitle());
            organizationAccountDetail.setAmount(expenseDetail.getAmountPaid());
            organizationAccountDetail.setTransactionCategory(TransactionCategory.CUSTOMER_PAYMENT);
            organizationAccountDetail.setOrganizationAcctId(expenseDetail.getOrganizationAccountId());
            organizationAccountService.deductFromOrgAcct(organizationAccountDetail, loggedInUser);


//          SETTLING VENDOR ACCOUNT
            vendorAccount.setTotalAmountPaid(vendorAccount.getTotalAmountPaid() + expenseDetail.getAmountPaid());
            double remainingCreditBalance = vendorAccount.getTotalCreditAmount() - expenseDetail.getAmountPaid();
            vendorAccount.setTotalCreditAmount(remainingCreditBalance);
            vendorAccountRepo.save(vendorAccount);


            VendorPayment vendorPayment = new VendorPayment();
            vendorPayment.setAmountPaid(expenseDetail.getAmountPaid());
            vendorPayment.setBalanceAmount(remainingCreditBalance);
            vendorPayment.setOrganizationAccountId(expenseDetail.getOrganizationAccountId());
            vendorPayment.setVendorPaymentType(VendorPaymentType.DUE_CLEARANCE);
            vendorPayment.setPaymentMethodType(expenseDetail.getPaymentType());
            if (expenseDetail.getPaymentType() == PaymentType.CHEQUE || expenseDetail.getPaymentType() == PaymentType.PAY_ORDER) {
                vendorPayment.setPaymentDocNo(expenseDetail.getPaymentDocNo());
                vendorPayment.setPaymentDocDate(expenseDetail.getPaymentDocDate());
            }

            vendorPayment.setProjectId(expense.getProjectId() == null ? 0 : expense.getProjectId());
            vendorPayment.setTransactionType(TransactionType.DEBIT);
            vendorPayment.setVendorAccountId(expense.getVendorAccountId());
            vendorPayment.setExpenseId(expense.getId());
            vendorAccountService.addPaymentHistory(vendorPayment, loggedInUser);


            expenseDetail.setExpenseTitle(expense.getExpenseTitle());
            expenseDetail.setOrganizationAccountTitle(organizationAccount.getName());
            expenseDetail.setCreatedBy(loggedInUser);
            expenseDetail.setUpdatedBy(loggedInUser);

            if (!expenseDetail.getPaymentType().equals(PaymentType.CHEQUE) &&
                    !expenseDetail.getPaymentType().equals(PaymentType.PAY_ORDER)) {
                expenseDetail.setPaymentDocDate(null);
                expenseDetail.setPaymentDocNo(null);
            }

            expenseDetailRepo.save(expenseDetail);

            // Create journal entry for expense detail (double-entry bookkeeping)
            journalEntryService.createJournalEntryForExpenseDetail(expense, organizationAccount,
                    expenseDetail.getAmountPaid(), loggedInUser);

            return ResponseMapper.buildResponse(Responses.SUCCESS, expenseDetail);
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> addExpenseType(ExpenseType expense, String loggedInUser) {

        try {
            ValidationService.validate(loggedInUser, "logged in user");
            ValidationService.validate(expense.getOrganizationId(), "organization");
            ValidationService.validate(expense.getName(), "expense type");

            boolean exists = expenseTypeRepo.existsByNameContainingIgnoreCaseAndOrganizationId(expense.getName(), expense.getOrganizationId());
            if (exists)
                throw new IllegalArgumentException("Expense type already exists");


            expense.setCreatedBy(loggedInUser);
            expense.setUpdatedBy(loggedInUser);
            return ResponseMapper.buildResponse(Responses.SUCCESS, expenseTypeRepo.save(expense));
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> updateExpenseType(ExpenseType expense, String loggedInUser) {

        try {
            ValidationService.validate(loggedInUser, "logged in user");
            ValidationService.validate(expense.getOrganizationId(), "organization");
            ValidationService.validate(expense.getName(), "expense type");


            expense.setCreatedBy(loggedInUser);
            expense.setUpdatedBy(loggedInUser);
            return ResponseMapper.buildResponse(Responses.SUCCESS, expenseTypeRepo.save(expense));
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    public Map<String, Object> getAllExpenseType(long orgId, Pageable pageable) {
        try {
            return ResponseMapper.buildResponse(Responses.SUCCESS, expenseTypeRepo.findAllByOrganizationId(orgId, pageable));
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getAllExpenseType(long orgId) {
        try {
            return ResponseMapper.buildResponse(Responses.SUCCESS, expenseTypeRepo.findAllByOrganizationId(orgId));
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getExpenseTypeById(long id) {

        try {

            ValidationService.validate(id, "expense");

            Optional<ExpenseType> expenseType = expenseTypeRepo.findById(id);

            if (expenseType.isEmpty())
                throw new IllegalArgumentException("Invalid Expense Type");

            return ResponseMapper.buildResponse(Responses.SUCCESS, expenseType.get());
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getExpenseById(long id) {

        try {

            ValidationService.validate(id, "expense");

            Optional<Expense> expenseOptional = expenseRepo.findById(id);

            if (expenseOptional.isEmpty())
                throw new IllegalArgumentException("Invalid Expense");

            return ResponseMapper.buildResponse(Responses.SUCCESS, expenseOptional.get());
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }
}
