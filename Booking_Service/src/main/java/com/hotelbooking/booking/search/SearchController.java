package com.hotelbooking.booking.search;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Hotel search")
@RestController
@RequestMapping("/api/customer/hotels")
@RequiredArgsConstructor
public class SearchController {

    private final SearchService searchService;

    @Operation(summary = "Search hotels and room types for a stay, ranked organically (public)")
    @PostMapping("/search")
    public List<SearchDtos.SearchResult> search(@Valid @RequestBody SearchDtos.SearchRequest request) {
        return searchService.search(request);
    }
}
