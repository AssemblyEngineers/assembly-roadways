import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.fidelity.Fidelity;
import org.assemblyengine.engine.apply.server.ServerRules;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.ownership.ReceiptPlan;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;

/// Stop the offline apply at the durable request, then recover that same request after a survey.
public final class InterruptedApply {
  private InterruptedApply() {}

  /// Reopen the receipt store under the index lock on each side of the interruption.
  public static void main(String[] args) throws Exception {
    var site = Path.of(args[0]).toRealPath();
    var planId = args[1];
    if (!Files.isRegularFile(site.resolve(".roadways-fixture"))
        || !planId.matches("p-[0-9a-f]{16}")) {
      throw new IllegalArgumentException("Expected a Roadways fixture");
    }
    var world = WorldLayout.open(site);
    var plan = accepted(PlanReader.read(world, planId));
    var request = plan.request(OptionalInt.empty()).orElseThrow();
    if (plan.blocking() || request.cells().units().isEmpty()) {
      throw new IllegalArgumentException("Expected unblocked writes");
    }

    var store = new ReceiptStore(world);
    long tick = Long.parseLong(args[2]);
    try (var lock = IndexFiles.lock(world)) {
      var receipts = checked(store);
      var before = accepted(IndexReader.whole(world, receipts));
      if (args.length == 3) {
        if (receipts.isEmpty() || receipts.stream().anyMatch(r -> r.indexAfter().isEmpty())) {
          throw new IllegalArgumentException("Expected a built, settled world");
        }
        var prepared = prepare(world, plan, request, store, before, tick);
        if (!checked(store).getLast().equals(prepared)) {
          throw new IllegalStateException("Prepared receipt did not round trip");
        }
        System.out.println(prepared.id());
        return;
      }

      var prepared = receipts.getLast();
      var apply = interruptedApply(prepared, args[3]);
      var matched = ReceiptPlan.match(store, prepared, plan).orElseThrow();
      var transaction = store.request(prepared);
      if (!matched.matchesIndex(apply, before)
          || transaction.notAfterTick() != Math.addExact(tick, ServerRules.EXPIRY_TICKS)) {
        throw new IllegalArgumentException("The request no longer matches the plan and index");
      }

      var recorded = new TransactionState.Request.Recorded(prepared.requestFingerprint());
      long count = transaction.cellCount();
      var state =
          new TransactionState(transaction.key(), recorded, count, count, new Progress.Done(tick));
      var done = store.complete(prepared, new StoredReceipt.Status.Done(state));
      var change = IndexChange.merge(before, done, matched.request());
      IndexFiles.commit(lock, site, store, checked(store), change);
      var settled = checked(store);
      if (settled.getLast().indexAfter().isEmpty()) {
        throw new IllegalStateException("Missing index after settlement");
      }
      accepted(IndexReader.whole(world, settled));
      System.out.println(done.id());
    }
  }

  /// Require the last receipt to be the requested apply, still prepared and without an index.
  private static StoredReceipt.Kind.Apply interruptedApply(StoredReceipt receipt, String id) {
    if (!receipt.id().equals(id)
        || !(receipt.status() instanceof StoredReceipt.Status.Prepared)
        || receipt.indexAfter().isPresent()
        || !(receipt.kind() instanceof StoredReceipt.Kind.Apply apply)) {
      throw new IllegalArgumentException("Expected the interrupted apply");
    }
    return apply;
  }

  /// Prepare the same predicting request and release coverage as OfflineIndex.
  private static StoredReceipt prepare(
      WorldLayout world,
      PlanReading.Accepted plan,
      PlanReading.Request request,
      ReceiptStore store,
      IndexView before,
      long tick)
      throws Exception {
    if (!(ComponentRegistry.read(world) instanceof Outcome.Done(var loaded))) {
      throw new IllegalArgumentException("Invalid block packs");
    }
    var units = request.cells().units();
    var masks = Fidelity.masks(loaded.families(), units, RequestMasks.Form.PREDICTING);
    var inputs =
        new ReceiptStore.ApplyInputs(
            plan.planId(),
            "fixture",
            ReceiptPlan.confirmChunks(request),
            ReceiptPlan.releaseChunks(before, request.releases()),
            request.supports(),
            Optional.empty());
    long deadline = Math.addExact(tick, ServerRules.EXPIRY_TICKS);
    return store.prepare(
        inputs,
        id ->
            new TransactionRequest(
                plan.planId() + ":" + id, plan.dimension(), deadline, masks, units));
  }

  /// Require the Engine to validate the entire receipt chain.
  private static List<StoredReceipt> checked(ReceiptStore store) throws Exception {
    if (store.checked() instanceof Outcome.Done(var receipts)) {
      return receipts;
    }
    throw new IllegalArgumentException("Invalid receipt store");
  }

  /// Keep reader refusals visible in the test output.
  private static <T> T accepted(Reading<T> reading) {
    if (reading instanceof Reading.Accepted<T> result) {
      return result.value();
    }
    throw new IllegalArgumentException(reading.toString());
  }
}
