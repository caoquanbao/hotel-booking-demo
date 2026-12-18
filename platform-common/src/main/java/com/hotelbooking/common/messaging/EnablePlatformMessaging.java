package com.hotelbooking.common.messaging;

import org.springframework.context.annotation.Import;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Enables outbox writer + relay, processed-event guard, DB lock and the events exchange declarations. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Import(PlatformMessagingConfiguration.class)
public @interface EnablePlatformMessaging {
}
