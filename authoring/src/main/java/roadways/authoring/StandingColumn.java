package roadways.authoring;

import org.assemblyengine.extension.api.space.Position;

/// A standing surface has a deck, a highest layer and one pin below the deck.
interface StandingColumn {
  Position at();

  long top();
}
