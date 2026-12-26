package roadways.studio;

import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;

/// The Roadways module Studio opens for each site.
public final class RoadwaysStudio implements StudioModule {
  @Override
  public void start(StudioContext context) {
    // The empty component contributes no tools or views.
  }

  @Override
  public void close() {
    // No resources are held between calls.
  }
}
