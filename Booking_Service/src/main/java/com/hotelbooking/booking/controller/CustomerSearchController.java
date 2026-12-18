package com.hotelbooking.booking.controller;

import com.hotelbooking.booking.dto.CustomerHotelSearchRequest;
import com.hotelbooking.booking.dto.CustomerHotelSearchResponse;
import com.hotelbooking.booking.service.CustomerSearchService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/customer/hotels")
@RequiredArgsConstructor
public class CustomerSearchController {

    private final CustomerSearchService customerSearchService;

    @PostMapping("/search")
    public ResponseEntity<List<CustomerHotelSearchResponse>> search(@RequestBody CustomerHotelSearchRequest request) {
        return ResponseEntity.ok(customerSearchService.search(request));
    }
}
