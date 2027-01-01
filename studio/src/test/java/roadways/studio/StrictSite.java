package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.StudioContext;

/// Give the testkit immediate directory entries and Studio 2.3.0's regular-file check. Keep a
/// record even when the module's background failure handler catches an assertion.
final class StrictSite {
  private final Map<String, List<String>> directories;
  private final Map<String, Exception> failures;
  private final List<String> listed = new ArrayList<>();
  private final List<String> reads = new ArrayList<>();

  StrictSite(Map<String, List<String>> directories, Map<String, Exception> failures) {
    this.directories = directories;
    this.failures = failures;
  }

  List<String> listed() {
    return List.copyOf(listed);
  }

  List<String> reads() {
    return List.copyOf(reads);
  }

  StudioContext wrap(StudioContext context) {
    return (StudioContext)
        Proxy.newProxyInstance(
            StudioContext.class.getClassLoader(),
            new Class<?>[] {StudioContext.class},
            (_, method, args) ->
                method.getName().equals("siteFiles")
                    ? wrap(context.siteFiles())
                    : invoke(context, method, args));
  }

  SiteFiles wrap(SiteFiles files) {
    return (SiteFiles)
        Proxy.newProxyInstance(
            SiteFiles.class.getClassLoader(),
            new Class<?>[] {SiteFiles.class},
            (_, method, args) -> {
              String operation = method.getName();
              if (!operation.startsWith("read") && !operation.equals("list"))
                return invoke(files, method, args);

              String path = (String) args[0];
              if (operation.equals("list")) {
                listed.add(path);
                assertTrue(directories.containsKey(path), "File or unknown path listed: " + path);
                return directories.get(path);
              }
              reads.add(path);
              if (operation.equals("readBytes") && !path.startsWith("data/solved/")) {
                assertEquals(0, args[1]);
              }
              if (failures.containsKey(path)) throw failures.get(path);
              if (directories.containsKey(path))
                throw new IOException("A regular site file is required");
              return invoke(files, method, args);
            });
  }

  /// Preserve the checked exception produced by the backing service.
  private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
    try {
      return method.invoke(target, args);
    } catch (InvocationTargetException failure) {
      throw failure.getCause();
    }
  }
}
