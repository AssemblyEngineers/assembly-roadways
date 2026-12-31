# AERP 2 interchange history

The [payload](interchange.plan.hex) uses the fields and synthetic inputs
of the [version 1 example](../../v1/README.md#road-plans), with version
and revision both 2. The active lines and all four proposals are identical.
After the proposals write a count of three and the following arms in order.

| Name | Source | Declared departure | Physical departure | Physical arrival |
| --- | --- | --- | --- | --- |
| first_left | 1 | 1 | 1 | 0 |
| first_right | 0 | 0 | 0 | 0 |
| second_right | 0 | 1 | 1 | 1 |

The last arm has no current line. The last proposal for first_right
reuses its arm. Finish with the CRC-32 of all preceding bytes.
