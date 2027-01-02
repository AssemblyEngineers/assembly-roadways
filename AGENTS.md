# Roadways

Roadways is an Assembly Engine component. It requires Urban Infrastructure, which brings
Earthworks. The component defines what a road is. Its built-in types are examples in the
same data that builders write. Never special-case a shipped type by name. Stop a solve only
when the result cannot be built, would do damage or differs from the design.

## World and solver rules

* Never write to a world outside the Engine plan, apply and rollback path. Use only an
  isolated sandbox for live checks. Keep a test site separate from any live world.
* Keep the engine part deterministic and inside the extension API bytecode allow-list.
  This applies to all engine main classes, including fixture components. Keep clocks,
  randomness, filesystem access, lambdas, records and enums out of lowerers. Follow the
  loader contract wherever it limits Java features.
* Keep solver and writer code off the engine classpath. The engine reads the frozen solution
  and lowers it to guarded forms. Tie each formation to the solved file.
* Persist results in their specified order. Use sorted or insertion-ordered collections.
  Avoid iterating over sets and maps from `Set.of`, `Map.of`, `copyOf` or unordered collectors.
* Specify each format before writing code. Give each format change a version and a fixture.
  Use tuned syntax for design files. Record the bytes of each type and kit as solve inputs.
* Keep one solver per kind. A road may move only when it follows a plan. Preserve the original
  ground record while any road still covers its cell.
* Keep the written footprint consistent across the road, its peers and the junction. Check
  walking heights on the resolved blocks, including the first column outside a crossing.
  Recompute grade steps from the unstepped strips after a taper. A fixture row keeps its
  full footing on both sides of a grade.
* Test withdrawal against the capture from before the first build. A settled plan alone
  cannot show whether the build returned every original block.

## Java and tests

Use Java 25 and keep the three parts in separate Gradle projects. The engine sees the extension
API and the required engine exports. Authoring also sees the authoring API, the local engine
part and the exported authoring packages. Studio main code sees only the Studio API.

Main source uses NullAway. Values are non-null by default. Mark values that can be null with
JSpecify's `@Nullable`. Do not use `@NotNull` or `@NonNull`. Keep runtime checks at public API
boundaries. Prefer fixing the code to suppressing a warning. Give the reason beside any necessary
suppression and keep its scope as small as possible.

Use explicit imports, descriptive domain names and one declaration or statement per line.
Separate method phases with blank lines. Keep parsing, validation and state changes distinct.
Use `///` comments for types, public methods and nontrivial methods. Overrides can inherit
their contract. Add a focused regression test for every change. Use JUnit 6 under each project's
`src/test/java` and give each test its own fixture.

Run the pinned Gradle wrapper from the repository root. Use `--max-workers=4`, avoid `clean`
and never stop the daemon. Run `./gradlew spotlessApply`, inspect the changes and run the
affected tests. Run `./gradlew spotlessCheck javaQuality build` before integration. Checkstyle
allows zero warnings and enforces method length and complexity limits. Report failed and
skipped checks accurately.

Run `./gradlew :studio:check` for Studio changes. Exercise each contribution and action with
the testkit. For visible changes, inspect and attach screenshots in dark, light and high
contrast. Check discovery with the real Studio host when the descriptor, jar, entry, fixture
components or Studio pin changes.

## Printing and logging

Product code never uses `System.out`, `System.err`, `IO.println`, `printStackTrace()` or
`Thread.dumpStack()`. The `strayPrinting` check refuses them in every `src/main`, also in the
components that only tests use. Test code is free to print. Report what a builder can act on as a
finding: an error when the result cannot be built, a warning when it can but may surprise. In the
Studio module, show a message where the builder is working. Say nothing about the rest. An extension
has no logger.

Findings and messages end up in reports and screenshots that people share. Never put a password, key or
token, the name of a user, the name or address of a server, or a path outside the world into one.

## Writing

Use American spelling and sentence-case headings. Avoid em and en dashes and bold emphasis.
Use plain imperative commit subjects with no tool attribution or co-author trailers for tools.
Keep credentials, personal data and machine-specific paths out of commits.
