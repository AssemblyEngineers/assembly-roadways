package roadways.studio;

import org.jspecify.annotations.Nullable;

/// The effective design and exact reference span for one road or route. Studio reviews changes
/// against the whole buffer so a type edit cannot overwrite concurrent work.
interface TypeTarget extends SolveTarget {
  String file();

  String text();

  Design.@Nullable Value reference();

  RoadTypes.@Nullable Source type();
}
