package com.example.backend.config;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

/** Mutable clock used only by the local Firebase Emulator profile. */
public final class EmulatorClock extends Clock {
    private final AtomicReference<Instant> instant = new AtomicReference<>(Instant.now());

    public void setInstant(Instant value) { instant.set(value); }
    @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
    @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
    @Override public Instant instant() { return instant.get(); }
}
