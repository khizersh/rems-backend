package com.rem.backend.customermanagement.service;


import com.rem.backend.accountingmanagement.service.JournalEntryService;
import com.rem.backend.organizationmanagement.enums.TransactionCategory;
import com.rem.backend.organizationmanagement.service.OrganizationAccountService;
import com.rem.backend.dto.booking.BookingCancellationRequest;
import com.rem.backend.dto.customerpayable.CustomerPayableDetailListDto;
import com.rem.backend.dto.customerpayable.CustomerPayableDto;
import com.rem.backend.dto.customerpayable.CustomerPayableFeeDetailListDto;
import com.rem.backend.customermanagement.entity.CustomerPayable;
import com.rem.backend.customermanagement.entity.CustomerPayableDetail;
import com.rem.backend.customermanagement.entity.CustomerPayableFeeDetail;
import com.rem.backend.organizationmanagement.entity.OrganizationAccountDetail;
import com.rem.backend.organizationmanagement.entity.OrganizationAccount;
import com.rem.backend.organizationmanagement.repository.OrganizationAccoutRepo;
import com.rem.backend.enums.CustomerPayableStatus;
import com.rem.backend.enums.FeeType;
import com.rem.backend.enums.TransactionType;
import com.rem.backend.customermanagement.repository.CustomerPayableDetailRepository;
import com.rem.backend.customermanagement.repository.CustomerPayableFeeDetailRepo;
import com.rem.backend.customermanagement.repository.CustomerPayableRepository;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.Utility;
import com.rem.backend.utility.ValidationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;


@Service
@RequiredArgsConstructor
public class CustomerPayableService {

    private final CustomerPayableRepository customerPayableRepository;
    private final CustomerPayableDetailRepository customerPayableDetailRepository;
    private final CustomerPayableFeeDetailRepo customerPayableFeeDetailRepo;
    private final OrganizationAccountService organizationAccountService;
    private final OrganizationAccoutRepo organizationAccountRepo;
    private final JournalEntryService journalEntryService;


    public Map<String, Object> getCustomerPayable(long bookingId, long unitId) {

        try {
            Optional<CustomerPayable> optional =
                    customerPayableRepository.findWithDetails(bookingId, unitId);

            if (optional.isEmpty()) {
                return ResponseMapper.buildResponse(
                        Responses.SYSTEM_FAILURE,
                        "Customer payable not found."
                );
            }

            CustomerPayable cp = optional.get();

            CustomerPayableDetailListDto detailDto =
                    CustomerPayableDetailListDto.fromEntityList(cp.getDetails());

            CustomerPayableFeeDetailListDto feeDto =
                    CustomerPayableFeeDetailListDto.fromEntityList(cp.getFeeDetails());

            CustomerPayableDto dto = CustomerPayableDto.map(cp, detailDto, feeDto);

            return ResponseMapper.buildResponse(Responses.SUCCESS, dto);

        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(
                    Responses.SYSTEM_FAILURE,
                    "Customer payable not found. System Exception"
            );
        }
    }


    public Map<String, Object> getCustomerPayableById(long customerPayableId) {

        try {
            Optional<CustomerPayable> optional =
                    customerPayableRepository.findById(customerPayableId);

            if (optional.isEmpty()) {
                return ResponseMapper.buildResponse(
                        Responses.SYSTEM_FAILURE,
                        "Customer payable not found."
                );
            }

            CustomerPayable cp = optional.get();

            CustomerPayableDetailListDto detailDto =
                    CustomerPayableDetailListDto.fromEntityList(cp.getDetails());

            CustomerPayableFeeDetailListDto feeDto =
                    CustomerPayableFeeDetailListDto.fromEntityList(cp.getFeeDetails());

            CustomerPayableDto dto = CustomerPayableDto.map(cp, detailDto, feeDto);

            return ResponseMapper.buildResponse(Responses.SUCCESS, dto);

        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(
                    Responses.SYSTEM_FAILURE,
                    "Customer payable not found. System Exception"
            );
        }
    }


