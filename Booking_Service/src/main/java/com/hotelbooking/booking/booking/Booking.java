package com.hotelbooking.booking.booking;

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
import java.time.LocalDate;

/** State changes go through conditional UPDATEs in {@link BookingRepository}, never through dirty checking. */
@Getter
@Setter
@Entity
@Table(name = "bookings")
public class Booking {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private long userId;
    private long hotelId;
    private long roomTypeId;
    private LocalDate checkIn;
    private LocalDate checkOut;
    private int nights;
    private int rooms;
    private int guestCount;
    private String currency = "VND";
    private BigDecimal basePrice;
    private BigDecimal promotionDiscount;
    private BigDecimal tierDiscount;
    private BigDecimal finalPrice;
    private BigDecimal commissionAmount;
    private BigDecimal hotelPayout;
    @Enumerated(EnumType.STRING)
    private BookingStatus status;
    private String idempotencyKey;
    private String requestHash;
    private String customerEmail;
    private Instant holdExpiresAt;
    private Instant confirmedAt;
    private Instant cancelledAt;
    private Instant completedAt;
    @Column(insertable = false, updatable = false)
    private Instant createdAt;
}
