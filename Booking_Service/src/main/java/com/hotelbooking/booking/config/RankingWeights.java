package com.hotelbooking.booking.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "ranking.weights")
public class RankingWeights {
    private double trust = 0.4;
    private double popularity = 0.2;
    private double distance = 0.2;
    private double priceMatch = 0.2;
}