    @Transactional
    public Map<String, Object> addPaymentDetail(
            long customerPayableId,
            CustomerPayableDetailListDto dtoList,
            String loggedInUser) {

        try {
            CustomerPayable customerPayable = customerPayableRepository.findByIdForUpdate(customerPayableId)
                    .orElseThrow(() -> new Exception("Customer Payable doesn't exist or is already cancelled"));
            if (dtoList == null || dtoList.getDetails() == null || dtoList.getDetails().isEmpty())
                throw new IllegalArgumentException("At least one refund payment detail is required");
            if (customerPayable.getBalanceAmount() <= 0
                    || CustomerPayableStatus.PAID.name().equalsIgnoreCase(customerPayable.getStatus()))
                throw new RuntimeException("This booking is already paid!.");

            if (dtoList.getDetails().stream().anyMatch(detail -> detail == null
                    || detail.getOrganizationAccountId() == null
                    || detail.getOrganizationAccountId() <= 0
                    || !Double.isFinite(detail.getAmount()) || detail.getAmount() <= 0))
                throw new IllegalArgumentException("Refund allocations must have a valid bank and positive amount");
            double totalSumOfAmount = dtoList.getDetails().stream()
                    .map(detail -> java.math.BigDecimal.valueOf(detail.getAmount()))
                    .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add).doubleValue();
            double totalPaid = customerPayable.getTotalPaid();
            double balance = customerPayable.getBalanceAmount();
            if (!Double.isFinite(totalSumOfAmount) || totalSumOfAmount > balance)
                throw new RuntimeException("Amount exceed balance amount!");

            for (CustomerPayableDetailListDto.Detail d : dtoList.getDetails()) {
                CustomerPayableDetail detail = new CustomerPayableDetail();
                detail.setCustomerPayable(customerPayable);
                detail.setPaymentType(d.getPaymentType());
                detail.setAmount(d.getAmount());
                detail.setChequeNo(d.getChequeNo());
                detail.setChequeDate(d.getChequeDate());
                detail.setCreatedBy(loggedInUser);
                detail.setUpdatedBy(loggedInUser);
                detail = customerPayableDetailRepository.save(detail);


                OrganizationAccountDetail organizationAccountDetail = getOrganizationAccountDetail(d, customerPayable);
                organizationAccountDetail.setCustomerPaymentDetailId(detail.getId());
                organizationAccountDetail.setProjectId(customerPayable.getBooking().getProjectId());
                organizationAccountDetail.setUnitSerialNo(customerPayable.getBooking().getUnitSerial());
                organizationAccountDetail.setTransactionCategory(TransactionCategory.REFUND);
                organizationAccountDetail.setComments(dtoList.getDetails().get(0).getComments());
                organizationAccountDetail.setCustomerName(customerPayable.getCustomer().getName());


                long organizationId = customerPayable.getCustomer().getOrganizationId();
                organizationAccountRepo.findByIdAndOrganizationIdForUpdate(
                                d.getOrganizationAccountId(), organizationId)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "Refund bank account does not belong to the customer organization"));


