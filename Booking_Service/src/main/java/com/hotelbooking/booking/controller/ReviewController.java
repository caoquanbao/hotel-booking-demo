package com.hotelbooking.booking.controller;

import com.hotelbooking.booking.dto.CreateReviewRequest;
import com.hotelbooking.booking.dto.CreateReviewResponse;
import com.hotelbooking.booking.service.CurrentUserService;
import com.hotelbooking.booking.service.ReviewService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/customer/reviews")
@RequiredArgsConstructor
public class ReviewController {

    private final ReviewService reviewService;
    private final CurrentUserService currentUserService;

    @PostMapping
    public ResponseEntity<CreateReviewResponse> createReview(@Valid @RequestBody CreateReviewRequest request,
                                                             HttpServletRequest httpServletRequest) {
        String ipAddress = httpServletRequest.getRemoteAddr();
        CreateReviewResponse response = reviewService.saveReview(request, currentUserService.getCurrentUserId(), ipAddress);
        return ResponseEntity.ok(response);
    }
}
