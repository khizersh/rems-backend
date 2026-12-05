package com.rem.backend.service;

import com.rem.backend.dto.analytic.CountStateByTenureRequest;
import com.rem.backend.dto.analytic.DateRangeRequest;
import com.rem.backend.dto.analytic.RevenueCashFlowRequest;
import com.rem.backend.dto.commonRequest.FilterPaginationRequest;
import com.rem.backend.accountmanagement.entity.OrganizationAccountDetail;
import com.rem.backend.enums.TransactionType;
import com.rem.backend.repository.*;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.Utility;
import com.rem.backend.utility.ValidationService;
import com.rem.backend.usermanagement.repository.UserRepo;
import com.rem.backend.usermanagement.entity.User;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.TreeMap;

@AllArgsConstructor
@Service
@Slf4j
public class RevenueAnalysisService {

    private final ProjectService projectService;
    private final ExpenseRepo expenseRepo;
    private final CustomerAccountRepo customerAccountRepo;
    private final BookingRepository bookingRepository;
    private final OrganizationAccoutRepo organizationAccoutRepo;
    private final VendorAccountRepo vendorAccountRepo;
    private final RevenueCashFlowRepository cashFlowRepository;
    private final UserRepo userRepo;

    private static final DateTimeFormatter CASH_FLOW_DATE =
            DateTimeFormatter.ofPattern("d-M-uuuu").withResolverStyle(ResolverStyle.STRICT);

    public record FlowAmounts(BigDecimal received, BigDecimal paid, BigDecimal net,
                              BigDecimal transferIn, BigDecimal transferOut, BigDecimal unknown,
                              long transactionCount) {}

    public record AccountCashFlow(Long accountId, String accountName, BigDecimal currentBalance,
                                  FlowAmounts period) {}

    public record MonthlyCashFlow(String month, FlowAmounts period) {}

    public record CurrentBalances(BigDecimal accountBalance, BigDecimal customerReceivables,
                                  BigDecimal vendorPayables) {}

    public record CashFlowOverview(long organizationId, Long accountId, LocalDate startDate, LocalDate endDate,
                                   CurrentBalances currentBalances, FlowAmounts period,
                                   List<AccountCashFlow> accounts, List<MonthlyCashFlow> monthly,
                                   List<String> limitations) {}

    private record CashFlowFilter(long organizationId, Long accountId, LocalDate start, LocalDate end) {}

    private static class FlowAccumulator {
        private BigDecimal received = BigDecimal.ZERO;
        private BigDecimal paid = BigDecimal.ZERO;
        private BigDecimal transferIn = BigDecimal.ZERO;
        private BigDecimal transferOut = BigDecimal.ZERO;
        private BigDecimal unknown = BigDecimal.ZERO;
        private long count;

        void add(RevenueCashFlowRepository.MonthlyAccountFlow row) {
            received = received.add(row.received());
            paid = paid.add(row.paid());
            transferIn = transferIn.add(row.transferIn());
            transferOut = transferOut.add(row.transferOut());
            unknown = unknown.add(row.unknown());
            count += row.transactionCount();
        }

