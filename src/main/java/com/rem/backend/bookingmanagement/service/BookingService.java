package com.rem.backend.bookingmanagement.service;

import com.rem.backend.accountingmanagement.service.JournalEntryService;
import com.rem.backend.bookingmanagement.entity.Booking;
import com.rem.backend.customermanagement.entity.Customer;
import com.rem.backend.customermanagement.entity.CustomerAccount;
import com.rem.backend.paymentschedulemanagement.entity.PaymentSchedule;
import com.rem.backend.projectmanagement.entity.Floor;
import com.rem.backend.projectmanagement.entity.Project;
import com.rem.backend.projectmanagement.entity.Unit;
import com.rem.backend.enums.PaymentPlanType;
import com.rem.backend.enums.PaymentScheduleType;
import com.rem.backend.enums.BookingType;
import com.rem.backend.bookingmanagement.repository.BookingRepository;
import com.rem.backend.customermanagement.repository.CustomerAccountRepo;
import com.rem.backend.customermanagement.repository.CustomerPaymentRepo;
import com.rem.backend.customermanagement.repository.CustomerRepo;
import com.rem.backend.customermanagement.service.CustomerService;
import com.rem.backend.paymentschedulemanagement.repository.PaymentScheduleRepository;
import com.rem.backend.paymentschedulemanagement.service.PaymentSchedulerService;
import com.rem.backend.projectmanagement.repository.FloorRepo;
import com.rem.backend.projectmanagement.repository.ProjectRepo;
import com.rem.backend.projectmanagement.repository.UnitRepo;
import com.rem.backend.projectmanagement.service.UnitCostAllocationService;
import com.rem.backend.usermanagement.entity.User;
import com.rem.backend.usermanagement.repository.UserRepo;
import com.rem.backend.utility.ResponseMapper;
import com.rem.backend.utility.Responses;
import com.rem.backend.utility.ValidationService;
import jakarta.transaction.Transactional;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import java.util.*;

import static com.rem.backend.utility.Utility.*;
import static com.rem.backend.utility.ValidationService.*;

@Transactional
@AllArgsConstructor
@Service
public class BookingService {

    private final BookingRepository bookingRepository;
    private final ProjectRepo projectRepo;
    private final FloorRepo floorRepo;
    private final CustomerAccountRepo customerAccountRepo;
    private final CustomerRepo customerRepo;
    private final CustomerService customerService;
    private final UnitRepo unitRepo;
    private final PaymentSchedulerService paymentSchedulerService;
    private final PaymentScheduleRepository paymentScheduleRepo;
    private final CustomerPaymentRepo customerPaymentRepo;
    private final UserRepo userRepo;
    private final JournalEntryService journalEntryService;
    private final UnitCostAllocationService unitCostAllocationService;


    @Transactional
    public Map<String, Object> createBooking(Booking booking, String loggedInUser) {

        try {
            booking.setCreatedBy(loggedInUser);
            booking.setUpdatedBy(loggedInUser);
            validateBooking(booking);
            if (booking.getBookingType() == BookingType.EXISTING) {
                validateExistingBooking(booking);
            } else {
                booking.setPaidAmount(0.0);
            }


            if (bookingRepository.existsByUnit_IdAndIsActiveTrue(booking.getUnitId()))
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "This unit is already booked!");

            if (booking.getCustomerId() == null)
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "Invalid Customer!");

