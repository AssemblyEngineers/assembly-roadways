import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.apply.server.ServerRules;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Records one simulated, successful transaction in a private offline fixture. The Engine reads the
/// real plan, owns the receipt format and performs the merge.
public final class OfflineIndex {
  private OfflineIndex() {}

  /// Accepts only a marked test world and an unstaged, unblocked plan with writes.
  public static void main(String[] args) throws Exception {
    record(Path.of(args[0]), args[1], args[2], System.out);
  }

  /// Share the same checks and merge with the offline worker.
  static void record(Path directory, String planId, String submitted, PrintStream out)
      throws Exception {
    var site = directory.toRealPath();
    if (!Files.isRegularFile(site.resolve(".roadways-fixture"))
        || !planId.matches("p-[0-9a-f]{16}")) {
      throw new IllegalArgumentException("Expected a Roadways fixture");
    }
    var world = WorldLayout.open(site);
    var plan = accepted(PlanReader.read(world, planId));
    long tick = Long.parseLong(submitted);
    long deadline = Math.addExact(tick, ServerRules.EXPIRY_TICKS);
    var request = plan.request(OptionalInt.empty()).orElseThrow();
    if (plan.blocking() || request.cells().units().isEmpty()) {
      throw new IllegalArgumentException("Expected a plan with unblocked writes");
    }
    var packs = ComponentRegistry.read(world);
    if (!(packs instanceof Outcome.Done(var loaded))) {
      throw new IllegalArgumentException("Invalid block packs");
    }
    var units = request.cells().units();
    var masks = Fidelity.masks(loaded.families(), units, RequestMasks.Form.PREDICTING);
    var store = new ReceiptStore(world);
    try (var lock = IndexFiles.lock(world)) {
      var before = accepted(IndexReader.whole(world, accepted(store.read())));
      var inputs =
          new ReceiptStore.ApplyInputs(
              plan.planId(),
              "fixture",
              ReceiptPlan.confirmChunks(request),
              ReceiptPlan.releaseChunks(before, request.releases()),
              request.supports(),
              Optional.empty());
      var prepared =
          store.prepare(
              inputs,
              id ->
                  new TransactionRequest(
                      plan.planId() + ":" + id, plan.dimension(), deadline, masks, units));
      var recorded = new TransactionState.Request.Recorded(prepared.requestFingerprint());
      long count = prepared.request().cellCount();
      var state =
          new TransactionState(
              prepared.sentRequest().key(), recorded, count, count, new Progress.Done(tick));
      var done = store.complete(prepared, new StoredReceipt.Status.Done(state));
      var change = IndexChange.merge(before, done, request);
      IndexFiles.commit(lock, site, store, accepted(store.read()), change);
      out.println(done.id());
    }
  }

  /// Keep a reader refusal visible in the test output.
  private static <T> T accepted(Reading<T> reading) {
    if (reading instanceof Reading.Accepted<T> result) {
      return result.value();
    }
    throw new IllegalArgumentException(reading.toString());
  }
}
