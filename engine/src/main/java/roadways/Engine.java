package roadways;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// The entry the Engine loads for Roadways.
public final class Engine implements Component {
  @Override
  public void register(Registry registry) {
    registry.settings(new SettingsDeclaration(new Name("roadways"), List.of()));
  }
}
