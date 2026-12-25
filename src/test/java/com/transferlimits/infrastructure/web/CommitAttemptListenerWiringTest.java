package com.transferlimits.infrastructure.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityTransaction;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.boot.transaction.autoconfigure.TransactionManagerCustomizationAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Comprueba que Spring Boot conecta el listener al gestor de transacciones JPA real.
 *
 * <p>Sin esa conexión, un COMMIT de resultado incierto volvería a responder 503 e invitaría a
 * duplicar el consumo. JPA está simulado: no hay base de datos.
 */
class CommitAttemptListenerWiringTest {

  private final EntityTransaction transaction = mock(EntityTransaction.class);
  private final ServletRequestAttributes request =
      new ServletRequestAttributes(new MockHttpServletRequest());

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  HibernateJpaAutoConfiguration.class,
                  TransactionAutoConfiguration.class,
                  TransactionManagerCustomizationAutoConfiguration.class))
          .withBean(DataSource.class, () -> mock(DataSource.class))
          .withBean("entityManagerFactory", EntityManagerFactory.class, this::entityManagerFactory)
          .withUserConfiguration(WebPackage.class);

  @AfterEach
  void clear() {
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  void aFailedCommitLeavesTheRequestMarked() {
    RequestContextHolder.setRequestAttributes(request);
    doThrow(new IllegalStateException("conexión perdida")).when(transaction).commit();

    runner.run(context -> {
      assertThat(context).hasNotFailed().hasSingleBean(JpaTransactionManager.class);
      TransactionTemplate template =
          new TransactionTemplate(context.getBean(JpaTransactionManager.class));

      assertThatThrownBy(() ->
              template.executeWithoutResult(
                  status -> assertThat(CommitAttemptListener.wasAttempted(request)).isFalse()))
          .hasStackTraceContaining("conexión perdida");
      assertThat(CommitAttemptListener.wasAttempted(request)).isTrue();
    });
  }

  @Test
  void aRollbackLeavesTheRequestUnmarked() {
    RequestContextHolder.setRequestAttributes(request);

    runner.run(context -> {
      new TransactionTemplate(context.getBean(JpaTransactionManager.class))
          .executeWithoutResult(status -> status.setRollbackOnly());

      assertThat(CommitAttemptListener.wasAttempted(request)).isFalse();
    });
  }

  private EntityManagerFactory entityManagerFactory() {
    EntityManagerFactory factory = mock(EntityManagerFactory.class);
    EntityManager entityManager = mock(EntityManager.class);
    when(factory.createEntityManager()).thenReturn(entityManager);
    when(entityManager.getTransaction()).thenReturn(transaction);
    return factory;
  }

  /** Escanea el paquete como la aplicación, para exigir también la anotación del listener. */
  @Configuration
  @ComponentScan(
      excludeFilters =
          @Filter(
              type = FilterType.ANNOTATION,
              classes = {RestController.class, RestControllerAdvice.class}))
  static class WebPackage {}
}
