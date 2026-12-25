package com.rem.backend.bookingmanagement.service;

import com.rem.backend.accountingmanagement.service.JournalEntryService;
import com.rem.backend.bookingmanagement.repository.BookingRepository;
import com.rem.backend.projectmanagement.service.UnitCostAllocationService;
import com.rem.backend.customermanagement.repository.CustomerAccountRepo;
import com.rem.backend.customermanagement.repository.CustomerPaymentRepo;
import com.rem.backend.customermanagement.repository.CustomerPayableRepository;
import com.rem.backend.dto.booking.BookingCancellationRequest;
import com.rem.backend.dto.customerpayable.CustomerPayableDto;
import com.rem.backend.bookingmanagement.entity.Booking;
import com.rem.backend.customermanagement.entity.CustomerAccount;
import com.rem.backend.customermanagement.entity.CustomerPayment;
import com.rem.backend.customermanagement.entity.CustomerPayable;
import com.rem.backend.customermanagement.entity.CustomerPayableFeeDetail;
import com.rem.backend.paymentschedulemanagement.entity.PaymentSchedule;
import com.rem.backend.paymentschedulemanagement.repository.PaymentScheduleRepository;
import com.rem.backend.projectmanagement.entity.Floor;
import com.rem.backend.projectmanagement.entity.Unit;
import com.rem.backend.enums.PaymentScheduleType;
import com.rem.backend.projectmanagement.repository.FloorRepo;
import com.rem.backend.projectmanagement.repository.ProjectRepo;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.Utility;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.rem.backend.enums.CustomerPayableStatus.PENDING;

@Service
@RequiredArgsConstructor
public class BookingCancellationService {

    private final BookingRepository bookingRepository;
    private final UnitCostAllocationService unitCostAllocationService;
    private final CustomerAccountRepo customerAccountRepo;
    private final CustomerPaymentRepo customerPaymentRepo;
    private final CustomerPayableRepository customerPayableRepository;
    private final PaymentScheduleRepository paymentScheduleRepository;
    private final ProjectRepo projectRepo;
    private final FloorRepo floorRepo;
    private final JournalEntryService journalEntryService;



