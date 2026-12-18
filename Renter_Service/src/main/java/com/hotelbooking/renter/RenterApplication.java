package com.hotelbooking.renter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class RenterApplication {

	public static void main(String[] args) {
		SpringApplication.run(RenterApplication.class, args);
	}

}