                organizationAccountService.deductFromOrgAcct(organizationAccountDetail, loggedInUser);
                totalPaid = totalPaid + d.getAmount();
                balance = balance - d.getAmount();
                journalEntryService.createJournalEntryForRefundPayment(
                        organizationId, organizationAccountDetail, d.getAmount(), customerPayable,
                        detail.getId(), loggedInUser);
            }


            customerPayable.setTotalPaid(totalPaid);
            customerPayable.setBalanceAmount(balance);

            if (customerPayable.getBalanceAmount() == 0) {
                customerPayable.setStatus(String.valueOf(CustomerPayableStatus.PAID));
            } else {
                customerPayable.setStatus(String.valueOf(CustomerPayableStatus.UNPAID));
            }

            customerPayableRepository.save(customerPayable);

            CustomerPayableFeeDetailListDto feeDto =
                    CustomerPayableFeeDetailListDto.fromEntityList(customerPayable.getFeeDetails());

            return ResponseMapper.buildResponse(Responses.SUCCESS, CustomerPayableDto.map(customerPayable, dtoList, feeDto));

        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    @Transactional
    public Map<String, Object> editFeesDetail(long feesId, BookingCancellationRequest.CustomerPayableFeesDto customerPayableFeeDetailDto,
                                              String loggedInUser) {

        try {

            CustomerPayable customerPayable = customerPayableRepository.findByFeeDetailIdForUpdate(feesId)
                    .orElseThrow(() -> new IllegalArgumentException("Customer payable fee detail not found"));
            CustomerPayableFeeDetail customerPayableFeeDetail = customerPayableFeeDetailRepo.findById(feesId)
                    .orElseThrow(() -> new IllegalArgumentException("Customer payable fee detail not found"));
            if (customerPayableFeeDetailDto == null || customerPayableFeeDetailDto.getType() == null
                    || !Double.isFinite(customerPayableFeeDetailDto.getValue())
                    || customerPayableFeeDetailDto.getValue() < 0) {
                throw new IllegalArgumentException("Refund fee details are invalid");
            }
            double grossAmount = customerPayable.getTotalPayable();
            double oldDeductions = customerPayable.getTotalDeductions();
            double calculatedAmount = Utility.calculateFee(grossAmount, customerPayableFeeDetailDto);
            double newDeductions = oldDeductions - customerPayableFeeDetail.getCalculatedAmount()
                    + calculatedAmount;
            double newRefund = grossAmount - newDeductions;
            if (!Double.isFinite(calculatedAmount) || calculatedAmount < 0
                    || newRefund < customerPayable.getTotalPaid()) {
                throw new IllegalArgumentException("Updated fees exceed the refundable amount remaining");
            }
            customerPayable.setTotalDeductions(newDeductions);
            customerPayable.setTotalRefund(newRefund);
            customerPayable.setBalanceAmount(newRefund - customerPayable.getTotalPaid());
            customerPayable.setStatus(customerPayable.getBalanceAmount() == 0
                    ? CustomerPayableStatus.PAID.name() : CustomerPayableStatus.UNPAID.name());

            customerPayableFeeDetail.setTitle(customerPayableFeeDetailDto.getTitle());
            customerPayableFeeDetail.setType(customerPayableFeeDetailDto.getType());
            customerPayableFeeDetail.setInputValue(customerPayableFeeDetailDto.getValue());
            customerPayableFeeDetail.setCalculatedAmount(calculatedAmount);
            customerPayableFeeDetail.setDeduction(true);
            customerPayableFeeDetail.setUpdatedBy(loggedInUser);

            journalEntryService.createJournalEntryForRefundFeeAdjustment(
                    customerPayable, oldDeductions, newDeductions, loggedInUser);
            customerPayableRepository.save(customerPayable);
            customerPayableFeeDetailRepo.save(customerPayableFeeDetail);


            CustomerPayableDetailListDto detailDto =
                    CustomerPayableDetailListDto.fromEntityList(customerPayable.getDetails());

            CustomerPayableFeeDetailListDto feeDto =
                    CustomerPayableFeeDetailListDto.fromEntityList(customerPayable.getFeeDetails());

            CustomerPayableDto dto = CustomerPayableDto.map(customerPayable, detailDto, feeDto);

            return ResponseMapper.buildResponse(Responses.SUCCESS, dto);
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }

    }


    @Transactional
    public Map<String, Object> editCustomerPayable(BookingCancellationRequest request, String loggedInUser) {

        try {
            ValidationService.validate(request.getCustomerPayableId(), "Invalid Customer Payable!");

            CustomerPayable customerPayable =
                    customerPayableRepository.findByIdForUpdate(request.getCustomerPayableId())
                            .orElseThrow(() -> new RuntimeException("CustomerPayable not found"));

            // 1️⃣ Update parent fields
            customerPayable.setReason(request.getReason());
            customerPayable.setUpdatedBy(loggedInUser);

            // 2️⃣ Existing feeDetails indexed by ID
            Map<Long, CustomerPayableFeeDetail> existingMap =
                    customerPayable.getFeeDetails().stream()
                            .filter(f -> f.getId() != null)
                            .collect(Collectors.toMap(
                                    CustomerPayableFeeDetail::getId,
                                    Function.identity()
                            ));

            // 3️⃣ Clear list BUT keep same reference
            customerPayable.getFeeDetails().clear();

            if (request.getFees() == null)
                throw new IllegalArgumentException("Fee list is required");
            double oldDeductions = customerPayable.getTotalDeductions();
            double grossAmount = customerPayable.getTotalPayable();
            double totalDeductions = 0;

            // 4️⃣ Process incoming fees
            for (BookingCancellationRequest.CustomerPayableFeesDto dto : request.getFees()) {
                ValidationService.validate(dto.getType(), "Invalid Fee Type!");
                ValidationService.validate(dto.getValue(), "Invalid Value!");
                if (!Double.isFinite(dto.getValue()) || dto.getValue() < 0)
                    throw new IllegalArgumentException("Fee value must be finite and non-negative");

                CustomerPayableFeeDetail fee;

                // Update existing
                if (dto.getId() != null && existingMap.containsKey(dto.getId())) {
                    fee = existingMap.get(dto.getId());
                }
                // Add new
                else {
                    fee = new CustomerPayableFeeDetail();
                    fee.setCustomerPayable(customerPayable);
                    fee.setCreatedBy(loggedInUser);
                }

                fee.setType(dto.getType());
                fee.setTitle(dto.getTitle());
                fee.setInputValue(dto.getValue());

                // Calculate amount
                double calculatedAmount;
                if (dto.getType() == FeeType.FIXED) {
                    calculatedAmount = dto.getValue();
                } else {
                    calculatedAmount = (grossAmount / 100) * dto.getValue();
                }
                if (!Double.isFinite(calculatedAmount) || calculatedAmount < 0)
                    throw new IllegalArgumentException("Calculated fee amount is invalid");

                fee.setCalculatedAmount(calculatedAmount);
                fee.setDeduction(true);

                totalDeductions += calculatedAmount;

                fee.setUpdatedBy(loggedInUser);
                customerPayable.getFeeDetails().add(fee);
            }

            // 5️⃣ Update totals
            customerPayable.setTotalRefund(grossAmount - totalDeductions);
            customerPayable.setBalanceAmount(customerPayable.getTotalRefund() - customerPayable.getTotalPaid());
            customerPayable.setTotalDeductions(totalDeductions);

            if (customerPayable.getTotalRefund() < customerPayable.getTotalPaid()) {
                throw new IllegalArgumentException("Refund amount is less than paid amount!");
            }

            customerPayable.setStatus(customerPayable.getBalanceAmount() == 0
                    ? CustomerPayableStatus.PAID.name() : CustomerPayableStatus.UNPAID.name());
            journalEntryService.createJournalEntryForRefundFeeAdjustment(
                    customerPayable, oldDeductions, totalDeductions, loggedInUser);
            // 6️⃣ Save (cascade handles children)
            customerPayableRepository.save(customerPayable);

            // 7️⃣ Return updated response
            CustomerPayableDetailListDto detailDto =
                    CustomerPayableDetailListDto.fromEntityList(customerPayable.getDetails());

            CustomerPayableFeeDetailListDto feeDto =
                    CustomerPayableFeeDetailListDto.fromEntityList(customerPayable.getFeeDetails());

            CustomerPayableDto dto =
                    CustomerPayableDto.map(customerPayable, detailDto, feeDto);

            return ResponseMapper.buildResponse(Responses.SUCCESS, dto);

        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    private static OrganizationAccountDetail getOrganizationAccountDetail(CustomerPayableDetailListDto.Detail d,
                                                                          CustomerPayable customerPayable) {
        OrganizationAccountDetail organizationAccountDetail = new OrganizationAccountDetail();
        organizationAccountDetail.setOrganizationAcctId(d.getOrganizationAccountId());
        organizationAccountDetail.setCustomerPaymentDetailId(d.getCustomerPayableId());
        organizationAccountDetail.setAmount(d.getAmount());
        organizationAccountDetail.setTransactionType(TransactionType.CREDIT);
        organizationAccountDetail.setCustomerId(customerPayable.getCustomer().getCustomerId());
        organizationAccountDetail.setComments(d.getComments());
        return organizationAccountDetail;
    }
}
