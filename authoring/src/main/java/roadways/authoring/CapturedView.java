package roadways.authoring;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.function.BiFunction;
import org.jspecify.annotations.Nullable;

/// Overlay a few captured values without bypassing the worker's tracking of the remaining reads.
final class CapturedView {
  private CapturedView() {}

  /// A null substitution means the call must reach the real problem or element unchanged.
  static <T> T forward(
      Class<T> api,
      T original,
      BiFunction<String, Object @Nullable [], @Nullable Object> substitution) {
    return api.cast(
        Proxy.newProxyInstance(
            api.getClassLoader(),
            new Class<?>[] {api},
            (proxy, method, args) -> {
              @Nullable Object value = substitution.apply(method.getName(), args);
              if (value != null) {
                return value;
              }
              try {
                return method.invoke(original, args);
              } catch (InvocationTargetException failure) {
                throw failure.getCause();
              }
            }));
  }
}
