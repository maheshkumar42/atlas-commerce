package com.atlascommerce.orders;

import com.atlascommerce.payments.internal.application.PaymentProvider;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.util.ClassUtils;

/**
 * Stops the current work as a power failure would.
 *
 * <p>There is a chance to crash just before and just after every commit, in all modules, and every
 * call to the payment provider. Between these points nothing is saved, so they are all that matter.
 */
class Crashes {

  /** Not an exception, because no code may catch it and continue. */
  static class PowerFailure extends Error {}

  private static final ThreadLocal<BooleanSupplier> CRASH_NOW = new ThreadLocal<>();

  private Crashes() {}

  /**
   * Runs the work and crashes when the condition is true.
   *
   * @param crashNow asked at every point where a crash is possible
   * @return whether the work ended without a crash
   */
  static boolean survives(BooleanSupplier crashNow, Callable<?> work) throws Exception {
    CRASH_NOW.set(crashNow);
    try {
      work.call();
      return true;
    } catch (PowerFailure e) {
      return false;
    } finally {
      CRASH_NOW.remove();
    }
  }

  private static boolean crashNow() {
    var condition = CRASH_NOW.get();
    return condition != null && condition.getAsBoolean();
  }

  private static void maybeCrash() {
    if (crashNow()) {
      throw new PowerFailure();
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Configuration {

    @Bean
    static BeanPostProcessor crashes() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
          return bean instanceof PlatformTransactionManager || bean instanceof PaymentProvider
              ? withCrashes(bean)
              : bean;
        }
      };
    }

    private static Object withCrashes(Object bean) {
      return Proxy.newProxyInstance(
          bean.getClass().getClassLoader(),
          ClassUtils.getAllInterfaces(bean),
          (proxy, method, arguments) -> {
            boolean commit = method.getName().equals("commit");
            boolean canCrash = commit || bean instanceof PaymentProvider;
            if (canCrash && crashNow()) {
              if (commit) {
                // The database does this when the connection is lost.
                ((PlatformTransactionManager) bean).rollback((TransactionStatus) arguments[0]);
              }
              throw new PowerFailure();
            }
            try {
              Object result = method.invoke(bean, arguments);
              if (canCrash) {
                maybeCrash();
              }
              return result;
            } catch (InvocationTargetException e) {
              throw e.getCause();
            }
          });
    }
  }
}