        FlowAmounts result() {
            return new FlowAmounts(received, paid, received.subtract(paid), transferIn, transferOut, unknown, count);
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getCashFlowOverview(RevenueCashFlowRequest request, String username) {
        try {
            CashFlowFilter filter = validateCashFlowFilter(request, username);
            List<RevenueCashFlowRepository.AccountBalance> balances =
                    cashFlowRepository.findAccountBalances(filter.organizationId(), filter.accountId());
            List<RevenueCashFlowRepository.MonthlyAccountFlow> rows = cashFlowRepository.findMonthlyBreakdown(
                    filter.organizationId(), filter.accountId(), filter.start().atStartOfDay(),
                    filter.end().plusDays(1).atStartOfDay());

            FlowAccumulator overall = new FlowAccumulator();
            Map<Long, FlowAccumulator> accounts = new HashMap<>();
            Map<YearMonth, FlowAccumulator> months = new TreeMap<>();
            for (RevenueCashFlowRepository.MonthlyAccountFlow row : rows) {
                overall.add(row);
                accounts.computeIfAbsent(row.accountId(), ignored -> new FlowAccumulator()).add(row);
                months.computeIfAbsent(YearMonth.of(row.year(), row.month()), ignored -> new FlowAccumulator()).add(row);
            }

            BigDecimal balance = BigDecimal.ZERO;
            List<AccountCashFlow> accountResults = new ArrayList<>();
            for (RevenueCashFlowRepository.AccountBalance account : balances) {
                balance = balance.add(account.currentBalance());
                accountResults.add(new AccountCashFlow(account.accountId(), account.accountName(),
                        account.currentBalance(), accounts.getOrDefault(account.accountId(), new FlowAccumulator()).result()));
            }
            List<MonthlyCashFlow> monthly = months.entrySet().stream()
                    .map(entry -> new MonthlyCashFlow(entry.getKey().toString(), entry.getValue().result()))
                    .toList();
            Double receivables = customerAccountRepo.getTotalReceiveableAmountByOrganizationId(filter.organizationId());
            double payables = vendorAccountRepo.findTotalPayableByOrgId(filter.organizationId());
            CurrentBalances current = new CurrentBalances(balance,
                    receivables == null ? BigDecimal.ZERO : BigDecimal.valueOf(receivables),
                    BigDecimal.valueOf(payables));
            CashFlowOverview result = new CashFlowOverview(filter.organizationId(), filter.accountId(),
                    filter.start(), filter.end(), current, overall.result(), accountResults, monthly,
                    List.of(
                            "Received and paid are account movements, not revenue, expense, or profit.",
                            "Internal transfers are identified from their generated comments; historical classifications may be incomplete.",
                            "Undeposited customer payments and vendor payments without an organization account are excluded from account cash flow.",
                            "Account balances and organization-wide receivables and payables are current snapshots, not balances at the selected end date.",
                            "Unknown includes unrecognized directions and non-positive amounts; its total is signed.",
                            "Historical records can be edited or deleted; stored account directions and vendor balances may require reconciliation."
                    ));
            return ResponseMapper.buildResponse(Responses.SUCCESS, result);
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            log.error("Failed to load revenue cash flow overview", e);
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getCashFlowActivity(RevenueCashFlowRequest request, String username) {
        try {
            CashFlowFilter filter = validateCashFlowFilter(request, username);
            if (request.getPage() < 0 || request.getSize() < 1 || request.getSize() > 100) {
                throw new IllegalArgumentException("Page must be nonnegative and size must be between 1 and 100");
            }
            String direction = request.getDirection() == null ? "ALL" : request.getDirection().trim().toUpperCase(java.util.Locale.ROOT);
            if (!List.of("ALL", "RECEIVED", "PAID", "TRANSFER", "UNKNOWN").contains(direction)) {
                throw new IllegalArgumentException("Direction must be ALL, RECEIVED, PAID, TRANSFER, or UNKNOWN");
            }
            Page<RevenueCashFlowRepository.Activity> activity = cashFlowRepository.findPage(
                    filter.organizationId(), filter.accountId(), filter.start().atStartOfDay(),
                    filter.end().plusDays(1).atStartOfDay(), direction,
                    PageRequest.of(request.getPage(), request.getSize()));
            return ResponseMapper.buildResponse(Responses.SUCCESS, activity);
        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            log.error("Failed to load revenue cash flow activity", e);
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    private CashFlowFilter validateCashFlowFilter(RevenueCashFlowRequest request, String username) {
        if (request == null || username == null || username.isBlank()) {
            throw new IllegalArgumentException("Request and logged-in user are required");
        }
        User user = userRepo.findByUsernameAndIsActiveTrue(username)
                .orElseThrow(() -> new IllegalArgumentException("Active user not found"));
        long organizationId = user.getOrganizationId();
        if (organizationId <= 0) {
            throw new IllegalArgumentException("User organization is required");
        }
        if (request.getStartDate() == null || request.getStartDate().isBlank()
                || request.getEndDate() == null || request.getEndDate().isBlank()) {
            throw new IllegalArgumentException("Start date and end date are required");
        }
        LocalDate start;
        LocalDate end;
        try {
            start = LocalDate.parse(request.getStartDate(), CASH_FLOW_DATE);
            end = LocalDate.parse(request.getEndDate(), CASH_FLOW_DATE);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Dates must use the format d-M-yyyy", e);
        }
        if (start.isAfter(end)) {
            throw new IllegalArgumentException("Start date cannot be after end date");
        }
        if (start.getYear() < 1000 || end.getYear() > 9999
                || end.equals(LocalDate.of(9999, 12, 31))) {
            throw new IllegalArgumentException("Dates must be within the supported database date range");
        }
        if (request.getAccountId() != null) {
            if (request.getAccountId() <= 0 || organizationAccoutRepo
                    .findByIdAndOrganizationId(request.getAccountId(), organizationId).isEmpty()) {
                throw new IllegalArgumentException("Account does not belong to the organization");
            }
        }
        return new CashFlowFilter(organizationId, request.getAccountId(), start, end);
    }

    public Map<String, Object> getOrgAccountRevenue(FilterPaginationRequest filterPaginationRequest) {
        Map<String, Object> response = new HashMap<>();
        double sum = 0.0;
        try {
            ValidationService.validate(filterPaginationRequest.getFilteredBy(), "project id");

            switch (filterPaginationRequest.getFilteredBy()) {
                case "organization":
                    sum = organizationAccoutRepo.getTotalAmountByOrganizationId(filterPaginationRequest.getId());
                    break;
                case "account":
                    sum = organizationAccoutRepo.getTotalAmountByOrganizationIdAndAccountId(filterPaginationRequest.getId(), filterPaginationRequest.getId2());
                    break;
                default:
                    sum = organizationAccoutRepo.getTotalAmountByOrganizationId(filterPaginationRequest.getId());
            }
            return ResponseMapper.buildResponse(Responses.SUCCESS, sum);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getExpenseDetailByTenure(CountStateByTenureRequest request) {
        try {
            ValidationService.validate(request.getTenure(), "tenure");
            ValidationService.validate(request.getOrgId(), "org id");


            Map<String, Object> data = expenseRepo.getExpenseSumsByOrgAndDays(request.getOrgId(), request.getTenure());
            return ResponseMapper.buildResponse(Responses.SUCCESS, data);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getRevenueDetails(long organizationId) {

        Map<String, Object> response = new HashMap<>();
        try {
            ValidationService.validate(organizationId, "organizationId");
            double receivableAmount = customerAccountRepo.getTotalReceiveableAmountByOrganizationId(organizationId);
            double payableAmount = vendorAccountRepo.findTotalPayableByOrgId(organizationId);
            response.put("totalReceivableAmount", receivableAmount);
            response.put("totalPayableAmount", payableAmount);

            return ResponseMapper.buildResponse(Responses.SUCCESS, response);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getRevenueDetailByDateRangeAndTransactionType(DateRangeRequest request , Pageable pageable) {
       Map<String , Object>  response = new HashMap<>();
        try {
            ValidationService.validate(request.getOrganizationId(), "organization id");
            ValidationService.validate(request.getTransactionType(), "transaction type");
            ValidationService.validate(request.getStartDate(), "start date");
            ValidationService.validate(request.getEndDate(), "end date");

            LocalDateTime startDate = Utility.getStartOfDay(request.getStartDate());
            LocalDateTime endDate = Utility.getEndOfDay(request.getEndDate());

            Double sum = 0.0;

            Page<OrganizationAccountDetail> list = null;
            if (request.getTransactionType() == null || request.getTransactionType().equals(TransactionType.DEBIT_CREDIT)) {
                list = organizationAccoutRepo.findTransactionsByOrgIdAndDateRange(
                        request.getOrganizationId(),
                        startDate,
                        endDate,
                         pageable);
                sum = organizationAccoutRepo.findSumBetweenDate(request.getOrganizationId(),
                        startDate,
                        endDate);
            } else {
                list = organizationAccoutRepo.
                        findTransactionsByOrgIdAndTypeAndDateRange(
                                request.getOrganizationId(),
                                request.getTransactionType().toString(),
                                startDate,
                                endDate,
                                pageable
                        );
                sum = organizationAccoutRepo.findSumBetweenDateByTransactionType(  request.getOrganizationId(),
                        request.getTransactionType().toString(),
                        startDate,
                        endDate);

            }

            response.put("pageData" , list);
            response.put("sum" , sum);

            return ResponseMapper.buildResponse(Responses.SUCCESS, response);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }



    public Map<String, Object> getOrganizationSalesByDateRange(DateRangeRequest request) {
        try {
            ValidationService.validate(request.getOrganizationId(), "organization id");
            ValidationService.validate(request.getStartDate(), "start date");
            ValidationService.validate(request.getEndDate(), "end date");

            LocalDateTime startDate = Utility.getStartOfDay(request.getStartDate());
            LocalDateTime endDate = Utility.getEndOfDay(request.getEndDate());
            List<Map<String, Object>> list = bookingRepository.findMonthlySalesByOrganizationAndDateRange(request.getOrganizationId() , startDate , endDate);
            return ResponseMapper.buildResponse(Responses.SUCCESS, list);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


}
