# Built road with AEUI 4

The [lake_walk fixture](road/) uses Roadways revision
`4a1b594c50ad20bc9c273be2881e6cf8166a50cd` and Engine revision
`f8a2aaee2e65e1613f35838e6cf8bea31e39b045`. The [provenance](road/provenance.json)
records the installed lock, the default kit digest and the digest of the built
capture. Each hex file holds the original bytes of one file listed in
[`tests/roads.py`](../../../tests/roads.py), including the Engine envelopes.
The test verifies the archived pack digest against the original Engine and the
installed pack digest against the current pin before reopening the saved road.
It checks the archived Earthworks 0.1.4 digest and the installed Earthworks
digest independently against the expected jar for each version.

The road is a one-block `std_path` from (12, 64, 12) through (15, 64, 12).
The level capture has a tall grass pair at (14, 65, 12) and (14, 66, 12).
The old worker solved the road, then the offline harness applied four bricks
and two clears. It checked the receipt, solved again on the built capture and
verified a zero-write plan. The archive records this second solve, its two
ground files, the index manifest and chunk, and the request and receipt.
The test restores the original 0.5 site in a temporary folder and uses
`ae world convert --assembly roads --preview` followed by confirmation with
the preview fingerprint. The Engine imports the old ownership and binds the
solved files to `roads`. The test recreates the built capture from those six
changes and checks its digest and the ownership index before requesting a plan.

Run the regression with the current dependencies and installed runtime.

```sh
./gradlew --max-workers=4 roadTest -ProadTests=Roads.test_upgrade_built_aeui4_path
```

Expect a stale plan, followed by an AEUI 5 solve with the same pins,
both plant claims and two guarded clears. The formation advances from AEFM 3
to AEFM 4 to mark the two held clears. The repeat plan writes nothing.
Withdrawal must restore every captured chunk, including the original plants.

## Regenerate the fixture

In a separate checkout at the Roadways revision above, provision the pinned
runtime and stage its dependencies as that checkout describes. Run its
`./gradlew --max-workers=4 fixtureSite`. From the current Roadways root, set
`OLD_RUNTIME` to the old Engine runtime and `OLD_FIXTURE` to the old checkout's
`build/fixture`. Generate into a new directory and compare the files.

```sh
output=$(mktemp -d)
python3 -E -B tests/archive_aeui4.py "$OLD_RUNTIME" "$OLD_FIXTURE" "$output/road"
diff -r docs/fixtures/v4/road "$output/road"
```

The generator checks the installed runtime, component hashes and vanilla pack
before copying the fixture into a private test assembly. The regression uses the
archive and current runtime alone.
