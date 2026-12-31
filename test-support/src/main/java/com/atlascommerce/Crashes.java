package com.atlascommerce;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.Callable;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.util.ClassUtils;

/**
 * Stops the current work as a power failure would.
 *
 * <p>There is a chance to crash just before and just after every commit, in all modules, and every
 * call to another system. Between these points nothing is saved, so they are all that matter.
 */
public final class Crashes {

  /** Not an exception, because no code may catch it and continue. */
  public static class PowerFailure extends Error {}

  private static final ThreadLocal<BooleanSupplier> CRASH_NOW = new ThreadLocal<>();

  private Crashes() {}

  /**
   * Runs the work and crashes when the condition is true.
   *
   * @param crashNow asked at every point where a crash is possible
   * @return whether the work ended without a crash
   */
  public static boolean survives(BooleanSupplier crashNow, Callable<?> work) throws Exception {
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

  /**
   * Makes the crashes possible. Declare it as a bean.
   *
   * @param remotes the interfaces through which the service calls other systems
   */
  public static BeanPostProcessor around(Class<?>... remotes) {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String name) {
        boolean canCrash =
            bean instanceof PlatformTransactionManager
                || Stream.of(remotes).anyMatch(remote -> remote.isInstance(bean));
        return canCrash ? withCrashes(bean) : bean;
      }
    };
  }

  private static Object withCrashes(Object bean) {
    return Proxy.newProxyInstance(
        bean.getClass().getClassLoader(),
        ClassUtils.getAllInterfaces(bean),
        (proxy, method, arguments) -> {
          boolean transactions = bean instanceof PlatformTransactionManager;
          boolean commit = transactions && method.getName().equals("commit");
          boolean canCrash = commit || !transactions;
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
