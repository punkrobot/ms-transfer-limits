package com.transferlimits.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class ClockConfigTest {

  private final ClockConfig config = new ClockConfig();

  @Test
  void businessClockUsesTheConfiguredZone() {
    Clock clock = config.businessClock("America/Mexico_City");

    assertThat(clock.getZone()).isEqualTo(ZoneId.of("America/Mexico_City"));
  }

  @Test
  void businessClockRejectsAnUnknownZone() {
    assertThatThrownBy(() -> config.businessClock("Marte/Olympus_Mons"))
        .isInstanceOf(DateTimeException.class);
  }
}
