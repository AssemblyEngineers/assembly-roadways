package roadways.studio;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/// Reads the named blocks and their value spans in effective design text. Studio supplies the
/// selection's name and file. Keep source offsets so a copy changes only the intended reference.
final class Design {
  private static final Pattern TOKEN =
      Pattern.compile(
          "#[^\\r\\n]*|\"(?:[^\"\\\\\\r\\n]++|\\\\.)*+\"|[\\[\\]{}=,]|[^\\s#\"\\[\\]{}=,]+");
  private final String text;
  private final List<Token> tokens = new ArrayList<>();
  private boolean complete = true;

  private record Token(String word, int from, int to) {}

  /// A balanced range of tokens, including the opening and closing marks of a structured value.
  final class Value {
    private final int first;
    private final int last;

    private Value(int first, int last) {
      this.first = first;
      this.last = last;
    }

    int start() {
      return tokens.get(first).from();
    }

    int end() {
      return tokens.get(last).to();
    }

    String source() {
      return text.substring(start(), end());
    }

    /// Remove only this assignment's tokens and its separator. Keep comments and all other member
    /// spellings, even when a comment separates a field from its value.
    String withoutAssignment() {
      int from = first - 2;
      int to = last;
      if (word(last + 1).equals(",")) to++;
      else if (word(first - 3).equals(",")) from--;
      int start = tokens.get(from).from();
      int end = tokens.get(to).to();
      if (!text.substring(start, end).contains("#")) {
        int line = text.lastIndexOf('\n', start) + 1;
        int next = text.indexOf('\n', end);
        if (next >= 0
            && text.substring(line, start).isBlank()
            && text.substring(end, next).isBlank()) {
          return text.substring(0, line) + text.substring(next + 1);
        }
        return text.substring(0, start) + text.substring(end);
      }
      var result = new StringBuilder(text);
      for (int i = to; i >= from; i--) {
        var token = tokens.get(i);
        result.delete(token.from(), token.to());
      }
      return result.toString();
    }

    String scalar() {
      if (first != last) throw new IllegalArgumentException("Expected a scalar.");
      return word(first);
    }

    /// Read the fields of a block or record up to its closing brace.
    Map<String, Value> fields() {
      var fields = new LinkedHashMap<String, Value>();
      for (int i = first + 1; i < last; ) {
        String name = word(i++);
        if (!word(i++).equals("=")) throw new IllegalArgumentException("Expected an assignment.");
        int end = endOf(i);
        if (end >= last || fields.put(name, new Value(i, end)) != null) {
          throw new IllegalArgumentException("Invalid field " + name);
        }
        i = end + 1;
        if (i < last && word(i).equals(",")) i++;
      }
      return fields;
    }

    List<Value> items() {
      if (!word(first).equals("[")) throw new IllegalArgumentException("Expected a list.");
      var items = new ArrayList<Value>();
      for (int i = first + 1; i < last; ) {
        int end = endOf(i);
        if (end >= last) throw new IllegalArgumentException("Unclosed list.");
        items.add(new Value(i, end));
        i = end + 1;
        if (i < last && !word(i++).equals(","))
          throw new IllegalArgumentException("Expected a comma.");
      }
      return items;
    }
  }

  /// An element and its precise extent in the source, independent of surrounding comments.
  record Block(String kind, String name, String source, int start, int end, Value body) {
    Map<String, Value> fields() {
      return body.fields();
    }
  }

  private Design(String text) {
    this.text = text;
    var matcher = TOKEN.matcher(text);
    int previous = 0;
    while (matcher.find()) {
      if (!text.substring(previous, matcher.start()).isBlank()) complete = false;
      previous = matcher.end();
      if (text.charAt(matcher.start()) != '#') {
        tokens.add(new Token(matcher.group(), matcher.start(), matcher.end()));
      }
    }
    if (!text.substring(previous).isBlank()) complete = false;
  }

  /// The picker can use a readable prefix. A contact check needs the entire document.
  record Parsed(List<Block> blocks, boolean complete) {}

  static List<Block> blocks(String text) {
    return parse(text).blocks();
  }

  static Parsed parse(String text) {
    return new Design(text).parse();
  }

  private Parsed parse() {
    var blocks = new ArrayList<Block>();
    int i = 0;
    while (i + 2 < tokens.size()) {
      if (!word(i + 2).equals("{")) break;
      int end = endOf(i + 2);
      if (end >= tokens.size()) break;
      if (!word(end).equals("}")) complete = false;
      int start = tokens.get(i).from();
      int stop = tokens.get(end).to();
      blocks.add(
          new Block(
              word(i),
              word(i + 1),
              text.substring(start, stop),
              start,
              stop,
              new Value(i + 2, end)));
      i = end + 1;
    }
    return new Parsed(blocks, complete && i == tokens.size());
  }

  private String word(int index) {
    return tokens.get(index).word();
  }

  /// Skip a balanced list or record without interpreting any strings inside it.
  private int endOf(int start) {
    int depth = 0;
    for (int i = start; i < tokens.size(); i++) {
      depth +=
          switch (word(i)) {
            case "{", "[" -> 1;
            case "}", "]" -> -1;
            default -> 0;
          };
      if (depth == 0) return i;
    }
    return tokens.size();
  }

  static String scalar(Map<String, Value> fields, String key, String fallback) {
    var value = fields.get(key);
    return value == null ? fallback : value.scalar();
  }
}
