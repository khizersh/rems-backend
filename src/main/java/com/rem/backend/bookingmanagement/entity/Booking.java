package com.rem.backend.bookingmanagement.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.rem.backend.customermanagement.entity.Customer;
import com.rem.backend.enums.BookingType;
import com.rem.backend.paymentschedulemanagement.entity.PaymentSchedule;
import com.rem.backend.projectmanagement.entity.Unit;
import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;
import java.math.BigDecimal;


@Entity
@Table(name = "booking")
@Data
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "customer_id_mapping")
    @JsonIgnore
    private Customer customer;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "unit_id_mapping")
    @JsonIgnore
    private Unit unit;

    @Column(nullable = false)
    private String createdBy;

    @Column(nullable = false)
    private String updatedBy;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdDate;

    @Column(nullable = false)
    private LocalDateTime updatedDate;

    @Column(nullable = false)
    private Long organizationId;

    @Column(nullable = false)
    private Long projectId;

    @Column(nullable = false)
    private Long floorId;

    @Column(nullable = false)
    private Long unitId;

    @Column(nullable = false)
    private Long customerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "varchar(16) NOT NULL DEFAULT 'NEW'")
    private BookingType bookingType = BookingType.NEW;

    @Column(nullable = false, columnDefinition = "DOUBLE NOT NULL DEFAULT 0")
    private double paidAmount = 0.0;

    @Column(nullable = false, columnDefinition = "TINYINT(1) DEFAULT 1")
    private boolean isActive = true;

    @Column(nullable = false, columnDefinition = "TINYINT(1) DEFAULT 0")
    private boolean bookingComplete = false;

    @Transient
    private BigDecimal costOfSalesRecognized;

    @Transient
    private BigDecimal costOfSalesReversed;

    @Transient
    private Long costOfSalesReversalJournalEntryId;

    @Transient
    private String projectName;

    @Transient
    private String floorNo;

    @Transient
    private String unitSerialNo;

    @Transient
    private double totalAmount;

    @Transient
    private PaymentSchedule paymentSchedule;

    @Transient
    private String project;

    @Transient
    private String customerName;

    private String unitSerial;

    @Transient
    private double totalCancelPayable;    // Sum of all details (refunds + deductions)

    @Transient
    private double totalCancelRefund;     // Optional → refundable amount to customer

    @Transient
    private double totalCancelDeductions; // Cancellation charges etc.

    @Transient
    private double totalCancelPaid; // Cancellation charges etc.

    @Transient
    private double totalCancelBalanceAmount; // Cancellation charges etc.

    @Transient
    private String cancelledStatus; // Cancellation charges etc.


     @Transient
    private long customerPayableId; // Cancellation charges etc.


    @Transient
    private String profileImageUrl; // Cancellation charges etc.



    @PrePersist
    protected void onCreate() {
        if (this.createdDate == null) {
            this.createdDate = LocalDateTime.now();
        }
        if (this.updatedDate == null) {
            this.updatedDate = LocalDateTime.now();
        }
    }

    @PreUpdate
    protected void onUpdate() {
        if (this.updatedDate == null) {
            this.updatedDate = LocalDateTime.now();
        }
    }

}
