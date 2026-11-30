package com.rem.backend.purchasemanagement.entity.grn;

import com.rem.backend.purchasemanagement.enums.GrnInvoiceStatus;
import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

@Entity
@Table(name = "grn_items")
@Data
public class GrnItems {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long grnId;

    private Long poItemId;

    private Long itemId;

    private Double quantityReceived;

    private Double quantityInvoiced;

    @Column(nullable = false)
    private Double quantityReturned = 0.0;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private GrnInvoiceStatus invoiceStatus = GrnInvoiceStatus.NOT_INVOICED;

    @Column(nullable = false)
    private String createdBy;

    @Column(nullable = false)
    private String updatedBy;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdDate;

    @Column(nullable = false)
    private LocalDateTime updatedDate;

    @Transient
    private String itemName;
}
