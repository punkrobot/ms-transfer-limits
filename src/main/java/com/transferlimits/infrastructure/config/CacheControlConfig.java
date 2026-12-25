package com.transferlimits.infrastructure.config;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;

/** Impide que un navegador o un proxy guarde respuestas de la API, incluidos sus errores. */
@Configuration
public class CacheControlConfig {

  /** Filtro y no interceptor: cubre también los errores que ocurren sin llegar al controlador. */
  @Bean
  public FilterRegistrationBean<Filter> noStoreFilter() {
    FilterRegistrationBean<Filter> registration =
        new FilterRegistrationBean<>((request, response, chain) -> {
          ((HttpServletResponse) response)
              .setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
          chain.doFilter(request, response);
        });
    registration.addUrlPatterns("/api/*");
    return registration;
  }
}
