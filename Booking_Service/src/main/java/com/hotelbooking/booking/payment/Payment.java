package com.hotelbooking.booking.payment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

@Getter
@Setter
@Entity
@Table(name = "payments")
public class Payment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private long bookingId;
    @Enumerated(EnumType.STRING)
    private PaymentProvider provider;
    private String orderId;
    private BigDecimal amount;
    private String currency = "VND";
    @Enumerated(EnumType.STRING)
    private PaymentStatus status;
    private String providerTxnId;
    private String failureReason;
    private Instant paidAt;
    @Column(insertable = false, updatable = false)
    private Instant createdAt;
}
