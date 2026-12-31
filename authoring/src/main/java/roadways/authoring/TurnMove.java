package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.InterchangeGeometry.Stop;

/// One directed turn. The rank follows the physical direction, independent of the name or order.
record TurnMove(
    Name name,
    int index,
    int from,
    int depart,
    int arrive,
    Form form,
    boolean junction,
    long level,
    Position at) {
  enum Form {
    LOOP,
    OVER,
    DIRECT
  }

  static final int NEAR = 2;
  private static final Name MOVES = new Name("moves");

  static List<TurnMove> read(Element pattern, Position at) {
    int count = pattern.count(MOVES);
    if (count < 1 || count > 8) {
      throw new Stop(pattern.name(), at, "needs 1 to 8 moves, got " + count + ".");
    }

    var result = new ArrayList<TurnMove>();
    for (int i = 0; i < count; i++) {
      RecordValue row = pattern.record(MOVES, i);
      var name = row.name(new Name("name"));
      int from = row.choice(new Name("from"));
      if (from == row.choice(new Name("to"))) {
        throw new Stop(name, at, "cannot turn back into the same road.");
      }
      var form =
          switch (row.choice(new Name("form"))) {
            case 0 -> Form.DIRECT;
            case 1 -> Form.LOOP;
            case 2 -> Form.OVER;
            default -> throw new Stop(name, at, "has an unknown form.");
          };
      var meeting = new Name("meeting");
      boolean junction = row.has(meeting) && row.choice(meeting) == 1;
      if (junction && form != Form.DIRECT) {
        throw new Stop(name, at, "needs form = direct for meeting = junction.");
      }
      var move =
          new TurnMove(
              name,
              i,
              from,
              row.choice(new Name("depart")),
              row.choice(new Name("arrive")),
              form,
              junction,
              row.integer(new Name("level")),
              at);
      if (move.near() && form != Form.DIRECT) {
        throw move.stop(
            "needs form = direct for arrive = near. Use forward or backward for a loop or flyover.");
      }
      for (var previous : result) {
        if (previous.name.equals(name)) {
          throw move.stop("has a duplicate name.");
        }
        if (previous.direction() == move.direction()) {
          throw move.stop("duplicates the directed turn " + previous.name.text() + ".");
        }
      }
      result.add(move);
    }
    return List.copyOf(result);
  }

  boolean near() {
    return arrive == NEAR;
  }

  TurnMove directed(int departure, int arrival) {
    return new TurnMove(name, index, from, departure, arrival, form, junction, level, at);
  }

  int direction() {
    return from * 6 + depart * 3 + arrive;
  }

  Stop stop(String reason) {
    return new Stop(name, at, reason);
  }

  Stop stop(Position place, String reason) {
    return new Stop(name, place, reason);
  }
}
