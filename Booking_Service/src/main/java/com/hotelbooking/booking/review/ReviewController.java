package com.hotelbooking.booking.review;

import com.hotelbooking.common.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Reviews")
@RestController
@RequestMapping("/api/customer/reviews")
@RequiredArgsConstructor
public class ReviewController {

    public record CreateReviewRequest(@NotNull Long hotelId, @NotNull @Min(1) @Max(5) Integer starRating,
                                      @NotBlank @Size(max = 3000) String reviewText) {
    }

    private final ReviewService reviewService;

    @Operation(summary = "Write a review; its weight in the hotel rating depends on the reviewer's trust score")
    @PostMapping
    public ReviewService.CreateReviewResponse create(@Valid @RequestBody CreateReviewRequest request, HttpServletRequest http) {
        return reviewService.saveReview(request.hotelId(), request.starRating(), request.reviewText().trim(),
                CurrentUser.id(), CurrentUser.email(), http.getRemoteAddr());
    }
}
