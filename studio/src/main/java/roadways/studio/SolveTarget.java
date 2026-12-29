package roadways.studio;

import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;

/// The identity and accepted solution of the element targeted by a Studio solve.
interface SolveTarget {
  String name();

  String kind();

  String file();

  String text();

  @Nullable SolveState state();

  @Nullable String fingerprint();
}
