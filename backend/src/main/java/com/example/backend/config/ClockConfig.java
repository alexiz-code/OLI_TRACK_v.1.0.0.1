package com.example.backend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import org.springframework.context.annotation.Profile;

@Configuration
public class ClockConfig {
    @Bean
    @Profile("!emulator")
    public Clock applicationClock() { return Clock.systemUTC(); }

    @Bean
    @Profile("emulator")
    public EmulatorClock emulatorClock() { return new EmulatorClock(); }
}
