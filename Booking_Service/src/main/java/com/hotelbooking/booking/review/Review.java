package com.hotelbooking.booking.review;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@Entity
@Table(name = "reviews")
public class Review {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private long hotelId;
    private long userId;
    private int starRating;
    private String reviewText;
    private double trustScore;
    private double weight;
    private String ipAddress;
    private boolean verifiedStay;
    @Column(nullable = false)
    private Instant createdAt;
}