            Optional<Customer> customerOptional = customerRepo.findById(booking.getCustomerId());
            if (customerOptional.isEmpty())
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "Invalid Customer!");

            Customer customer = customerOptional.get();
            Optional<Unit> unitOptional = unitRepo.findById(booking.getUnitId());
            if (!unitOptional.isPresent()) {
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "Invalid selected unit!");
            }

            Unit unit = unitOptional.get();
            if (!Objects.equals(booking.getOrganizationId(), customer.getOrganizationId())) {
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER,
                        "Customer does not belong to the booking organization!");
            }
            customer.setUnitCount(customer.getUnitCount() + 1);
            customerRepo.save(customer);
            booking.setCustomer(customer);
            booking.setUnit(unit);

            PaymentSchedule paymentSchedule = booking.getPaymentSchedule();
            if (paymentSchedule == null) {
                throw new IllegalArgumentException("Payment schedule is required");
            }
            paymentSchedule.setCreatedBy(loggedInUser);
            paymentSchedule.setUpdatedBy(loggedInUser);
            paymentSchedule.setUnit(booking.getUnit());
            paymentSchedule.setPaymentScheduleType(PaymentScheduleType.CUSTOMER);


            unit.setBooked(true);
            unit.setPaymentPlanType(paymentSchedule.getPaymentPlanType());
            unitRepo.save(unit);

            Map<String, Object> createPaymentScheduler = paymentSchedulerService.createSchedule(paymentSchedule, paymentSchedule.getPaymentPlanType());
            if (createPaymentScheduler != null) {
                if (!createPaymentScheduler.get(RESPONSE_CODE).equals(Responses.SUCCESS.getResponseCode())) {
                    TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                    return createPaymentScheduler;
                }
                createPaymentScheduler.get(DATA);
            }


            Floor floor = floorRepo.findById(unit.getFloorId())
                    .orElseThrow(() -> new IllegalArgumentException("Selected unit has no valid floor"));
            Project project = projectRepo.findByProjectIdAndIsActiveTrue(floor.getProjectId())
                    .orElseThrow(() -> new IllegalArgumentException("Selected project is not active"));
            if ((booking.getProjectId() != null && !Objects.equals(booking.getProjectId(), floor.getProjectId()))
                    || !Objects.equals(project.getOrganizationId(), customer.getOrganizationId())
                    || !Objects.equals(booking.getOrganizationId(), customer.getOrganizationId())) {
                throw new IllegalArgumentException("Selected unit does not belong to the booking project");
            }
            booking.setProjectId(floor.getProjectId());

            booking.setUnitSerial(unit.getSerialNo());
            booking.setCreatedBy(loggedInUser);
            booking.setUpdatedBy(loggedInUser);
            booking.setFloorId(unit.getFloorId());
            booking.setTotalAmount(paymentSchedule.getTotalAmount());
            Booking bookingSaved = bookingRepository.save(booking);
            createCustomerAccount(bookingSaved, loggedInUser, paymentSchedule.getPaymentPlanType());
            if (booking.getBookingType() == BookingType.EXISTING) {
                double openingReceivable = paymentSchedule.getTotalAmount() - booking.getPaidAmount();
                journalEntryService.createJournalEntryForExistingBooking(
                        bookingSaved, openingReceivable, loggedInUser);
            } else {
                journalEntryService.createJournalEntryForBooking(bookingSaved, loggedInUser);
            }

            return ResponseMapper.buildResponse(Responses.SUCCESS, bookingSaved);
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
    public Map<String, Object> updateBooking(Booking booking, String loggedInUser) {

        try {
            booking.setCreatedBy(loggedInUser);
            booking.setUpdatedBy(loggedInUser);
            validateBooking(booking);


            Booking bookingSaved = bookingRepository.findByIdForUpdate(booking.getId())
                    .orElseThrow(() -> new IllegalArgumentException("Invalid Booking!"));

            if (!bookingSaved.isActive()) {
                throw new IllegalArgumentException("Cancelled bookings cannot be updated");
            }
            if (!Objects.equals(booking.getCustomerId(), bookingSaved.getCustomerId())
                    || !Objects.equals(booking.getUnitId(), bookingSaved.getUnitId())
                    || !Objects.equals(booking.getOrganizationId(), bookingSaved.getOrganizationId())) {
                throw new IllegalArgumentException("Booking customer, unit and organization cannot be changed");
            }
            if (booking.getCustomerId() == null)
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "Invalid Customer!");

            Optional<Customer> customerOptional = customerRepo.findById(booking.getCustomerId());
            if (customerOptional.isEmpty())
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "Invalid Customer!");

            Customer customer = customerOptional.get();
            if (!Objects.equals(customer.getOrganizationId(), bookingSaved.getOrganizationId())) {
                throw new IllegalArgumentException("Customer does not belong to the booking organization");
            }
            booking.setCustomer(customer);

            Optional<Unit> unitOptional = unitRepo.findById(booking.getUnitId());
            if (!unitOptional.isPresent()) {
                return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, "Invalid selected unit!");
            }

            Unit unit = unitOptional.get();
            if (!Objects.equals(unit.getId(), bookingSaved.getUnitId())) {
                throw new IllegalArgumentException("Booking unit cannot be changed");
            }
            booking.setUnit(unit);



            PaymentSchedule paymentScheduleCurrent = booking.getPaymentSchedule();
            if (paymentScheduleCurrent == null) {
                throw new IllegalArgumentException("Payment schedule is required");
            }
            CustomerAccount customerAccountReference = customerAccountRepo
                    .findByCustomer_CustomerIdAndUnit_IdAndIsActiveTrue(
                            bookingSaved.getCustomerId(), bookingSaved.getUnitId())
                    .orElseThrow(() -> new IllegalArgumentException("Active customer account not found"));
            CustomerAccount customerAccount = customerAccountRepo.findByIdForUpdate(customerAccountReference.getId())
                    .orElseThrow(() -> new IllegalArgumentException("Active customer account not found"));
            PaymentSchedule persistedSchedule = paymentScheduleRepo
                    .findByUnitIdAndPaymentScheduleTypeAndIsActiveTrueForUpdate(
                            bookingSaved.getUnitId(), PaymentScheduleType.CUSTOMER)
                    .orElseThrow(() -> new IllegalArgumentException("Active customer payment schedule not found"));
            if (paymentScheduleCurrent.getId() != persistedSchedule.getId()) {
                throw new IllegalArgumentException("Payment schedule does not belong to this booking");
            }
            paymentScheduleCurrent.setCreatedBy(loggedInUser);
            paymentScheduleCurrent.setUpdatedBy(loggedInUser);
            paymentScheduleCurrent.setUnit(booking.getUnit());
            paymentScheduleCurrent.setPaymentScheduleType(PaymentScheduleType.CUSTOMER);


            unit.setPaymentPlanType(paymentScheduleCurrent.getPaymentPlanType());
            unitRepo.save(unit);

            double oldTotalAmount = persistedSchedule.getTotalAmount();

            Map<String, Object> createPaymentScheduler = paymentSchedulerService.updateSchedule(paymentScheduleCurrent, paymentScheduleCurrent.getPaymentPlanType());
            if (createPaymentScheduler != null) {
                if (!createPaymentScheduler.get(RESPONSE_CODE).equals(Responses.SUCCESS.getResponseCode())) {
                    TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                    return createPaymentScheduler;
                }
                createPaymentScheduler.get(DATA);
            }


            Floor floor = floorRepo.findById(unit.getFloorId())
                    .orElseThrow(() -> new IllegalArgumentException("Selected unit has no valid floor"));
            if (!Objects.equals(bookingSaved.getProjectId(), floor.getProjectId())) {
                throw new IllegalArgumentException("Selected unit does not belong to the booking project");
            }

            bookingSaved.setUnitSerial(unit.getSerialNo());
            bookingSaved.setUpdatedBy(loggedInUser);
            bookingSaved.setFloorId(unit.getFloorId());
            double newTotalAmount = paymentScheduleCurrent.getTotalAmount();
            if (!Double.isFinite(newTotalAmount) || newTotalAmount < customerAccount.getTotalPaidAmount()) {
                throw new IllegalArgumentException(
                        "Booking amount cannot be reduced below the amount already paid");
            }
            bookingSaved = bookingRepository.save(bookingSaved);
            bookingSaved.setTotalAmount(newTotalAmount);
            bookingSaved.setPaymentSchedule(paymentScheduleCurrent);
            updateCustomerAccount(bookingSaved, loggedInUser, paymentScheduleCurrent.getPaymentPlanType());

            journalEntryService.createJournalEntryForBookingUpdate(bookingSaved, oldTotalAmount, newTotalAmount, loggedInUser);

            return ResponseMapper.buildResponse(Responses.SUCCESS, bookingSaved);
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }

    }

    public void createCustomerAccount(Booking booking, String loggedInUser, PaymentPlanType paymentPlanType) {
        if (booking == null || booking.getPaymentSchedule() == null) {
            throw new IllegalArgumentException("Booking or its PaymentSchedule cannot be null");
        }

        PaymentSchedule schedule = booking.getPaymentSchedule();

        // Reuse existing (cancelled/inactive) account to avoid unique constraint violation
        CustomerAccount account = customerAccountRepo
                .findByCustomer_CustomerIdAndUnit_Id(booking.getCustomerId(), booking.getUnitId())
                .orElse(new CustomerAccount());

        account.setCustomer(booking.getCustomer());
        account.setUnit(booking.getUnit());
        account.setActive(true);
        account.setTotalPaidAmount(booking.getBookingType() == BookingType.EXISTING
                ? booking.getPaidAmount() : 0.0);
        account.setTotalBalanceAmount(0.0);

        if (booking.getUnit() != null) {
            Optional<Project> projectOptional = projectRepo.findByProjectIdAndIsActiveTrue(booking.getProjectId());
            if (projectOptional.isPresent())
                account.setProject(projectOptional.get());
        }

        account.setDurationInMonths(schedule.getDurationInMonths());
        account.setActualAmount(schedule.getActualAmount());
        account.setMiscellaneousAmount(schedule.getMiscellaneousAmount());
        account.setDevelopmentAmount(schedule.getDevelopmentAmount());
        account.setDownPayment(schedule.getDownPayment());


        account.setTotalAmount(schedule.getTotalAmount());
        account.setTotalBalanceAmount(schedule.getTotalAmount() - account.getTotalPaidAmount());
        account.setTotalAmount(schedule.getTotalAmount());
        account.setQuarterlyPayment(schedule.getQuarterlyPayment());
        account.setHalfYearly(schedule.getHalfYearlyPayment());
        account.setOnPosessionAmount(schedule.getOnPossessionPayment());

        account.setCreatedBy(booking.getCreatedBy());
        account.setUpdatedBy(booking.getUpdatedBy());
        account.setCreatedDate(booking.getCreatedDate());
        account.setUpdatedDate(booking.getUpdatedDate());
        account.setCreatedBy(loggedInUser);
        account.setUpdatedBy(loggedInUser);


        double totalAmount = Math.ceil(schedule.getActualAmount() + schedule.getMiscellaneousAmount() + schedule.getDevelopmentAmount());

        if (paymentPlanType.equals(PaymentPlanType.ONE_TIME_PAYMENT)) {
            schedule.setDownPayment(totalAmount);
            schedule.setDurationInMonths(0);
        }

        double monthlySum = monthlyPaymentSum(schedule);
        double collectedAmount = Math.ceil(schedule.getDownPayment() +
                schedule.getOnPossessionPayment() +  monthlySum);


        if (totalAmount != collectedAmount) {
            throw new IllegalArgumentException("Amounts not matched!");
        }

        CustomerAccount customerAccountSaved = customerAccountRepo.save(account);

//        int serialNoStart = 1;


//        if (schedule.getDownPayment() > 0) {
////            serialNoStart  = 2;
//
//
////        insert entry in customer_payment for a down payment
//            CustomerPayment customerPayment = new CustomerPayment();
//            customerPayment.setSerialNo(0);
//            customerPayment.setAmount(schedule.getDownPayment());
//            customerPayment.setReceivedAmount(0);
//            customerPayment.setRemainingAmount(schedule.getDownPayment());
//            customerPayment.setPaymentType(PaymentType.CASH);
//            customerPayment.setPaymentStatus(PaymentStatus.UNPAID);
//            customerPayment.setCreatedBy(booking.getCreatedBy());
//            customerPayment.setUpdatedBy(booking.getUpdatedBy());
//            customerPayment.setCreatedDate(booking.getCreatedDate());
//            customerPayment.setUpdatedDate(booking.getUpdatedDate());
//            customerPayment.setCustomerAccountId(customerAccountSaved.getId());
//
//            customerPaymentRepo.save(customerPayment);
//        }

//
//        for (int i = 0; i < schedule.getDurationInMonths(); i++) {
//            int serialNo = i + serialNoStart;
//            Optional<MonthWisePayment> monthWisePaymentOptional = schedule.getMonthWisePaymentList().stream()
//                    .filter(payment -> serialNo >= payment.getFromMonth() && serialNo <= payment.getToMonth())
//                    .findFirst();
//
//            if (monthWisePaymentOptional.isEmpty()) {
//                throw new IllegalArgumentException("Invalid Month wise customerPayment!");
//            }
//            double amount = monthWisePaymentOptional.get().getAmount();
//
//            // Add special amounts based on serialNo
//            if (serialNo % 3 == 0 && schedule.getQuarterlyPayment() != 0) {
//                amount += schedule.getQuarterlyPayment();
//            }
//
//            if (serialNo % 6 == 0 && schedule.getHalfYearlyPayment() != 0) {
//                amount += schedule.getHalfYearlyPayment();
//            }
//
//            if (serialNo % 12 == 0 && schedule.getYearlyPayment() != 0) {
//                amount += schedule.getYearlyPayment();
//            }
//
//            CustomerPayment customerPayment = new CustomerPayment();
//            customerPayment.setSerialNo(serialNo);
//            customerPayment.setAmount(amount);
//            customerPayment.setReceivedAmount(0);
//            customerPayment.setRemainingAmount(amount);
//            customerPayment.setPaymentType(PaymentType.CASH);
//            customerPayment.setPaymentStatus(PaymentStatus.UNPAID);
//            customerPayment.setCreatedBy(booking.getCreatedBy());
//            customerPayment.setUpdatedBy(booking.getUpdatedBy());
//            customerPayment.setCreatedDate(booking.getCreatedDate());
//            customerPayment.setUpdatedDate(booking.getUpdatedDate());
//            customerPayment.setCustomerAccountId(customerAccountSaved.getId());
//
//            customerPaymentRepo.save(customerPayment);
//
//        }


    }

    private void validateExistingBooking(Booking booking) {
        PaymentSchedule schedule = booking.getPaymentSchedule();
        if (schedule == null) {
            throw new IllegalArgumentException("Payment schedule is required for an existing booking.");
        }
        double totalAmount = schedule.getActualAmount()
                + schedule.getMiscellaneousAmount()
                + schedule.getDevelopmentAmount();
        if (!Double.isFinite(totalAmount) || totalAmount <= 0
                || !Double.isFinite(booking.getPaidAmount()) || booking.getPaidAmount() < 0) {
            throw new IllegalArgumentException("Paid amount cannot be negative.");
        }
        schedule.setTotalAmount(totalAmount);
        if (booking.getPaidAmount() > totalAmount) {
            throw new IllegalArgumentException("Paid amount cannot exceed the payment schedule total amount.");
        }
    }


    public void updateCustomerAccount(Booking booking, String loggedInUser, PaymentPlanType paymentPlanType) {
        if (booking == null || booking.getPaymentSchedule() == null) {
            throw new IllegalArgumentException("Booking or its PaymentSchedule cannot be null");
        }

        PaymentSchedule schedule = booking.getPaymentSchedule();

        Optional<CustomerAccount>  accountOptional = customerAccountRepo.findByCustomer_CustomerIdAndUnit_IdAndIsActiveTrue(booking.getCustomerId() , booking.getUnitId());
        if (accountOptional.isEmpty())
            throw new IllegalArgumentException("Invalid Account");

        CustomerAccount account = accountOptional.get();

        account.setDurationInMonths(schedule.getDurationInMonths());
        account.setActualAmount(schedule.getActualAmount());
        account.setMiscellaneousAmount(schedule.getMiscellaneousAmount());
        account.setDevelopmentAmount(schedule.getDevelopmentAmount());
        account.setDownPayment(schedule.getDownPayment());


        account.setTotalAmount(schedule.getTotalAmount());
        account.setTotalBalanceAmount(schedule.getTotalAmount() - account.getTotalPaidAmount());
        account.setTotalPaidAmount(account.getTotalPaidAmount());
        account.setQuarterlyPayment(schedule.getQuarterlyPayment());
        account.setHalfYearly(schedule.getHalfYearlyPayment());
        account.setOnPosessionAmount(schedule.getOnPossessionPayment());

        account.setUpdatedBy(booking.getUpdatedBy());
        account.setCreatedDate(booking.getCreatedDate());
        account.setCreatedBy(loggedInUser);
        account.setUpdatedBy(loggedInUser);


        double totalAmount = Math.ceil(schedule.getActualAmount() + schedule.getMiscellaneousAmount() + schedule.getDevelopmentAmount());

        if (paymentPlanType.equals(PaymentPlanType.ONE_TIME_PAYMENT)) {
            schedule.setDownPayment(totalAmount);
            schedule.setDurationInMonths(0);
        }

        double monthlySum = monthlyPaymentSum(schedule);
        double collectedAmount = Math.ceil(schedule.getDownPayment() +
                schedule.getOnPossessionPayment() +  monthlySum);


        if (totalAmount != collectedAmount) {
            throw new IllegalArgumentException("Amounts not matched!");
        }

        customerAccountRepo.save(account);

    }



    public Map<String, Object> getBookingsByIds(long id, String filteredBy, Pageable pageable) {
        try {
            Page<Booking> bookings = null;
            ValidationService.validate(id, filteredBy);

            // Fetch bookings based on filter
            switch (filteredBy) {
                case "organization":
                    bookings = bookingRepository.findByOrganizationIdAndIsActiveTrue(id, pageable);
                    break;
                case "project":
                    bookings = bookingRepository.findByProjectIdAndIsActiveTrue(id, pageable);
                    break;
                case "floor":
                    bookings = bookingRepository.findByFloorIdAndIsActiveTrue(id, pageable);
                    break;
                case "unit":
                    bookings = bookingRepository.findByUnitIdAndIsActiveTrue(id, pageable);
                    break;
                default:
                    bookings = bookingRepository.findByOrganizationIdAndIsActiveTrue(id, pageable);
                    break;
            }

            // Populate transient fields for API response

            bookings.getContent().forEach(booking -> {
                Unit unit = booking.getUnit();
                booking.setCustomerName(booking.getCustomer().getName());
                booking.setCustomerId(booking.getCustomer().getCustomerId());
                booking.setUnitSerial(unit.getSerialNo());
                booking.setProfileImageUrl(booking.getCustomer().getProfileImageUrl());

                Optional<PaymentSchedule> paymentScheduleOptional = paymentScheduleRepo.findByUnitIdAndPaymentScheduleTypeAndIsActiveTrue(unit.getId(), PaymentScheduleType.CUSTOMER);

                if (paymentScheduleOptional.isPresent()) {
                    booking.setTotalAmount(paymentScheduleOptional.get().getTotalAmount());
                }

                Optional<Floor> optionalFloor = floorRepo.findById(unit.getFloorId());
                if (optionalFloor.isPresent()) {
                    String projectName = projectRepo.findProjectNameById(optionalFloor.get().getProjectId());
                    booking.setProject(projectName);
                    booking.setFloorNo(String.valueOf(optionalFloor.get().getFloor()));
                }


            });

            return ResponseMapper.buildResponse(Responses.SUCCESS, bookings);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }


    public Map<String, Object> getDetailsById(long bookingId) {
        Map<String, Object> response = new HashMap<>();
        try {
            Booking booking = bookingRepository.findById(bookingId)
                    .orElseThrow(() -> new IllegalArgumentException("Booking not found with id: " + bookingId));


            Customer customer = booking.getCustomer();
            Optional<User> userOptional = userRepo.findById(customer.getUserId());
            Map<String, Object> customerMap = new HashMap<>();
            if (customer != null) {
                customerMap.put("customerId", customer.getCustomerId());
                customerMap.put("userId", customer.getUserId());
                customerMap.put("name", customer.getName());
                customerMap.put("country", customer.getCountry());
                customerMap.put("city", customer.getCity());
                customerMap.put("address", customer.getAddress());
                customerMap.put("nationalId", customer.getNationalId());
                customerMap.put("nextOFKinName", customer.getNextOFKinName());
                customerMap.put("guardianName", customer.getGuardianName());
                customerMap.put("contactNo", customer.getContactNo());
                customerMap.put("nextOFKinNationalId", customer.getNextOFKinNationalId());
                customerMap.put("relationShipWithKin", customer.getRelationShipWithKin());
                customerMap.put("organizationId", customer.getOrganizationId());
                customerMap.put("projectId", booking.getProjectId());
                customerMap.put("floorId", booking.getFloorId());
                customerMap.put("unitId", booking.getUnit().getId());
                customerMap.put("projectName", booking.getProjectName());
                customerMap.put("floorNo", booking.getFloorNo());
                customerMap.put("unitSerialNo", booking.getUnitSerialNo());
                customerMap.put("createdBy", customer.getCreatedBy());
                customerMap.put("updatedBy", customer.getUpdatedBy());
                customerMap.put("createdDate", customer.getCreatedDate());
                customerMap.put("updatedDate", customer.getUpdatedDate());
                customerMap.put("email", userOptional.get().getEmail());
                customerMap.put("username", customer.getUsername());
                customerMap.put("age", customer.getAge());
                customerMap.put("profileImageUrl", customer.getProfileImageUrl());
            }


            Unit unit = booking.getUnit();
            Map<String, Object> unitMap = new HashMap<>();
            if (unit != null) {
                unitMap.put("id", unit.getId());
                unitMap.put("serialNo", unit.getSerialNo());
                unitMap.put("squareFoot", unit.getSquareFoot());
                unitMap.put("roomCount", unit.getRoomCount());
                unitMap.put("bathroomCount", unit.getBathroomCount());
                unitMap.put("amount", unit.getAmount());
                unitMap.put("floorId", unit.getFloorId());
                unitMap.put("additionalAmount", unit.getAdditionalAmount());
                unitMap.put("unitType", unit.getUnitType());
                unitMap.put("isBooked", unit.isBooked());
                unitMap.put("paymentPlanType", unit.getPaymentPlanType());
                unitMap.put("createdBy", unit.getCreatedBy());
                unitMap.put("updatedBy", unit.getUpdatedBy());
                unitMap.put("createdDate", unit.getCreatedDate());
                unitMap.put("updatedDate", unit.getUpdatedDate());
                unitMap.put("projectName", unit.getProjectName());
                unitMap.put("floorNo", unit.getFloorNo());
            }

            // Final response
            response.put("customer", customerMap);
            response.put("unit", unitMap);

            return ResponseMapper.buildResponse(Responses.SUCCESS, response);

        } catch (IllegalArgumentException e) {
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }

    @Transactional
    public Map<String, Object> markBookingComplete(long bookingId, boolean bookingComplete, String loggedInUser) {
        try {
            ValidationService.validate(bookingId, "bookingId");
            Optional<Booking> bookingOptional = bookingRepository.findByIdForUpdate(bookingId);
            if (bookingOptional.isEmpty()) {
                return ResponseMapper.buildResponse(Responses.NO_DATA_FOUND, "Booking not found");
            }

            Booking booking = bookingOptional.get();
            if (!booking.isActive()) {
                throw new IllegalArgumentException("Cancelled bookings cannot be completed or reopened");
            }
            Customer bookingCustomer = customerRepo.findById(booking.getCustomerId())
                    .orElseThrow(() -> new IllegalArgumentException("Booking customer not found"));
            if (bookingCustomer.getOrganizationId() == null
                    || bookingCustomer.getOrganizationId() != booking.getOrganizationId()) {
                throw new IllegalArgumentException("Booking customer does not belong to this organization");
            }
            if (booking.isBookingComplete() == bookingComplete) {
                if (bookingComplete) {
                    booking.setCostOfSalesRecognized(
                            unitCostAllocationService.getActiveRecognizedCost(booking.getId()));
                }
                return ResponseMapper.buildResponse(Responses.SUCCESS, booking);
            }

            if (bookingComplete) {
                var allocation = unitCostAllocationService.recognizeForCompletion(booking, loggedInUser);
                booking.setCostOfSalesRecognized(allocation.getRecognizedCost());
            } else {
                var reversal = unitCostAllocationService.reverseForReopen(booking, loggedInUser);
                if (reversal != null) {
                    booking.setCostOfSalesRecognized(java.math.BigDecimal.ZERO);
                    booking.setCostOfSalesReversed(reversal.reversedCost());
                    booking.setCostOfSalesReversalJournalEntryId(reversal.journalEntryId());
                }
            }
            booking.setBookingComplete(bookingComplete);
            booking.setUpdatedBy(loggedInUser);
            booking.setUpdatedDate(java.time.LocalDateTime.now());

            Booking saved = bookingRepository.save(booking);
            return ResponseMapper.buildResponse(Responses.SUCCESS, saved);
        } catch (IllegalArgumentException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return ResponseMapper.buildResponse(Responses.INVALID_PARAMETER, e.getMessage());
        } catch (Exception e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            e.printStackTrace();
            return ResponseMapper.buildResponse(Responses.SYSTEM_FAILURE, e.getMessage());
        }
    }
}
