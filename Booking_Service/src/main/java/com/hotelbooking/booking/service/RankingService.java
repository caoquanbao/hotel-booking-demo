package com.hotelbooking.booking.service;

import com.hotelbooking.booking.dto.HotelCandidate;
import com.hotelbooking.booking.dto.RankedHotel;
import com.hotelbooking.booking.dto.SearchContext;

import java.util.List;

public interface RankingService {
    List<RankedHotel> rankHotels(List<HotelCandidate> candidates, SearchContext context);
}
