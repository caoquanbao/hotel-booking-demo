package com.hotelbooking.renter;

import com.hotelbooking.common.messaging.EnablePlatformMessaging;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@EnablePlatformMessaging
public class RenterApplication {

    public static void main(String[] args) {
        SpringApplication.run(RenterApplication.class, args);
    }
}
