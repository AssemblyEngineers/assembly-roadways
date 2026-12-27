package roadways.studio;

import org.assemblyengine.studio.api.Workspace.SolveState;

/// The identity and accepted solution of the element targeted by a Studio solve.
interface SolveTarget {
  String name();

  String kind();

  String file();

  String text();

  SolveState state();

  String fingerprint();
}
