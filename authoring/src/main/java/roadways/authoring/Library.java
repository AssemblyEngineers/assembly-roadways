package roadways.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// The Roadways entry the isolated authoring worker loads.
public final class Library implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    // The empty component has no kinds to solve.
  }
}