    public Map<String, Object> getAllCanceledBooking(long orgId, Long projectId, String customerName) {

        try {
            List<Booking> list = bookingRepository
                    .findCancelledBookings(orgId, projectId, customerName);

            if(list.isEmpty()){
                return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, "No Bookings Found");
            }


            list.forEach(booking -> {
                Unit unit = booking.getUnit();
                booking.setCustomerName(booking.getCustomer().getName());
                booking.setCustomerId(booking.getCustomer().getCustomerId());
                booking.setUnitSerial(unit.getSerialNo());


                Optional<Floor> optionalFloor = floorRepo.findById(unit.getFloorId());
                if (optionalFloor.isPresent()) {
                    String projectName = projectRepo.findProjectNameById(optionalFloor.get().getProjectId());
                    booking.setProject(projectName);
                    booking.setFloorNo(String.valueOf(optionalFloor.get().getFloor()));
                }

              Optional<CustomerPayable> customerPayableOptional =
                      customerPayableRepository.findByBooking_IdAndUnit_Id(booking.getId() , unit.getId());

                if (customerPayableOptional.isPresent()){
                    CustomerPayable customerPayable = customerPayableOptional.get();
                    booking.setCustomerPayableId(customerPayable.getId());
                    booking.setTotalCancelPaid(customerPayable.getTotalPaid());
                    booking.setTotalCancelDeductions(customerPayable.getTotalDeductions());
                    booking.setTotalCancelRefund(customerPayable.getTotalRefund());
                    booking.setTotalCancelPayable(customerPayable.getTotalPayable());
                    booking.setTotalCancelBalanceAmount(customerPayable.getBalanceAmount());
                    booking.setCancelledStatus(customerPayable.getStatus());
                }


            });

            return ResponseMapper.buildResponse(Responses.SUCCESS, list);
        }  catch (IllegalArgumentException e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, "No Bookings Found - System Exception");
        }
    }


    @Transactional
    public Map<String, Object> cancelBooking(long bookingId, BookingCancellationRequest request , String loggedInUser) {

        double totalFees = 0;
        double actualCloudRemsReceipts = 0;
        List<CustomerPayableFeeDetail> feeDetails = new ArrayList<>();


        try {

            Optional<Booking> bookingOptional = bookingRepository.findByIdForUpdate(bookingId);

            if (bookingOptional.isEmpty() || !bookingOptional.get().isActive()) {
                throw new IllegalArgumentException("Booking doesnt exists or is already cancelled");
            }

            Booking booking = bookingOptional.get();
            if (unitCostAllocationService.hasActiveAllocation(booking.getId())) {
                throw new IllegalArgumentException(
                        "Reopen the completed booking to reverse Project Cost of Sales before cancellation");
            }


            Optional<CustomerAccount> customerAccountOptional = customerAccountRepo
                    .findByCustomer_CustomerIdAndUnit_IdAndIsActiveTrue(booking.getCustomerId(), booking.getUnitId());

            if (customerAccountOptional.isEmpty() || !customerAccountOptional.get().isActive()) {
                throw new IllegalArgumentException("Customer Account doesn't exists or is already cancelled");
            }



            CustomerAccount customerAccount = customerAccountRepo
                    .findByIdForUpdate(customerAccountOptional.get().getId())
                    .orElseThrow(() -> new IllegalArgumentException("Customer Account not found"));

            PaymentSchedule paymentSchedule = paymentScheduleRepository.
                    findByCustomerAccountIdAndPaymentScheduleType(customerAccount.getId() ,
                            PaymentScheduleType.CUSTOMER);
            if (paymentSchedule == null || !paymentSchedule.isActive()) {
                throw new IllegalArgumentException("Active customer payment schedule not found");
            }

            List<CustomerPayment> payments = customerPaymentRepo.findByCustomerAccountId(customerAccount.getId());
            actualCloudRemsReceipts = payments.stream()
                    .filter(payment -> payment.getPaymentStatus() == com.rem.backend.enums.PaymentStatus.PAID
                            || payment.getPaymentStatus() == com.rem.backend.enums.PaymentStatus.PENDING)
                    .filter(payment -> Double.isFinite(payment.getReceivedAmount())
                            && payment.getReceivedAmount() > 0)
                    .map(payment -> java.math.BigDecimal.valueOf(payment.getReceivedAmount()))
                    .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add).doubleValue();
            double historicalPaid = booking.getBookingType() == com.rem.backend.enums.BookingType.EXISTING
                    ? booking.getPaidAmount() : 0;
            if (!Double.isFinite(actualCloudRemsReceipts) || actualCloudRemsReceipts < 0
                    || !Double.isFinite(booking.getPaidAmount()) || booking.getPaidAmount() < 0
                    || !Double.isFinite(customerAccount.getTotalPaidAmount())
                    || customerAccount.getTotalPaidAmount() < 0
                    || Math.abs(customerAccount.getTotalPaidAmount()
                    - historicalPaid - actualCloudRemsReceipts) > 0.01) {
                throw new IllegalArgumentException(
                        "Customer payment history does not reconcile with the account; reconcile before cancellation");
            }
            double totalPaid = historicalPaid + actualCloudRemsReceipts;
            paymentSchedule.setActive(false);
            paymentSchedule.setUpdatedBy(loggedInUser);
            paymentScheduleRepository.save(paymentSchedule);

            CustomerPayable customerPayable = new CustomerPayable();

            if (request == null || request.getFees() == null) {
                throw new IllegalArgumentException("Cancellation fee list is required");
            }
            for (BookingCancellationRequest.CustomerPayableFeesDto fee : request.getFees()) {
                if (fee == null || fee.getType() == null || !Double.isFinite(fee.getValue()) || fee.getValue() < 0) {
                    throw new IllegalArgumentException("Cancellation fee details are invalid");
                }
                double calculated = Utility.calculateFee(totalPaid, fee);
                if (!Double.isFinite(calculated) || calculated < 0) {
                    throw new IllegalArgumentException("Calculated cancellation fee is invalid");
                }
                totalFees += calculated;

                CustomerPayableFeeDetail detail = new CustomerPayableFeeDetail();
                detail.setType(fee.getType());
                detail.setCustomerPayable(customerPayable);
                detail.setTitle(fee.getTitle());
                detail.setInputValue(fee.getValue());
                detail.setCalculatedAmount(calculated);
                detail.setDeduction(true);
                detail.setCreatedBy(loggedInUser);
                detail.setUpdatedBy(loggedInUser);
                feeDetails.add(detail);

            }
            if (!Double.isFinite(totalFees) || totalFees > totalPaid) {
                throw new IllegalArgumentException("Cancellation fees exceed the refundable customer payments");
            }

            CustomerPayableDto customerPayableDto = buildCustomerPayableDto(booking, totalPaid, totalFees, request);

            CustomerPayable.map(customerPayable, customerPayableDto, booking);
            customerPayable.setFeeDetails(feeDetails);
            customerPayable.setCreatedBy(loggedInUser);
            customerPayable.setUpdatedBy(loggedInUser);

            customerPayable = customerPayableRepository.save(customerPayable);

            booking.setActive(false);
            booking.getUnit().setBooked(false);
            booking.setTotalAmount(paymentSchedule.getTotalAmount());
            bookingRepository.save(booking);

            customerAccount.setActive(false);
            customerAccountRepo.save(customerAccount);

            payments.forEach(payment -> {
                payment.setStatus(0);
                payment.setUpdatedBy(loggedInUser);
            });
            customerPaymentRepo.saveAll(payments);

            journalEntryService.createJournalEntryForBookingCancellation(
                    booking.getOrganizationId(),
                    booking,
                    actualCloudRemsReceipts,
                    totalFees,
                    customerPayable.getId(),
                    loggedInUser
            );

            customerPayableDto.setId(customerPayable.getId());

            return ResponseMapper.buildResponse(Responses.SUCCESS, customerPayableDto);

        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
        catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }

    }

    private CustomerPayableDto buildCustomerPayableDto(Booking booking, double totalPaid, double totalFees,
                                                       BookingCancellationRequest request) {

        double balance = totalPaid - totalFees;

        return CustomerPayableDto.builder()
                .bookingId(booking.getId())
                .customerId(booking.getCustomerId())
                .unitId(booking.getUnitId())
                .totalPayable(totalPaid)
                .totalDeductions(totalFees)
                .totalRefund(balance > 0 ? balance : 0)
                .totalPaid(0)
                .balanceAmount(balance)
                .reason(request.getReason())
                .status(String.valueOf(PENDING))
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .details(null)
                .build();
    }

}
