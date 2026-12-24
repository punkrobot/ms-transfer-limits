package com.transferlimits.infrastructure.config;

import java.time.Clock;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Reloj del dia operativo.
 *
 * <p>El corte diario de los limites se calcula con este reloj y no con la zona horaria del
 * servidor, para que el dia operativo sea el mismo sin importar donde corra el contenedor. Al ser
 * un bean, las pruebas pueden sustituirlo por un reloj fijo.
 */
@Configuration
public class ClockConfig {

  /**
   * Crea el reloj en la zona horaria de negocio.
   *
   * @param zoneId identificador IANA de la zona, por ejemplo {@code America/Mexico_City}
   * @return reloj del sistema en esa zona
   */
  @Bean
  public Clock businessClock(
      @Value("${app.business-time-zone:America/Mexico_City}") String zoneId) {
    return Clock.system(ZoneId.of(zoneId));
  }
}
